package com.rijiian.daybrief

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import kotlin.random.Random

/** 你先向上滑，才接着滑。点按、下滑、打字或离开当前应用就停。 */
class AutoSwipe(private val service: AccessibilityService) {
    private val handler = Handler(Looper.getMainLooper())
    private var running = false
    private var video = false
    private var pkg = ""
    private var ignoreUntil = 0L
    private var seenPkg = ""
    private var seenText = ""
    private var stableAt = 0L
    private var lastPeekAt = 0L
    private val next = Runnable { step() }

    fun stop() {
        if (!running) return
        running = false
        handler.removeCallbacks(next)
        ignoreUntil = System.currentTimeMillis() + 1_500
        stableAt = 0L
        show("自动上滑已停")
    }

    fun onEvent(event: AccessibilityEvent) {
        if (!allowed()) {
            stop()
            return
        }
        val now = System.currentTimeMillis()
        val eventPkg = resolvePkg(event)
        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> {
                if (now < ignoreUntil) return
                when (direction(event)) {
                    -1 -> if (running) stop()
                    else -> if (!running) arm(eventPkg)
                }
            }
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                if (!running && now >= ignoreUntil) noteContent(eventPkg, now)
            }
            AccessibilityEvent.TYPE_VIEW_CLICKED,
            AccessibilityEvent.TYPE_VIEW_LONG_CLICKED,
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED,
            -> if (running && now >= ignoreUntil) stop()
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> if (running && eventPkg.isNotBlank() && eventPkg != pkg && !Apps.isIgnored(eventPkg)) stop()
        }
    }

    private fun resolvePkg(event: AccessibilityEvent): String {
        val named = event.packageName?.toString().orEmpty()
        if (named.isNotBlank() && !Apps.isIgnored(named)) return named
        val root = service.rootInActiveWindow ?: return named
        val pkgName = root.packageName?.toString().orEmpty()
        try {
            root.recycle()
        } catch (_: Exception) {
        }
        return pkgName.ifBlank { named }
    }

    /** X 这类应用经常不发送滚动事件，只能看屏幕上的句子是不是被滑走了。 */
    private fun noteContent(pkgName: String, now: Long) {
        if (kindOf(pkgName) == null || now - lastPeekAt < 700) return
        lastPeekAt = now
        val text = peek()
        if (text.length < 40) return
        if (pkgName != seenPkg) {
            seenPkg = pkgName
            seenText = text
            stableAt = 0L
            return
        }
        if (!shifted(seenText, text)) {
            if (stableAt == 0L) stableAt = now
            seenText = text
            return
        }
        val wasStable = stableAt != 0L && now - stableAt > 800
        seenText = text
        stableAt = 0L
        if (wasStable) arm(pkgName)
    }

    private fun peek(): String {
        val root = service.rootInActiveWindow ?: return ""
        val lines = ArrayList<String>(10)
        fun walk(n: android.view.accessibility.AccessibilityNodeInfo, depth: Int) {
            if (lines.size >= 10 || depth > 14) return
            val t = n.text?.toString()?.trim().orEmpty()
            if (t.length >= 8 && n.isVisibleToUser) lines.add(t)
            val count = n.childCount
            for (i in 0 until count) {
                val c = n.getChild(i) ?: continue
                walk(c, depth + 1)
                try {
                    c.recycle()
                } catch (_: Exception) {
                }
            }
        }
        try {
            walk(root, 0)
        } catch (_: Exception) {
        }
        try {
            root.recycle()
        } catch (_: Exception) {
        }
        return lines.joinToString("\n")
    }

    private fun shifted(a: String, b: String): Boolean {
        val left = a.lines().filter { it.length > 8 }.toSet()
        val right = b.lines().filter { it.length > 8 }.toSet()
        if (left.size < 3 || right.size < 3) return false
        val union = (left + right).size
        if (union == 0) return false
        return left.intersect(right).size.toFloat() / union < 0.5f
    }

    private fun arm(eventPkg: String) {
        val kind = kindOf(eventPkg) ?: return
        pkg = eventPkg
        video = kind == "video"
        if (running) return
        running = true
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
        ignoreUntil = System.currentTimeMillis() + duration + 700
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, duration))
            .build()
        return service.dispatchGesture(gesture, null, null)
    }

    private fun direction(event: AccessibilityEvent): Int {
        if (Build.VERSION.SDK_INT >= 28) {
            val dy = event.scrollDeltaY
            if (dy > 12) return 1
            if (dy < -12) return -1
        }
        if (event.fromIndex >= 0 && event.toIndex > event.fromIndex) return 1
        if (event.toIndex >= 0 && event.fromIndex > event.toIndex) return -1
        if (Build.VERSION.SDK_INT >= 28 && event.scrollDeltaY != 0) return if (event.scrollDeltaY > 0) 1 else -1
        return 1
    }

    private fun kindOf(pkgName: String): String? {
        if (pkgName.isBlank() || Apps.isIgnored(pkgName)) return null
        val label = Apps.label(service, pkgName)
        val cat = Apps.category(pkgName, label)
        if (cat == "video") return "video"
        if (cat == "browser") return "article"
        val s = (pkgName + " " + label).lowercase()
        if (s.contains("zhihu") || s.contains("知乎") || s.contains("weread") || s.contains("阅读") || s.contains("小说")) return "article"
        if (pkgName.contains("twitter") || pkgName == "com.x.android" || label.equals("X", true) || label.equals("Twitter", true)) return "video"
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
}
