package com.rijiian.daybrief

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView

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
    private var stopView: TextView? = null
    private val next = Runnable { step() }

    fun interrupt(why: String) {
        if (running) userStop(why)
    }

    fun stop() {
        if (!running && stopView == null) return
        running = false
        Notif.swipeRunning = false
        hideStop()
        handler.removeCallbacks(next)
        show("自动上滑已停")
    }

    fun sync() {
        val prefs = Prefs(service)
        if (!prefs.monitoring || !prefs.autoSwipe || (running && kindOf(pkg) == null)) stop()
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
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> if (quiet(eventPkg)) onFeed(eventPkg, now)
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
            if (dir < 0 && (eventPkg.isBlank() || eventPkg == pkg)) userStop("向下滑")
            return
        }
        if (quiet(eventPkg)) return
        if (dir == 1) arm(eventPkg, now)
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
        Notif.swipeRunning = true
        val where = if (quiet(eventPkg)) "时间线" else if (video) "视频" else "文章"
        note("上滑开始 ${shortPkg(eventPkg)} $where")
        showStop()
        show("正在替你上滑，点下方「停止上滑」")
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

    /** 不向系统报告滑动方向的应用（目前是 X）才看文字有没有被滑走。能上报的应用不走这里。 */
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
        val shared = prev.count { it in next }
        if (shared < 2) {
            // 向上甩过一整屏时，旧句子会全部离开。这不是换了一个页面。
            return if (shared == 0 && prev.size >= 4 && next.size >= 4) 1 else 0
        }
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

    private fun quiet(pkgName: String): Boolean {
        if (pkgName == "com.twitter.android" || pkgName.startsWith("com.twitter.") || pkgName == "com.x.android") return true
        return false
    }

    private fun kindOf(pkgName: String): String? {
        if (pkgName.isBlank() || Apps.isIgnored(pkgName)) return null
        if (pkgName in Prefs(service).swipeOff) return null
        return SwipeApps.kind(service, pkgName)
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

    private fun showStop() {
        if (stopView != null) return
        val wm = service.getSystemService(WindowManager::class.java) ?: return
        val d = service.resources.displayMetrics.density
        val btn = TextView(service).apply {
            text = "停止上滑"
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 15f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            gravity = Gravity.CENTER
            val hPad = (18 * d).toInt()
            val vPad = (10 * d).toInt()
            setPadding(hPad, vPad, hPad, vPad)
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                cornerRadius = 100 * d
                setColor(0xE6333333.toInt())
            }
            elevation = 6 * d
            setOnClickListener { userStop("停止按钮") }
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = (96 * d).toInt()
        }
        try {
            wm.addView(btn, lp)
            stopView = btn
        } catch (e: Exception) {
            note("停止按钮没加上 ${e.message}")
        }
    }

    private fun hideStop() {
        val view = stopView ?: return
        stopView = null
        try {
            service.getSystemService(WindowManager::class.java)?.removeView(view)
        } catch (_: Exception) {
        }
    }
}

object SwipeApps {
    fun kind(ctx: android.content.Context, pkgName: String): String? {
        if (pkgName.isBlank() || Apps.isIgnored(pkgName)) return null
        if (pkgName == "com.twitter.android" || pkgName.startsWith("com.twitter.") || pkgName == "com.x.android") return "feed"
        val label = Apps.label(ctx, pkgName)
        val cat = Apps.category(pkgName, label)
        if (cat == "video") return "video"
        if (cat == "browser") return "article"
        val s = (pkgName + " " + label).lowercase()
        if (label == "X" || label == "Twitter" || s.contains("twitter") || s.contains("推特")) return "feed"
        if (s.contains("zhihu") || s.contains("知乎") || s.contains("weread") || s.contains("阅读") || s.contains("小说")) return "article"
        return null
    }

    fun installed(ctx: android.content.Context): List<Pair<String, String>> {
        val pm = ctx.packageManager
        val out = LinkedHashMap<String, String>()
        val apps = try {
            pm.getInstalledApplications(0)
        } catch (_: Exception) {
            emptyList()
        }
        for (info in apps) {
            val pkg = info.packageName ?: continue
            if (pkg == ctx.packageName) continue
            val label = try {
                pm.getApplicationLabel(info)?.toString().orEmpty()
            } catch (_: Exception) {
                ""
            }
            if (kind(ctx, pkg) != null) out[pkg] = label.ifBlank { pkg.substringAfterLast('.') }
        }
        for (known in Store.knownApps()) {
            if (known.pkg == ctx.packageName) continue
            if (kind(ctx, known.pkg) != null) out.putIfAbsent(known.pkg, known.label)
        }
        return out.entries.sortedBy { it.value.lowercase() }.map { it.key to it.value }
    }
}
