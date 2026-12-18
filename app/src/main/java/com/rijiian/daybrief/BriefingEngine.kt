package com.rijiian.daybrief

data class Stats(
    val screenMin: Int,
    val unlocks: Int,
    val appCount: Int,
    val top: List<Pair<String, Int>>,
)

data class Composed(
    val screenMin: Int,
    val headline: String,
    val body: String,
)

private class Session(
    val start: Long,
    var end: Long,
    val pkg: String,
    val label: String,
    val cat: String,
) {
    val titles = LinkedHashSet<String>()
    val clicks = LinkedHashSet<String>()
    val searches = LinkedHashSet<String>()
    var typed: Int = 0
    val durMin: Int get() = ((end - start) / 60000L).toInt().coerceAtLeast(0)
}

object BriefingEngine {
    private val boringTitle = setOf("首页", "发现", "推荐", "消息", "主页", "Home", "关注")
    private val boringClick = setOf("返回", "取消", "关闭", "确定", "允许", "拒绝", "主屏幕", "更多")

    fun stats(events: List<Ev>, now: Long): Stats {
        val sessions = sessions(events, now)
        return statsOf(sessions, events)
    }

    fun compose(events: List<Ev>, now: Long): Composed {
        val sessions = sessions(events, now)
        val st = statsOf(sessions, events)
        val memorable = sessions.filter { score(it) > 0 }.sortedByDescending { score(it) }.take(8).sortedBy { it.start }
        val date = Times.dateLabel(now)
        if (memorable.isEmpty()) {
            val names = sessions.map { it.label }.filter { it.isNotBlank() }.distinct().take(6)
            val seen = if (names.isEmpty()) "今天几乎没有记下使用。" else "今天只记下打开过${names.joinToString("、")}。"
            val body = """
                日笺 · $date

                $seen
                页面、点击和搜索还没记下来。打开「无障碍」之后，再生成一次，简报才会写成看过什么、点过什么。

                —— 只保存在这台手机上
            """.trimIndent()
            return Composed(st.screenMin, "今天还没有页面记录", body)
        }

        val grouped = linkedMapOf<Int, MutableList<Session>>()
        for (s in memorable) grouped.getOrPut(periodKey(s.start)) { mutableListOf() }.add(s)
        val diary = buildString {
            for ((key, list) in grouped.toSortedMap()) {
                val lines = list.mapNotNull { moment(it) }
                if (lines.isEmpty()) continue
                if (isNotEmpty()) append("\n\n")
                append(periodName(key))
                append("。")
                append(lines.joinToString(""))
            }
        }
        val marks = highlights(memorable)
        val body = buildString {
            append("日笺 · $date\n\n")
            append("今天屏幕上留下来的，是这几处。\n\n")
            append(diary)
            if (marks.isNotBlank()) {
                append("\n\n值得记住\n")
                append(marks)
            }
            append("\n\n—— 只保存在这台手机上")
        }
        val headline = marks.lineSequence().firstOrNull()?.take(28)?.ifBlank { null } ?: "今天的日笺"
        return Composed(st.screenMin, headline, body)
    }

    private fun statsOf(sessions: List<Session>, events: List<Ev>): Stats {
        val screenMin = sessions.sumOf { it.durMin }.coerceAtMost(18 * 60)
        var unlocks = events.count { it.kind == "unlock" }
        if (unlocks == 0 && sessions.isNotEmpty()) {
            var est = 0
            var prevEnd = 0L
            for (s in sessions) {
                if (prevEnd == 0L || s.start - prevEnd > 3 * 60_000) est++
                prevEnd = s.end
            }
            unlocks = est
        }
        val byApp = linkedMapOf<String, Int>()
        for (s in sessions) byApp[s.label] = (byApp[s.label] ?: 0) + s.durMin
        val top = byApp.entries.filter { it.value >= 1 }.sortedByDescending { it.value }.take(5).map { it.key to it.value }
        return Stats(screenMin, unlocks, byApp.size, top)
    }

