package com.rijiian.daybrief

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityService.GestureResultCallback
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView
import kotlin.math.abs

/** 你先向上滑，才接着滑。点屏幕、下滑、返回或离开当前应用就停。 */
class AutoSwipe(private val service: AccessibilityService) {
    private val handler = Handler(Looper.getMainLooper())
    private var running = false
    private var video = false
    private var pkg = ""
    private var ignoreUntil = 0L
    private var handsOffUntil = 0L
    private var quietUntil = 0L
    private var gestureGen = 0
    private var feedAt = 0L
    private var feedQueued = false
    private var feedMarks = emptyList<Mark>()
    private var stopView: TextView? = null
    private val cursors = HashMap<String, Cursor>()
    private val next = Runnable { step() }
    private val feedSample = Runnable { sampleFeed(pkg, false) }

    fun interrupt(why: String) {
        if (running) userStop(why)
    }

    fun stop() {
        if (!running && stopView == null) return
        running = false
        gestureGen++
        pkg = ""
        feedMarks = emptyList()
        feedAt = 0L
        cursors.clear()
        Notif.swipeRunning = false
        hideStop()
        handler.removeCallbacks(next)
        handler.removeCallbacks(feedSample)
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
            -> {
                if (quiet(eventPkg)) quietUntil = now + 1_400
                if (running) userStop(typeName(event.eventType))
            }
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                if (eventPkg == pkg || quiet(eventPkg)) quietUntil = now + 1_400
                if (running && now >= ignoreUntil && leftPage(eventPkg)) userStop("离开页面")
            }
        }
    }

    private fun onScroll(event: AccessibilityEvent, eventPkg: String, now: Long) {
        val dir = direction(event)
        if (quiet(eventPkg)) {
            if (now < ignoreUntil) return
            if (dir < 0 && running && (eventPkg.isBlank() || eventPkg == pkg)) {
                userStop("向下滑")
                return
            }
            if (dir > 0 && !running) {
                arm(eventPkg, now)
                return
            }
            if (!feedQueued) {
                feedQueued = true
                handler.postDelayed({
                    feedQueued = false
                    sampleFeed(eventPkg, false)
                }, 90)
            }
            return
        }
        if (now < ignoreUntil) return
        if (running) {
            if (dir < 0 && (eventPkg.isBlank() || eventPkg == pkg)) userStop("向下滑")
            return
        }
        if (dir == 1) arm(eventPkg, now)
    }

    private fun userStop(why: String) {
        handsOffUntil = System.currentTimeMillis() + coolDown(why)
        note("上滑停止 $why")
        stop()
    }

    private fun coolDown(why: String): Long = when (why) {
        "向下滑", "手指打断" -> 2_000
        "返回", "离开页面", "主页", "最近任务" -> 1_500
        "停止按钮" -> 3_000
        else -> 2_500
    }

    private fun arm(eventPkg: String, now: Long) {
        if (now < handsOffUntil || now < quietUntil) return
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
        val gen = ++gestureGen
        val now = System.currentTimeMillis()
        ignoreUntil = now + duration + SETTLE_MS
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, duration))
            .build()
        val ok = service.dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                handler.post { if (gen == gestureGen) finishGesture(gen) }
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                handler.post {
                    if (gen == gestureGen && running) userStop("手指打断")
                }
            }
        }, handler)
        if (!ok) return false
        handler.postDelayed({
            if (gen == gestureGen && running) finishGesture(gen)
        }, duration + 900)
        return true
    }

    private fun finishGesture(gen: Int) {
        if (gen != gestureGen || !running) return
        gestureGen++
        val now = System.currentTimeMillis()
        ignoreUntil = now + SETTLE_MS
        if (quiet(pkg)) handler.postDelayed({
            if (running && quiet(pkg)) sampleFeed(pkg, true)
        }, SETTLE_MS)
        schedule()
    }

    private fun leftPage(eventPkg: String): Boolean {
        if (eventPkg.isBlank() || eventPkg == pkg) return false
        if (eventPkg == "android" || eventPkg == "com.android.systemui") return false
        if (Apps.isIme(eventPkg) || Apps.isLauncher(eventPkg)) return true
        return !Apps.isIgnored(eventPkg)
    }

    private fun direction(event: AccessibilityEvent): Int {
        val cls = event.className?.toString().orEmpty()
        if (cls.contains("ViewPager") || cls.contains("HorizontalScroll") || cls.contains("TabLayout")) return 0
        var dy = 0
        var dx = 0
        if (Build.VERSION.SDK_INT >= 28) {
            if (event.scrollDeltaY != -1) dy = event.scrollDeltaY
            if (event.scrollDeltaX != -1) dx = event.scrollDeltaX
        }
        if (abs(dx) > 12 && abs(dx) >= abs(dy)) return 0
        if (dy > 12) return 1
        if (dy < -12) return -1
        return indexDirection(event, cls)
    }

    private fun indexDirection(event: AccessibilityEvent, cls: String): Int {
        val from = event.fromIndex
        val to = event.toIndex
        val scrollY = if (Build.VERSION.SDK_INT >= 28 && event.scrollY >= 0) event.scrollY else -1
        val count = event.itemCount
        val key = "${event.packageName}|${event.windowId}|$cls"
        val prev = cursors[key]
        val now = System.currentTimeMillis()
        cursors[key] = Cursor(scrollY, from, to, count, now)
        if (prev == null || now - prev.at > 800) return 0
        if (count > 0 && prev.count > 0 && abs(count - prev.count) > maxOf(8, prev.count / 2)) return 0
        if (scrollY >= 0 && prev.y >= 0 && scrollY != prev.y) {
            return if (scrollY > prev.y) 1 else -1
        }
        if (from >= 0 && prev.from >= 0 && from != prev.from) {
            return if (from > prev.from) 1 else -1
        }
        return 0
    }

    /** 不向系统报告滑动方向的应用（目前是 X）才看文字有没有被滑走。能上报的应用不走这里。 */
    private fun onFeed(eventPkg: String, now: Long) {
        if (now < ignoreUntil) return
        if (now - feedAt < 200) {
            if (!feedQueued) {
                feedQueued = true
                handler.removeCallbacks(feedSample)
                handler.postDelayed(feedSample, 200)
            }
            return
        }
        sampleFeed(eventPkg, false)
    }

    private fun sampleFeed(expectPkg: String, observeOnly: Boolean) {
        feedQueued = false
        if (!allowed()) return
        val now = System.currentTimeMillis()
        if (!observeOnly && now < ignoreUntil) return
        val root = service.rootInActiveWindow ?: return
        val nowPkg = root.packageName?.toString().orEmpty()
        val marks = try {
            peekMarks(root)
        } finally {
            try {
                root.recycle()
            } catch (_: Exception) {
            }
        }
        if (!quiet(nowPkg) || (expectPkg.isNotBlank() && nowPkg != expectPkg)) return
        if (running && nowPkg != pkg) return
        if (marks.size < 2) return
        val prev = feedMarks
        val prevAt = feedAt
        feedMarks = marks
        feedAt = now
        if (observeOnly || prev.size < 2) return
        val shift = feedShift(prev, marks, now - prevAt)
        if (running) {
            if (shift < 0) userStop("向下滑")
            return
        }
        if (shift > 0 && now >= quietUntil) arm(nowPkg, now)
        if (shift < 0) handsOffUntil = now + 2_000
    }

    private fun feedShift(prev: List<Mark>, next: List<Mark>, ageMs: Long): Int {
        val used = BooleanArray(next.size)
        val deltas = ArrayList<Int>(prev.size)
        for (mark in prev) {
            var found = -1
            for (i in next.indices) {
                if (!used[i] && next[i].text == mark.text) {
                    found = i
                    break
                }
            }
            if (found < 0) continue
            used[found] = true
            deltas.add(next[found].y - mark.y)
        }
        if (deltas.isNotEmpty() && (deltas.size >= 2 || prev.size <= 2)) {
            deltas.sort()
            val median = deltas[deltas.size / 2]
            val th = feedThreshold()
            if (median <= -th) return 1
            if (median >= th) return -1
            return 0
        }
        if (deltas.isEmpty() && prev.size >= 4 && next.size >= 4 && !running && ageMs in 1..4_500) return 1
        return 0
    }

    private fun feedThreshold(): Int {
        val h = service.resources.displayMetrics.heightPixels
        return maxOf(32, (h * 0.03f).toInt())
    }

    private fun peekMarks(root: AccessibilityNodeInfo): List<Mark> {
        val h = service.resources.displayMetrics.heightPixels
        val out = ArrayList<Mark>(10)
        val seen = HashSet<String>()
        var nodes = 0
        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 14 || out.size >= 10 || nodes > 160) return
            nodes++
            val t = node.text?.toString()?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
                .ifEmpty { node.contentDescription?.toString()?.replace(Regex("\\s+"), " ")?.trim().orEmpty() }
            if (!noise(t) && seen.add(t)) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                if (rect.width() > 0 && rect.height() > 0 && rect.bottom > h * 0.12) {
                    val tall = rect.height() > h * 0.45
                    val y = if (tall) rect.top else rect.centerY()
                    val inBand = y > h * 0.08 && y < h * 0.90
                    if (tall || inBand) out.add(Mark(t, y))
                }
            }
            val n = minOf(node.childCount, 12)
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
        }
        return out
    }

    private fun noise(t: String): Boolean {
        if (t.length !in 6..90) return true
        val letters = t.count { it.isLetter() || it.code in 0x4E00..0x9FFF }
        if (letters < 4) return true
        if (t in feedChrome) return true
        if (t.matches(Regex("\\d+([.,]\\d+)?[kKmM万]?"))) return true
        if (t.length <= 8 && t.matches(Regex("\\d+\\s*(秒|分钟|小时|天|周|分|时前|分钟前|小时前).*"))) return true
        return false
    }

    private class Mark(val text: String, val y: Int)

    private class Cursor(val y: Int, val from: Int, val to: Int, val count: Int, val at: Long)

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

    companion object {
        private const val SETTLE_MS = 420L
        private val feedChrome = setOf(
            "为你推荐", "正在关注", "显示更多", "显示更少", "For you", "Following",
            "广告", "回复", "转发", "喜欢", "搜索", "推荐", "关注",
        )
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
