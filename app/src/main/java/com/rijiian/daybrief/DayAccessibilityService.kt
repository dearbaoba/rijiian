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
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class DayAccessibilityService : AccessibilityService() {
    private val handler = Handler(Looper.getMainLooper())
    private val swipe = AutoSwipe(this)
    private var screenReceiver: BroadcastReceiver? = null
    private val prefWatch = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "autoswipe" || key == "monitoring" || key == "swipe_off") swipe.sync()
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
    private var viewOriginalUntil = 0L
    private var sendOriginalUntil = 0L
    private var viewOriginalTries = 0
    private var sendOriginalTries = 0
    private var lastWxClass = ""
    private val typeText = HashMap<String, String>()
    private val typeFlush = HashMap<String, Runnable>()
    private var searchTask: Runnable? = null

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
        live = this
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
        if (live === this) live = null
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

    companion object {
        @Volatile private var live: DayAccessibilityService? = null

        fun stopSwipe() {
            live?.swipe?.interrupt("停止")
        }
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
            if (pkgNow == "com.tencent.mm" && event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                val cls = event.className?.toString().orEmpty()
                if (cls.isNotBlank() && cls != lastWxClass && !cls.startsWith("android.")) {
                    lastWxClass = cls
                    viewOriginalTries = 0
                    sendOriginalTries = 0
                    viewOriginalUntil = 0L
                    sendOriginalUntil = 0L
                    RunLog.line("微信界面 ${cls.substringAfterLast('.')}")
                }
            }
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
        if (now < suppressClickUntil && (raw.contains("跳过") || raw.contains("原图"))) return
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
        if (text.length < 2 || ScreenText.meaningful(text) == null) {
            if (heldText.isNotEmpty() && !sameScreen(heldText, text)) flushHeld(now)
            return
        }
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
        val prefs = Prefs(this)
        if (!prefs.wechatAd && !prefs.wechatOriginal) return
        val now = System.currentTimeMillis()
        if (now - lastAdTry < 160) return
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
            if (prefs.wechatAd) {
                for (root in roots) {
                    if (skipIn(root)) {
                        tapped = true
                        break
                    }
                }
            }
            if (!tapped && prefs.wechatOriginal) {
                for (root in roots) {
                    if (imageIn(root)) {
                        tapped = true
                        break
                    }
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

    private fun imageIn(root: AccessibilityNodeInfo): Boolean {
        val nodes = root.findAccessibilityNodeInfosByText("原图").orEmpty()
        try {
            val height = resources.displayMetrics.heightPixels
            var view: AccessibilityNodeInfo? = null
            var viewRect = Rect()
            var send: AccessibilityNodeInfo? = null
            var sendRect = Rect()
            for (n in nodes) {
                val label = nodeLabel(n)
                val rect = Rect()
                n.getBoundsInScreen(rect)
                if (rect.width() < 8 || rect.height() < 8) continue
                if (label.contains("查看原图") && label.length <= 20) {
                    view = n
                    viewRect = rect
                } else if (!label.contains("查看") && label.startsWith("原图") && label.length <= 14 && rect.centerY() > height * 0.72) {
                    send = n
                    sendRect = rect
                }
            }
            val now = System.currentTimeMillis()
            val (sw, sh) = screen()
            if (view != null && now >= viewOriginalUntil) {
                press(view, viewRect)
                viewOriginalUntil = now + 1_200
                RunLog.line("查看原图")
                return true
            }
            if (send != null && now >= sendOriginalUntil) {
                val on = checked(send)
                if (on == true) return false
                press(send, sendRect)
                sendOriginalUntil = now + 2_500
                RunLog.line("勾选原图")
                return true
            }
            val cls = lastWxClass
            if (viewOriginalTries < 2 && now >= viewOriginalUntil && isImageViewer(cls)) {
                val x = sw * 0.148f
                val y = sh * 0.946f
                tap(x, y)
                viewOriginalTries += 1
                viewOriginalUntil = now + 900
                RunLog.line("查看原图 ${x.toInt()},${y.toInt()}")
                return true
            }
            if (sendOriginalTries < 1 && now >= sendOriginalUntil && cls.contains("AlbumPreview")) {
                val x = sw * 0.50f
                val y = sh * 0.934f
                tap(x, y)
                sendOriginalTries += 1
                sendOriginalUntil = now + 2_500
                RunLog.line("勾选原图 ${x.toInt()},${y.toInt()}")
                return true
            }
            return false
        } finally {
            for (n in nodes) {
                try {
                    n.recycle()
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun checked(node: AccessibilityNodeInfo): Boolean? {
        fun read(n: AccessibilityNodeInfo): Boolean? {
            if (n.isCheckable) return n.isChecked
            val desc = n.contentDescription?.toString().orEmpty()
            if (desc.contains("已选") || desc.contains("选中")) return true
            if (desc.contains("未选")) return false
            return null
        }
        read(node)?.let { return it }
        val parent = node.parent ?: return null
        try {
            read(parent)?.let { return it }
            val n = minOf(parent.childCount, 8)
            for (i in 0 until n) {
                val child = parent.getChild(i) ?: continue
                try {
                    read(child)?.let { return it }
                } finally {
                    try {
                        child.recycle()
                    } catch (_: Exception) {
                    }
                }
            }
            return null
        } finally {
            try {
                parent.recycle()
            } catch (_: Exception) {
            }
        }
    }

    private fun press(node: AccessibilityNodeInfo, rect: Rect) {
        if (node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return
        val parent = node.parent
        try {
            if (parent != null && parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return
        } finally {
            try {
                parent?.recycle()
            } catch (_: Exception) {
            }
        }
        tap(rect.centerX().toFloat(), rect.centerY().toFloat())
    }

    private fun skipIn(root: AccessibilityNodeInfo): Boolean {
        val ads = root.findAccessibilityNodeInfosByText("广告").orEmpty()
        try {
            if (ads.none { val label = nodeLabel(it); label.contains("广告") && label.length <= 8 }) return false
            val (sw, sh) = screen()
            var popup = false
            for (n in ads) {
                val label = nodeLabel(n)
                if (!label.contains("广告") || label.length > 8) continue
                val rect = Rect()
                n.getBoundsInScreen(rect)
                if (rect.centerY() in (sh * 0.18).toInt()..(sh * 0.62).toInt()) {
                    popup = true
                    break
                }
            }
            if (popup) {
                val x = sw * 0.893f
                val y = sh * 0.248f
                tap(x, y)
                RunLog.line("关掉广告叉 ${x.toInt()},${y.toInt()}")
                return true
            }
            val skips = root.findAccessibilityNodeInfosByText("跳过").orEmpty()
            try {
                var best: Rect? = null
                var bestArea = Int.MAX_VALUE
                for (n in skips) {
                    val label = nodeLabel(n)
                    if (!label.contains("跳过") || label.length > 10) continue
                    val rect = Rect()
                    n.getBoundsInScreen(rect)
                    if (rect.centerY() >= sh * 0.25 || rect.width() !in 9 until (sw * 0.6).toInt()) continue
                    val area = rect.width() * rect.height()
                    if (area < bestArea) {
                        best = Rect(rect)
                        bestArea = area
                    }
                }
                val at = best ?: return false
                tap(at.centerX().toFloat(), at.centerY().toFloat())
                return true
            } finally {
                for (n in skips) {
                    try {
                        n.recycle()
                    } catch (_: Exception) {
                    }
                }
            }
        } finally {
            for (n in ads) {
                try {
                    n.recycle()
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun skipInSlow(root: AccessibilityNodeInfo): Boolean {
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
            if (closeCard(root, ads, sw, sh)) return true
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

    private fun closeCard(root: AccessibilityNodeInfo, ads: List<AccessibilityNodeInfo>, sw: Int, sh: Int): Boolean {
        val labeled = ArrayList<AccessibilityNodeInfo>()
        try {
            for (word in listOf("关闭", "关闭广告", "×", "✕")) {
                labeled += root.findAccessibilityNodeInfosByText(word).orEmpty()
            }
            var best: Rect? = null
            var bestArea = Int.MAX_VALUE
            for (n in labeled) {
                val label = nodeLabel(n)
                if (label.length > 6 || label.contains("领取") || label.contains("下载")) continue
                val rect = Rect()
                n.getBoundsInScreen(rect)
                if (!closeZone(rect, sw, sh)) continue
                val area = rect.width() * rect.height()
                if (area < bestArea) {
                    best = Rect(rect)
                    bestArea = area
                }
            }
            if (best != null) {
                tap(best.centerX().toFloat(), best.centerY().toFloat())
                RunLog.line("关掉广告叉")
                return true
            }
            val offer = offerRect(root) ?: return false
            val corner = topRightControl(root, sw, sh)
            if (corner != null && closeZone(corner, sw, sh)) {
                val nx = corner.centerX() / sw.toFloat()
                val ny = corner.centerY() / sh.toFloat()
                if (nx in 0.82f..0.95f && ny in 0.18f..0.32f) {
                    tap(corner.centerX().toFloat(), corner.centerY().toFloat())
                    RunLog.line("关掉广告叉 ${corner.centerX()},${corner.centerY()}")
                    return true
                }
            }
            val x = sw * 0.893f
            val y = sh * 0.248f
            tap(x, y)
            RunLog.line("关掉广告叉 ${x.toInt()},${y.toInt()}")
            return true
        } finally {
            for (n in labeled) {
                try {
                    n.recycle()
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun closeZone(rect: Rect, sw: Int, sh: Int): Boolean {
        if (rect.width() !in 12..(sw / 5) || rect.height() !in 12..(sh / 7)) return false
        return rect.centerX() > sw * 0.68 && rect.centerY() > sh * 0.16 && rect.centerY() < sh * 0.55
    }

    private fun topRightControl(root: AccessibilityNodeInfo, sw: Int, sh: Int): Rect? {
        var best: Rect? = null
        var bestScore = Int.MIN_VALUE
        var seen = 0
        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 14 || seen > 260) return
            seen++
            val rect = Rect()
            node.getBoundsInScreen(rect)
            val label = nodeLabel(node)
            val clickable = node.isClickable || node.isFocusable
            if (clickable && closeZone(rect, sw, sh) && label.length <= 6 && !label.contains("领取")) {
                val score = rect.centerX() - rect.centerY()
                if (score > bestScore) {
                    bestScore = score
                    best = Rect(rect)
                }
            }
            val n = minOf(node.childCount, 16)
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
        walk(root, 0)
        return best
    }

    private fun offerRect(root: AccessibilityNodeInfo): Rect? {
        val words = listOf("了解更多", "了解详情", "领取优惠", "立即购买", "立即抢购", "立即领取", "立即下载", "马上下载", "马上抢", "查看详情", "去看看", "立即打开", "免费领取")
        val found = ArrayList<AccessibilityNodeInfo>()
        var best: Rect? = null
        try {
            for (word in words) found += root.findAccessibilityNodeInfosByText(word).orEmpty()
            val sw = resources.displayMetrics.widthPixels
            for (n in found) {
                val label = nodeLabel(n)
                if (label.length > 12) continue
                if (words.none { label.contains(it) }) continue
                val rect = Rect()
                n.getBoundsInScreen(rect)
                if (rect.width() < sw * 0.35) continue
                if (best == null || rect.width() > best.width()) best = rect
            }
            return best
        } finally {
            for (n in found) {
                try {
                    n.recycle()
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun popupBadge(ads: List<AccessibilityNodeInfo>, offer: Rect, sw: Int, sh: Int): AccessibilityNodeInfo? {
        var best: AccessibilityNodeInfo? = null
        var bestTop = Int.MAX_VALUE
        for (n in ads) {
            val rect = badgeRect(n, sw, sh) ?: continue
            if (rect.centerY() > offer.top) continue
            if (rect.centerY() < sh * 0.12 || rect.centerY() > sh * 0.62) continue
            if (rect.top < bestTop) {
                best = n
                bestTop = rect.top
            }
        }
        return best
    }

    private fun badgeRect(node: AccessibilityNodeInfo, sw: Int, sh: Int): Rect? {
        val label = nodeLabel(node)
        if (!label.contains("广告") || label.length > 8) return null
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (rect.width() <= 0 || rect.width() > sw * 0.4 || rect.height() > sh * 0.12) return null
        return rect
    }

    private fun badgeNode(ads: List<AccessibilityNodeInfo>, sw: Int, sh: Int): AccessibilityNodeInfo? {
        return ads.firstOrNull { badgeRect(it, sw, sh) != null }
    }

    private fun cardAround(node: AccessibilityNodeInfo?, sw: Int, sh: Int): Rect? {
        if (node == null) return null
        var cur = node.parent ?: return null
        var hops = 0
        while (hops < 6) {
            val rect = Rect()
            cur.getBoundsInScreen(rect)
            val cardLike = rect.width() > sw * 0.55 && rect.width() < sw * 0.94 &&
                rect.height() in 160..(sh * 0.78).toInt()
            val parent = cur.parent
            try {
                cur.recycle()
            } catch (_: Exception) {
            }
            if (cardLike) return rect
            if (parent == null) break
            cur = parent
            hops++
        }
        return null
    }

    private fun nodeLabel(node: AccessibilityNodeInfo): String {
        val text = node.text?.toString()?.trim().orEmpty()
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        return if (text.isNotEmpty()) text else desc
    }

    private fun isImageViewer(cls: String): Boolean {
        return cls.contains("ImageGallery") || cls.contains("SnsBrowse") || cls.contains("SnsGallery") || cls.contains("MediaGallery")
    }

    private fun screen(): Pair<Int, Int> {
        val wm = getSystemService(WINDOW_SERVICE) as android.view.WindowManager
        if (Build.VERSION.SDK_INT >= 30) {
            val bounds = wm.currentWindowMetrics.bounds
            return bounds.width() to bounds.height()
        }
        val point = android.graphics.Point()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealSize(point)
        return point.x to point.y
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
        return ScreenText.keepLine(t) && !Redact.sensitive(false, t)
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