    private fun sessions(events: List<Ev>, now: Long): List<Session> {
        val sorted = events.sortedBy { it.ts }
        val out = mutableListOf<Session>()
        var cur: Session? = null
        fun close(at: Long) {
            val s = cur ?: return
            val end = at.coerceAtLeast(s.start).coerceAtMost(s.start + 3 * 3600_000)
            s.end = end
            if (end - s.start >= 15_000 || s.searches.isNotEmpty() || s.titles.isNotEmpty() || s.clicks.isNotEmpty() || s.typed > 0) out.add(s)
            cur = null
        }
        for (e in sorted) {
            when (e.kind) {
                "fg", "window" -> {
                    if (Apps.isIgnored(e.pkg)) {
                        if (e.kind == "fg") close(e.ts)
                        continue
                    }
                    val label = e.label.ifBlank { e.pkg.substringAfterLast('.') }
                    if (cur == null || cur!!.pkg != e.pkg) {
                        close(e.ts)
                        cur = Session(e.ts, e.ts, e.pkg, label, Apps.category(e.pkg, label))
                    }
                    val title = e.title.trim()
                    if (title.length in 2..32 && title != label && title !in boringTitle) cur!!.titles.add(title)
                }
                "bg" -> if (cur != null && (e.pkg.isBlank() || e.pkg == cur!!.pkg)) close(e.ts)
                "screen_off" -> close(e.ts)
                "click" -> {
                    val d = e.detail.trim()
                    if (d.length in 1..16 && d !in boringClick) cur?.clicks?.add(d)
                }
                "search" -> if (e.detail.isNotBlank()) cur?.searches?.add(e.detail.trim())
                "type" -> cur?.let { it.typed += e.detail.toIntOrNull()?.coerceIn(1, 400) ?: 1 }
            }
        }
        close(now)
        return merge(out)
    }

    private fun merge(list: List<Session>): List<Session> {
        val out = mutableListOf<Session>()
        for (s in list) {
            val prev = out.lastOrNull()
            if (prev != null && prev.pkg == s.pkg && s.start - prev.end in 0..90_000) {
                prev.end = maxOf(prev.end, s.end)
                prev.titles.addAll(s.titles)
                prev.clicks.addAll(s.clicks)
                prev.searches.addAll(s.searches)
                prev.typed += s.typed
            } else {
                out.add(s)
            }
        }
        return out
    }

    private fun score(s: Session): Int {
        var n = s.searches.size * 8 + s.titles.size * 4 + s.clicks.size * 3
        if (s.typed >= 8) n += 6 else if (s.typed > 0) n += 2
        return n
    }

    private fun moment(s: Session): String? {
        val titles = s.titles.take(2)
        val searches = s.searches.take(2)
        val clicks = s.clicks.take(2)
        if (titles.isEmpty() && searches.isEmpty() && clicks.isEmpty() && s.typed == 0) return null
        val sb = StringBuilder()
        when {
            searches.isNotEmpty() -> {
                sb.append("在${s.label}搜了「${searches.joinToString("」「")}」")
                if (titles.isNotEmpty()) sb.append("，页面是「${titles.joinToString("」「")}」")
            }
            titles.isNotEmpty() -> sb.append("看了${s.label}的「${titles.joinToString("」「")}」")
            else -> sb.append("在${s.label}")
        }
        if (clicks.isNotEmpty()) {
            if (titles.isEmpty() && searches.isEmpty()) sb.append("点了${clicks.joinToString("、")}")
            else sb.append("，点了${clicks.joinToString("、")}")
        }
        if (s.typed >= 8) sb.append("，写了一段")
        else if (s.typed > 0) sb.append("，写了几句")
        sb.append("。")
        return sb.toString()
    }

    private fun highlights(sessions: List<Session>): String {
        val searches = sessions.flatMap { it.searches }.distinct().take(4)
        val titles = sessions.flatMap { it.titles }.distinct().take(4)
        val clicks = sessions.flatMap { it.clicks }.distinct().take(4)
        val wrote = sessions.any { it.typed >= 8 }
        val bits = mutableListOf<String>()
        if (searches.isNotEmpty()) bits += "搜过「${searches.joinToString("」「")}」"
        if (titles.isNotEmpty()) bits += "看过「${titles.joinToString("」「")}」"
        if (clicks.isNotEmpty()) bits += "点过${clicks.joinToString("、")}"
        if (wrote) bits += "有一段是自己写下的"
        if (bits.isEmpty()) return ""
        return bits.joinToString("。") + "。"
    }

    private fun periodKey(ts: Long): Int {
        val h = Times.hour(ts)
        return when {
            h < 5 -> 0
            h < 12 -> 1
            h < 18 -> 2
            h < 23 -> 3
            else -> 4
        }
    }

    private fun periodName(key: Int): String = when (key) {
        0, 4 -> "深夜"
        1 -> "上午"
        2 -> "下午"
        else -> "晚上"
    }
}
