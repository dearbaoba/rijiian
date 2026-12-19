package com.rijiian.daybrief

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent

/** 你先向上滑，才接着滑。点屏幕、下滑、返回或离开当前应用就停。 */
class AutoSwipe(private val service: AccessibilityService) {
    private val handler = Handler(Looper.getMainLooper())
    private var running = false
    private var video = false
    private var pkg = ""
    private var ignoreUntil = 0L
    private var handsOffUntil = 0L
    private var feedAt = 0L
    private var feedLines = emptyList<String>()
    private val next = Runnable { step() }

    fun interrupt(why: String) {
        if (running) userStop(why)
    }

    fun stop() {
        if (!running) return
        running = false
        handler.removeCallbacks(next)
        show("自动上滑已停")
    }

    fun onEvent(event: AccessibilityEvent) {
        if (!allowed()) {
            stop()
            return
        }
        val now = System.currentTimeMillis()
        val eventPkg = event.packageName?.toString().orEmpty()
        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> onScroll(event, eventPkg, now)
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> if (isX(eventPkg)) onFeed(eventPkg, now)
            AccessibilityEvent.TYPE_TOUCH_INTERACTION_START,
            AccessibilityEvent.TYPE_VIEW_CLICKED,
            AccessibilityEvent.TYPE_VIEW_LONG_CLICKED,
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED,
            -> if (running) userStop(typeName(event.eventType))
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> if (running && now >= ignoreUntil && leftPage(eventPkg)) userStop("离开页面")
        }
    }

    private fun onScroll(event: AccessibilityEvent, eventPkg: String, now: Long) {
        val dir = direction(event)
        if (now < ignoreUntil) return
        if (running) {
            if (dir == -1) userStop("向下滑")
            return
        }
        if (dir == 1 || (dir == 0 && isX(eventPkg))) arm(eventPkg, now)
    }

    private fun userStop(why: String) {
        handsOffUntil = System.currentTimeMillis() + 4_000
        note("上滑停止 $why")
        stop()
    }

    private fun arm(eventPkg: String, now: Long) {
        if (now < handsOffUntil) return
        val kind = kindOf(eventPkg) ?: return
        pkg = eventPkg
        video = kind == "video"
        if (running) return
        running = true
        val where = if (isX(eventPkg)) "时间线" else if (video) "视频" else "文章"
        note("上滑开始 ${shortPkg(eventPkg)} $where")
        show("正在替你上滑，点一下就停")
        schedule()
    }

    private fun step() {
        if (!running || !allowed()) {
            stop()
            return
        }
        val root = service.rootInActiveWindow
        val nowPkg = root?.packageName?.toString().orEmpty()
        try {
            root?.recycle()
        } catch (_: Exception) {
        }
        if (nowPkg != pkg || !swipe()) {
            stop()
            return
        }
        schedule()
    }

    private fun schedule() {
        val sec = Prefs(service).swipeGapSec.coerceIn(1, 15)
        handler.postDelayed(next, sec * 1000L)
    }

    private fun swipe(): Boolean {
        val dm = service.resources.displayMetrics
        val x = dm.widthPixels * 0.5f
        val h = dm.heightPixels.toFloat()
        val step = Prefs(service).swipeStepPct.coerceIn(8, 45) / 100f
        val y0 = h * 0.75f
        val y1 = (y0 - h * step).coerceAtLeast(h * 0.08f)
        val duration = (220L + (step * 1000L).toLong()).coerceIn(220L, 700L)
        val path = Path().apply {
            moveTo(x, y0)
            lineTo(x, y1)
        }
        ignoreUntil = System.currentTimeMillis() + duration + 500
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, duration))
            .build()
        return service.dispatchGesture(gesture, null, null)
    }

    private fun leftPage(eventPkg: String): Boolean {
        if (eventPkg.isBlank() || eventPkg == pkg) return false
        return !Apps.isIgnored(eventPkg)
    }

    private fun direction(event: AccessibilityEvent): Int {
        if (Build.VERSION.SDK_INT >= 28) {
            val dy = event.scrollDeltaY
            if (dy > 12) return 1
            if (dy < -12) return -1
        }
        if (event.fromIndex >= 0 && event.toIndex > event.fromIndex) return 1
        if (event.toIndex >= 0 && event.fromIndex > event.toIndex) return -1
        return 0
    }

    /** X 不发送滚动事件。时间线顶部的句子被滑走、下面的句子升上来，才当作你向上滑了一次。 */
    private fun onFeed(eventPkg: String, now: Long) {
        if (now < ignoreUntil || now - feedAt < 700) return
        feedAt = now
        val lines = peekLines()
        if (lines.size < 3) return
        val prev = feedLines
        feedLines = lines
        if (prev.size < 3) return
        val shift = feedShift(prev, lines)
        if (running) {
            if (shift < 0) userStop("向下滑")
            return
        }
        if (shift > 0) arm(eventPkg, now)
    }

    private fun feedShift(prev: List<String>, next: List<String>): Int {
        if (prev.first() == next.first()) return 0
        if (prev.count { it in next } < 2) return 0
        val rose = prev.indexOf(next.first())
        if (rose >= 2) return 1
        val sank = next.indexOf(prev.first())
        if (sank >= 2) return -1
        return 0
    }

    private fun peekLines(): List<String> {
        val root = service.rootInActiveWindow ?: return emptyList()
        val out = ArrayList<String>(12)
        val seen = HashSet<String>()
        var nodes = 0
        fun walk(node: android.view.accessibility.AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 16 || out.size >= 12 || nodes > 220) return
            nodes++
            val t = node.text?.toString()?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
                .ifEmpty { node.contentDescription?.toString()?.replace(Regex("\\s+"), " ")?.trim().orEmpty() }
            val letters = t.count { it.isLetter() || it.code in 0x4E00..0x9FFF }
            if (t.length in 8..90 && letters >= 4 && seen.add(t)) out.add(t)
            val n = minOf(node.childCount, 14)
            for (i in 0 until n) {
                val child = node.getChild(i) ?: continue
                try {
                    walk(child, depth + 1)
                } finally {
                    try {
                        child.recycle()
                    } catch (_: Exception) {
                    }
                }
            }
        }
        try {
            walk(root, 0)
        } catch (_: Exception) {
        } finally {
            try {
                root.recycle()
            } catch (_: Exception) {
            }
        }
        return out
    }

    private fun isX(pkgName: String): Boolean {
        if (pkgName == "com.twitter.android" || pkgName.startsWith("com.twitter.")) return true
        return pkgName == "com.x.android"
    }

    private fun kindOf(pkgName: String): String? {
        if (pkgName.isBlank() || Apps.isIgnored(pkgName)) return null
        if (isX(pkgName)) return "feed"
        val label = Apps.label(service, pkgName)
        val cat = Apps.category(pkgName, label)
        if (cat == "video") return "video"
        if (cat == "browser") return "article"
        val s = (pkgName + " " + label).lowercase()
        if (s.contains("zhihu") || s.contains("知乎") || s.contains("weread") || s.contains("阅读") || s.contains("小说")) return "article"
        return null
    }

    private fun allowed(): Boolean {
        val prefs = Prefs(service)
        return prefs.monitoring && prefs.autoSwipe
    }

    private fun show(text: String) {
        try {
            Notif.ensure(service)
            val nm = service.getSystemService(android.app.NotificationManager::class.java)
            nm?.notify(Notif.MONITOR_ID, Notif.monitor(service, text))
        } catch (_: Exception) {
        }
    }

    private fun note(message: String) {
        RunLog.line(message)
    }

    private fun typeName(type: Int): String = when (type) {
        AccessibilityEvent.TYPE_TOUCH_INTERACTION_START -> "碰到屏幕"
        AccessibilityEvent.TYPE_VIEW_CLICKED -> "点击"
        AccessibilityEvent.TYPE_VIEW_LONG_CLICKED -> "长按"
        AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> "输入"
        else -> type.toString()
    }

    private fun shortPkg(pkgName: String): String = pkgName.substringAfterLast('.').take(24)
}
