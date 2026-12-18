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
        val date = Times.dateLabel(now)
        if (sessions.isEmpty()) {
            val body = """
                日笺 · $date

                今天几乎没有记下使用。
                到系统设置里打开「使用情况访问」。想在简报里看到页面和点击，再打开「无障碍」，然后回到日笺确认正在记录。

                —— 只保存在这台手机上
            """.trimIndent()
            return Composed(0, "今天几乎没有记录", body)
        }

        val topLine = if (st.top.isEmpty()) {
            ""
        } else {
            "最久的是" + st.top.take(3).joinToString("、") { "${it.first}（${Times.durText(it.second)}）" } + "。"
        }
        val head = buildString {
            append("今天屏幕亮着${Times.durText(st.screenMin)}")
            append("，解锁${st.unlocks}次")
            append("，用过${st.appCount}个应用。")
            if (topLine.isNotEmpty()) append(topLine)
        }

        val grouped = linkedMapOf<Int, MutableList<Session>>()
        for (s in sessions) {
            val key = periodKey(s.start)
            grouped.getOrPut(key) { mutableListOf() }.add(s)
        }
        val sectionText = buildString {
            for ((key, list) in grouped.toSortedMap()) {
                val picked = pick(list)
                if (picked.isEmpty()) continue
                append("\n\n")
                append(periodName(key))
                for (s in picked.sortedBy { it.start }) {
                    append("\n")
                    append(line(s))
                }
            }
        }

        val closing = closing(sessions)
        val body = "日笺 · $date\n\n$head$sectionText\n\n收束\n$closing\n\n—— 只保存在这台手机上"
        val headline = "今天屏幕亮着${Times.durText(st.screenMin)}"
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
            if (end - s.start >= 15_000 || s.searches.isNotEmpty()) out.add(s)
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

    private fun pick(list: List<Session>): List<Session> {
        val must = list.filter { it.searches.isNotEmpty() || it.durMin >= 8 }
        if (must.isEmpty()) return list.filter { it.durMin >= 3 }.take(2)
        val searches = list.filter { it.searches.isNotEmpty() }
        val rest = list.filter { it.searches.isEmpty() && it.durMin >= 8 }.sortedByDescending { it.durMin }
        return (searches + rest).distinct().take(5).sortedBy { it.start }
    }

    private fun line(s: Session): String {
        val bits = mutableListOf<String>()
        val title = s.titles.firstOrNull()
        var head = "${Times.hm(s.start)} ${s.label}"
        if (title != null) head += "「$title」"
        val dur = s.durMin.coerceAtLeast(1)
        bits += "$head，约${Times.durText(dur)}"
        if (s.searches.isNotEmpty()) bits += "搜过「${s.searches.take(2).joinToString("」「")}」"
        if (s.clicks.isNotEmpty()) bits += "点了${s.clicks.take(2).joinToString("、")}"
        if (s.typed >= 8) bits += "输入了一段文字"
        else if (s.typed > 0) bits += "有少量输入"
        return bits.joinToString("，") + "。"
    }

    private fun closing(sessions: List<Session>): String {
        val total = sessions.sumOf { it.durMin }.coerceAtLeast(1)
        fun sum(cat: String) = sessions.filter { it.cat == cat }.sumOf { it.durMin }
        val chat = sum("chat")
        val video = sum("video")
        val work = sum("work")
        val map = sum("map")
        val parts = mutableListOf<String>()
        when {
            work >= 30 && work >= chat && work >= video -> parts += "今天有一段比较完整的工作。"
            chat * 100 / total >= 28 && chat >= video -> parts += "今天大半时间在回消息。"
            video * 100 / total >= 28 -> parts += "看视频占了今天不少时间。"
            else -> parts += "今天的使用比较散。"
        }
        if (work >= 25 && parts.none { it.contains("工作") }) parts += "中间有一段办公。"
        if (map >= 8) parts += "有一段导航，像是出过门。"
        val longest = sessions.maxByOrNull { it.durMin }
        if (longest != null && longest.durMin >= 30) {
            parts += "最长的一段是${longest.label}，约${Times.durText(longest.durMin)}。"
        }
        if (sessions.any { Times.hour(it.start) >= 23 }) parts += "夜里屏幕还亮过一阵。"
        return parts.joinToString("")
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
