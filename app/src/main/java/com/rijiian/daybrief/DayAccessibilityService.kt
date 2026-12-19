package com.rijiian.daybrief

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class DayAccessibilityService : AccessibilityService() {
    private val handler = Handler(Looper.getMainLooper())
    private val swipe = AutoSwipe(this)
    private var screenReceiver: BroadcastReceiver? = null
    private val prefWatch = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "autoswipe" || key == "monitoring") {
            val prefs = Prefs(this)
            if (!prefs.autoSwipe || !prefs.monitoring) swipe.stop()
        }
    }
    private var lastPkg = ""
    private var lastTitle = ""
    private var lastWindowAt = 0L
    private var lastClickAt = 0L
    private var lastSampleAt = 0L
    private var lastSamplePkg = ""
    private var lastPassage = ""
    private var heldText = ""
    private var heldPkg = ""
    private var heldLabel = ""
    private var heldSince = 0L
    private var heldSavedSec = 0
    private var lastAdTry = 0L
    private var suppressClickUntil = 0L
    private val typeText = HashMap<String, String>()
    private val typeFlush = HashMap<String, Runnable>()
    private var searchTask: Runnable? = null
    private val chrome = setOf(
        "首页", "发现", "推荐", "消息", "我的", "关注", "朋友", "取消", "确定", "返回", "分享",
        "评论", "点赞", "搜索", "更多", "设置", "允许", "拒绝", "发送", "拍摄", "直播", "商城", "精选", "主页", "Home",
    )

    override fun onServiceConnected() {
        super.onServiceConnected()
        val info = serviceInfo
        info.eventTypes = info.eventTypes or
            AccessibilityEvent.TYPE_VIEW_SCROLLED or
            AccessibilityEvent.TYPE_VIEW_LONG_CLICKED or
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or
            AccessibilityEvent.TYPE_WINDOWS_CHANGED or
            AccessibilityEvent.TYPE_VIEW_CLICKED or
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED or
            AccessibilityEvent.TYPE_TOUCH_INTERACTION_START or
            AccessibilityEvent.TYPE_TOUCH_INTERACTION_END
        info.flags = info.flags or AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
        info.notificationTimeout = 0
        if (Build.VERSION.SDK_INT >= 34) {
            info.flags = info.flags and AccessibilityServiceInfo.FLAG_SEND_MOTION_EVENTS.inv()
            info.motionEventSources = 0
        }
        serviceInfo = info
        getSharedPreferences("rijiian", MODE_PRIVATE).registerOnSharedPreferenceChangeListener(prefWatch)
        val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
        val rx = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                flushHeld(System.currentTimeMillis())
                swipe.stop()
            }
        }
        screenReceiver = rx
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(rx, filter, RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(rx, filter)
        }
    }

    override fun onDestroy() {
        flushHeld(System.currentTimeMillis())
        swipe.stop()
        screenReceiver?.let {
            try {
                unregisterReceiver(it)
            } catch (_: Exception) {
            }
        }
        try {
            getSharedPreferences("rijiian", MODE_PRIVATE).unregisterOnSharedPreferenceChangeListener(prefWatch)
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        try {
            if (event == null) return
            if (!Prefs(this).monitoring) {
                swipe.stop()
                return
            }
            swipe.onEvent(event)
            val pkgNow = event.packageName?.toString().orEmpty()
            if (pkgNow.isNotBlank()) maybeSkipAd(pkgNow)
            when (event.eventType) {
                AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> onWindow(event)
                AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                    val pkg = event.packageName?.toString() ?: return
                    if (Apps.isIgnored(pkg)) return
                    val now = System.currentTimeMillis()
                    if (pkg == lastSamplePkg && now - lastSampleAt < 4_000) return
                    sample(pkg)
                }
                AccessibilityEvent.TYPE_VIEW_CLICKED -> onClick(event)
                AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> onText(event)
            }
        } catch (_: Exception) {
        }
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_BACK -> swipe.interrupt("返回")
                KeyEvent.KEYCODE_HOME -> swipe.interrupt("主页")
                KeyEvent.KEYCODE_APP_SWITCH -> swipe.interrupt("最近任务")
            }
        }
        return false
    }

    override fun onMotionEvent(event: MotionEvent) {
        if (event.actionMasked != MotionEvent.ACTION_DOWN) return
        swipe.onFinger(event.rawX, event.rawY)
    }

    fun watchTouch(on: Boolean) {
        try {
            val info = serviceInfo ?: return
            if (on) {
                info.flags = info.flags or AccessibilityServiceInfo.FLAG_SEND_MOTION_EVENTS
                if (Build.VERSION.SDK_INT >= 34) info.motionEventSources = InputDevice.SOURCE_TOUCHSCREEN
            } else {
                info.flags = info.flags and AccessibilityServiceInfo.FLAG_SEND_MOTION_EVENTS.inv()
                if (Build.VERSION.SDK_INT >= 34) info.motionEventSources = 0
            }
            serviceInfo = info
            RunLog.line("触摸监听 ${if (on) "开" else "关"}")
        } catch (e: Exception) {
            RunLog.line("触摸监听失败 ${e.message}")
        }
    }

    override fun onInterrupt() {
        swipe.stop()
    }

    private fun onWindow(event: AccessibilityEvent) {
        val pkg = event.packageName?.toString() ?: return
        if (Apps.isIgnored(pkg)) {
            flushHeld(System.currentTimeMillis())
            if (pkg != lastPkg) {
                lastPkg = pkg
                Store.insertAsync(Ev(System.currentTimeMillis(), "fg", pkg, "桌面", "", ""))
            }
            return
        }
        val label = Apps.label(this, pkg)
        val title = digest(event)
        val now = System.currentTimeMillis()
        val changed = pkg != lastPkg || (title.isNotBlank() && title != lastTitle)
        if (!changed && now - lastWindowAt < 20_000) return
        val kind = if (pkg != lastPkg) "fg" else "window"
        lastPkg = pkg
        if (title.isNotBlank()) lastTitle = title
        lastWindowAt = now
        Store.insertAsync(Ev(now, kind, pkg, label, title, ""))
        sample(pkg)
    }

    private fun onClick(event: AccessibilityEvent) {
        val pkg = event.packageName?.toString() ?: return
        if (Apps.isIgnored(pkg)) return
        val now = System.currentTimeMillis()
        if (now - lastClickAt < 700) return
        val raw = event.text?.mapNotNull { it?.toString() }?.joinToString("")?.trim().orEmpty()
            .ifEmpty { event.contentDescription?.toString()?.trim().orEmpty() }
        if (now < suppressClickUntil && raw.contains("跳过")) return
        if (raw.length !in 1..16) return
        if (Redact.sensitive(false, raw)) return
        if (raw.all { it.isDigit() }) return
        lastClickAt = now
        Store.insertAsync(Ev(now, "click", pkg, Apps.label(this, pkg), "", Redact.clean(raw)))
    }

    private fun onText(event: AccessibilityEvent) {
        val pkg = event.packageName?.toString() ?: return
        if (Apps.isIgnored(pkg)) return
        val src = event.source
        val password: Boolean
        val hint: String
        val id: String
        try {
            password = src?.isPassword == true
            hint = src?.hintText?.toString().orEmpty()
            id = src?.viewIdResourceName.orEmpty()
        } finally {
            try {
                src?.recycle()
            } catch (_: Exception) {
            }
        }
        if (Redact.sensitive(password, hint) || Redact.sensitive(false, id)) return
        val typed = event.text?.joinToString("")?.trim().orEmpty()
        val searchy = hint.contains("搜") ||
            hint.contains("search", true) ||
            id.contains("search", true) ||
            (event.className?.toString()?.contains("Search", true) == true)
        if (searchy && typed.length in 2..200 && !Redact.sensitive(false, typed)) {
            noteSearch(pkg, Apps.label(this, pkg), typed)
        } else if (typed.length >= 2) {
            noteType(pkg, Apps.label(this, pkg), typed)
        }
    }

    private fun noteType(pkg: String, label: String, text: String) {
        val cleaned = Redact.passage(text, 500)
        if (cleaned.length < 2) return
        typeText[pkg] = cleaned
        typeFlush[pkg]?.let { handler.removeCallbacks(it) }
        val r = Runnable {
            val latest = typeText.remove(pkg).orEmpty()
            if (latest.length < 2 || !Prefs(this).monitoring) return@Runnable
            Store.insertAsync(Ev(System.currentTimeMillis(), "type", pkg, label, "", latest))
        }
        typeFlush[pkg] = r
        handler.postDelayed(r, 3500)
    }

    private fun noteSearch(pkg: String, label: String, text: String) {
        val cleaned = Redact.passage(text, 120)
        if (cleaned.length < 2) return
        searchTask?.let { handler.removeCallbacks(it) }
        val r = Runnable {
            if (!Prefs(this).monitoring) return@Runnable
            Store.insertAsync(Ev(System.currentTimeMillis(), "search", pkg, label, "", cleaned))
        }
        searchTask = r
        handler.postDelayed(r, 1600)
    }

    private fun sample(pkg: String) {
        if (Apps.isIgnored(pkg)) return
        val now = System.currentTimeMillis()
        if (pkg == lastSamplePkg && now - lastSampleAt < 1_500) return
        val root = rootInActiveWindow ?: return
        val active = root.packageName?.toString().orEmpty()
        if (active.isNotBlank() && active != pkg) {
            try {
                root.recycle()
            } catch (_: Exception) {
            }
            return
        }
        lastSampleAt = now
        lastSamplePkg = pkg
        val label = Apps.label(this, pkg)
        val text = try {
            harvest(root, Apps.category(pkg, label) == "chat")
        } catch (_: Exception) {
            ""
        } finally {
            try {
                root.recycle()
            } catch (_: Exception) {
            }
        }
        if (text.length < 2) return
        if (isSplashAd(text)) {
            flushHeld(now)
            return
        }
        if (heldText.isNotEmpty() && heldPkg == pkg && sameScreen(heldText, text)) {
            val sec = ((now - heldSince) / 1000L).toInt().coerceAtLeast(1)
            if (sec >= 3 && sec - heldSavedSec >= 5) {
                heldSavedSec = sec
                Store.replaceDwell(Ev(heldSince, "read", heldPkg, heldLabel, sec.toString(), heldText))
            }
            return
        }
        flushHeld(now)
        heldText = text
        heldPkg = pkg
        heldLabel = label
        heldSince = now
        heldSavedSec = 0
        lastPassage = text
    }

    private fun flushHeld(now: Long) {
        if (heldText.length < 2 || heldSince <= 0L) {
            heldText = ""
            heldSince = 0L
            return
        }
        val sec = ((now - heldSince) / 1000L).toInt().coerceIn(1, 3_600)
        Store.replaceDwell(Ev(heldSince, "read", heldPkg, heldLabel, sec.toString(), heldText))
        heldText = ""
        heldSince = 0L
        heldSavedSec = 0
    }

    private fun isSplashAd(text: String): Boolean {
        return text.contains("广告") && text.contains("跳过")
    }

    private fun maybeSkipAd(pkg: String) {
        if (pkg != "com.tencent.mm") return
        val now = System.currentTimeMillis()
        if (now - lastAdTry < 450) return
        lastAdTry = now
        val roots = ArrayList<AccessibilityNodeInfo>()
        try {
            for (w in windows.orEmpty()) {
                val r = w.root ?: continue
                if (r.packageName?.toString() == "com.tencent.mm") roots.add(r) else r.recycle()
            }
        } catch (_: Exception) {
        }
        if (roots.isEmpty()) {
            val r = rootInActiveWindow ?: return
            roots.add(r)
        }
        var tapped = false
        try {
            for (root in roots) {
                if (skipIn(root)) {
                    tapped = true
                    break
                }
            }
        } catch (_: Exception) {
        } finally {
            for (r in roots) {
                try {
                    r.recycle()
                } catch (_: Exception) {
                }
            }
        }
        if (tapped) suppressClickUntil = now + 900
    }

    private fun skipIn(root: AccessibilityNodeInfo): Boolean {
        val skips = root.findAccessibilityNodeInfosByText("跳过").orEmpty()
        val ads = root.findAccessibilityNodeInfosByText("广告").orEmpty()
        val zeros = root.findAccessibilityNodeInfosByText("0秒").orEmpty()
        try {
            if (ads.isEmpty() && zeros.isEmpty()) return false
            val dm = resources.displayMetrics
            val sw = dm.widthPixels
            val sh = dm.heightPixels
            var best: Rect? = null
            var bestArea = Int.MAX_VALUE
            for (n in skips) {
                val label = nodeLabel(n)
                if (!label.contains("跳过") || label.length > 10) continue
                val rect = Rect()
                n.getBoundsInScreen(rect)
                if (rect.width() <= 8 || rect.height() <= 8) continue
                val area = rect.width() * rect.height()
                val nearTop = rect.centerY() < sh * 0.25
                val small = rect.width() < sw * 0.6 && rect.height() < sh * 0.14
                if (nearTop && small && area < bestArea) {
                    best = Rect(rect)
                    bestArea = area
                }
            }
            if (best != null) {
                tap(best.centerX().toFloat(), best.centerY().toFloat())
                return true
            }
            val countdown = zeros.isNotEmpty()
            val sawSkip = skips.any { nodeLabel(it).contains("跳过") }
            val sawAd = ads.any { nodeLabel(it).contains("广告") }
            if (sawSkip && sawAd && countdown) {
                tap(sw * 0.22f, sh * 0.088f)
                return true
            }
            return false
        } finally {
            for (n in skips + ads + zeros) {
                try {
                    n.recycle()
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun nodeLabel(node: AccessibilityNodeInfo): String {
        val text = node.text?.toString()?.trim().orEmpty()
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        return if (text.isNotEmpty()) text else desc
    }

    private fun tap(x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 50))
            .build()
        dispatchGesture(gesture, null, null)
    }

    private fun harvest(root: AccessibilityNodeInfo, chat: Boolean): String {
        val lines = ArrayList<String>(64)
        val seenLine = HashSet<String>()
        var seen = 0
        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 16 || seen > 480) return
            seen++
            if (!node.isPassword && lines.size < 160) {
                addLine(lines, seenLine, node.text?.toString().orEmpty())
                addLine(lines, seenLine, node.contentDescription?.toString().orEmpty())
            }
            val n = minOf(node.childCount, 30)
            for (i in 0 until n) {
                val c = node.getChild(i) ?: continue
                try {
                    walk(c, depth + 1)
                } finally {
                    try {
                        c.recycle()
                    } catch (_: Exception) {
                    }
                }
            }
        }
        walk(root, 0)
        val use = if (chat) lines.takeLast(100) else lines.take(100)
        return Redact.page(use.joinToString("\n"), 4000)
    }

    private fun addLine(lines: ArrayList<String>, seen: HashSet<String>, raw: String) {
        val t = raw.replace(Regex("\\s+"), " ").trim()
        if (!keepLine(t) || !seen.add(t)) return
        lines.add(t)
    }

    private fun keepLine(t: String): Boolean {
        if (t.length !in 1..240) return false
        if (t in chrome) return false
        if (t.matches(Regex(".{0,8}(按钮|图片|链接|复选框|开关)"))) return false
        if (t.count { it.isDigit() } > t.length * 0.7) return false
        val han = t.count { it.code in 0x4E00..0x9FFF }
        val letters = t.count { it.isLetter() }
        if (han < 1 && letters < 3) return false
        return !Redact.sensitive(false, t)
    }

    private fun sameScreen(prev: String, next: String): Boolean {
        if (prev.isEmpty()) return false
        if (prev == next) return true
        val a = prev.lineSequence().filter { it.length >= 2 }.toSet()
        val b = next.lineSequence().filter { it.length >= 2 }.toSet()
        if (a.isEmpty() || b.isEmpty()) return false
        val inter = a.count { it in b }
        val union = a.size + b.size - inter
        return union > 0 && inter * 100 / union >= 82
    }

    private fun digest(event: AccessibilityEvent): String {
        val direct = event.text?.mapNotNull { it?.toString()?.trim() }?.filter { it.length in 2..36 }.orEmpty()
        val fromEvent = best(direct)
        if (fromEvent.isNotBlank()) return fromEvent
        val root = rootInActiveWindow ?: return ""
        return try {
            val out = ArrayList<String>(8)
            var seen = 0
            fun walk(node: AccessibilityNodeInfo?, depth: Int) {
                if (node == null || depth > 5 || out.size >= 8 || seen > 28) return
                seen++
                if (!node.isPassword) {
                    val t = node.text?.toString()?.trim().orEmpty()
                    if (t.length in 2..32) out.add(t)
                }
                val n = minOf(node.childCount, 6)
                for (i in 0 until n) {
                    val c = node.getChild(i) ?: continue
                    try {
                        walk(c, depth + 1)
                    } finally {
                        try {
                            c.recycle()
                        } catch (_: Exception) {
                        }
                    }
                }
            }
            walk(root, 0)
            best(out)
        } catch (_: Exception) {
            ""
        } finally {
            try {
                root.recycle()
            } catch (_: Exception) {
            }
        }
    }

    private fun best(cands: List<String>): String {
        return cands
            .map { it.trim() }
            .filter { it.length in 2..32 }
            .filter { !it.matches(Regex("\\d{1,2}:\\d{2}")) }
            .filter { !Redact.sensitive(false, it) }
            .maxByOrNull { it.length }
            ?.let { Redact.clean(it) }
            .orEmpty()
    }
}
