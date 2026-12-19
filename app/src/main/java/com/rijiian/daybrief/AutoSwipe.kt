package com.rijiian.daybrief

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import kotlin.random.Random

/** 你先向上滑，才接着滑。点屏幕、下滑、返回或离开当前应用就停。 */
class AutoSwipe(private val service: AccessibilityService) {
    private val handler = Handler(Looper.getMainLooper())
    private var running = false
    private var video = false
    private var pkg = ""
    private var ignoreUntil = 0L
    private var handsOffUntil = 0L
    private var lastContentLog = 0L
    private val next = Runnable { step() }

    fun onFinger(x: Float, y: Float) {
        if (!running) return
        val now = System.currentTimeMillis()
        note("手指按下 ${x.toInt()},${y.toInt()} 自己的滑动=${now < ignoreUntil}")
        if (now < ignoreUntil) return
        userStop("碰到屏幕")
    }

    fun interrupt(why: String) {
        if (running) userStop(why)
    }

    fun stop() {
        if (!running) return
        running = false
        handler.removeCallbacks(next)
        (service as? DayAccessibilityService)?.watchTouch(false)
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
            AccessibilityEvent.TYPE_TOUCH_INTERACTION_START,
            AccessibilityEvent.TYPE_VIEW_CLICKED,
            AccessibilityEvent.TYPE_VIEW_LONG_CLICKED,
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED,
            -> {
                note("操作 ${typeName(event.eventType)} ${shortPkg(eventPkg)} 滑动中=$running 自己的滑动=${now < ignoreUntil}")
                if (running) userStop(typeName(event.eventType))
            }
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_WINDOWS_CHANGED,
            -> if (running && now >= ignoreUntil && leftPage(eventPkg)) userStop("离开页面")
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                if (!running || now - lastContentLog < 2_000) return
                lastContentLog = now
                val piece = event.text?.firstOrNull()?.toString()?.take(20).orEmpty()
                note("滑动中 画面变化 ${event.className?.toString()?.substringAfterLast('.')} $piece")
            }
        }
    }

    private fun onScroll(event: AccessibilityEvent, eventPkg: String, now: Long) {
        val dir = direction(event)
        if (running || kindOf(eventPkg) != null) {
            note("滚动 dir=$dir delta=${event.scrollDeltaY} ${event.fromIndex}->${event.toIndex} 滑动中=$running 自己的滑动=${now < ignoreUntil}")
        }
        if (now < ignoreUntil) return
        if (running) {
            if (dir == -1) userStop("向下滑")
            return
        }
        if (dir == 1) arm(eventPkg, now)
    }

    private fun userStop(why: String) {
        handsOffUntil = System.currentTimeMillis() + 4_000
        note("上滑停止 $why")
        stop()
    }

    private fun arm(eventPkg: String, now: Long) {
        if (now < handsOffUntil) {
            note("上滑未开始 刚停过")
            return
        }
        val kind = kindOf(eventPkg) ?: return
        pkg = eventPkg
        video = kind == "video"
        if (running) return
        running = true
        (service as? DayAccessibilityService)?.watchTouch(true)
        note("上滑开始 ${shortPkg(eventPkg)} ${if (video) "视频" else "文章"}")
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
        val delay = if (video) Random.nextLong(2800, 7600) else Random.nextLong(4500, 11000)
        handler.postDelayed(next, delay)
    }

    private fun swipe(): Boolean {
        val dm = service.resources.displayMetrics
        val x = dm.widthPixels * 0.5f
        val h = dm.heightPixels.toFloat()
        val y0 = h * 0.64f
        val y1 = h * if (video) 0.39f else 0.52f
        val duration = if (video) 260L else 380L
        val path = Path().apply {
            moveTo(x, y0)
            lineTo(x, y1)
        }
        ignoreUntil = System.currentTimeMillis() + duration + 1_200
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

    private fun kindOf(pkgName: String): String? {
        if (pkgName.isBlank() || Apps.isIgnored(pkgName)) return null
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
