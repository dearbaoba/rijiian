package com.rijiian.daybrief

import android.accessibilityservice.AccessibilityService
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class DayAccessibilityService : AccessibilityService() {
    private val handler = Handler(Looper.getMainLooper())
    private var lastPkg = ""
    private var lastTitle = ""
    private var lastWindowAt = 0L
    private var lastClickAt = 0L
    private val typeCount = HashMap<String, Int>()
    private val typeFlush = HashMap<String, Runnable>()
    private var searchTask: Runnable? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        try {
            if (event == null) return
            if (!Prefs(this).monitoring) return
            when (event.eventType) {
                AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> onWindow(event)
                AccessibilityEvent.TYPE_VIEW_CLICKED -> onClick(event)
                AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> onText(event)
            }
        } catch (_: Exception) {
        }
    }

    override fun onInterrupt() = Unit

    private fun onWindow(event: AccessibilityEvent) {
        val pkg = event.packageName?.toString() ?: return
        if (Apps.isIgnored(pkg)) {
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
    }

    private fun onClick(event: AccessibilityEvent) {
        val pkg = event.packageName?.toString() ?: return
        if (Apps.isIgnored(pkg)) return
        val now = System.currentTimeMillis()
        if (now - lastClickAt < 700) return
        val raw = event.text?.mapNotNull { it?.toString() }?.joinToString("")?.trim().orEmpty()
            .ifEmpty { event.contentDescription?.toString()?.trim().orEmpty() }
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
        if (searchy && typed.length in 2..60 && !Redact.sensitive(false, typed)) {
            noteSearch(pkg, Apps.label(this, pkg), typed)
        } else if (typed.isNotEmpty()) {
            noteType(pkg, Apps.label(this, pkg))
        }
    }

    private fun noteType(pkg: String, label: String) {
        typeCount[pkg] = (typeCount[pkg] ?: 0) + 1
        typeFlush[pkg]?.let { handler.removeCallbacks(it) }
        val r = Runnable {
            val n = typeCount[pkg] ?: 0
            typeCount[pkg] = 0
            if (n <= 0 || !Prefs(this).monitoring) return@Runnable
            Store.insertAsync(Ev(System.currentTimeMillis(), "type", pkg, label, "", n.coerceAtMost(400).toString()))
        }
        typeFlush[pkg] = r
        handler.postDelayed(r, 4000)
    }

    private fun noteSearch(pkg: String, label: String, text: String) {
        val cleaned = Redact.clean(text)
        if (cleaned.length < 2) return
        searchTask?.let { handler.removeCallbacks(it) }
        val r = Runnable {
            if (!Prefs(this).monitoring) return@Runnable
            Store.insertAsync(Ev(System.currentTimeMillis(), "search", pkg, label, "", cleaned))
        }
        searchTask = r
        handler.postDelayed(r, 1600)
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
