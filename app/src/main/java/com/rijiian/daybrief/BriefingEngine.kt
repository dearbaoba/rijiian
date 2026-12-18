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
    val reads = LinkedHashSet<String>()
    val written = LinkedHashSet<String>()
    val playing = LinkedHashSet<String>()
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
        val memorable = sessions.filter { score(it) > 0 }.sortedByDescending { score(it) }.take(6).sortedBy { it.start }
        val date = Times.dateLabel(now)
        if (memorable.isEmpty()) {
            val names = sessions.map { it.label }.filter { it.isNotBlank() }.distinct().take(6)
            val seen = if (names.isEmpty()) "今天几乎没有记下使用。" else "今天只记下打开过${names.joinToString("、")}。"
            val body = """
                日笺 · $date

                $seen
                $seen
                文章、聊天、输入和正在播放的内容，要打开「无障碍」才会出现在屏幕文字里。歌名和视频名还要在系统里允许日笺读取通知。听得见但屏幕上没有字的声音，记不下来。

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
            append("今天实际留下的，是这些。\n\n")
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
            if (
                end - s.start >= 15_000 || s.searches.isNotEmpty() || s.titles.isNotEmpty() ||
                s.clicks.isNotEmpty() || s.typed > 0 || s.reads.isNotEmpty() ||
                s.written.isNotEmpty() || s.playing.isNotEmpty()
            ) {
                out.add(s)
            }
            cur = null
        }
        fun ensure(e: Ev): Session {
            val label = e.label.ifBlank { e.pkg.substringAfterLast('.') }
            if (cur == null || cur!!.pkg != e.pkg) {
                close(e.ts)
                cur = Session(e.ts, e.ts, e.pkg, label, Apps.category(e.pkg, label))
            }
            return cur!!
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
                "search" -> if (e.detail.isNotBlank()) ensure(e).searches.add(clipQuote(e.detail))
                "read" -> if (e.detail.length >= 4) ensure(e).reads.add(clipQuote(e.detail))
                "media" -> if (e.detail.length >= 2) ensure(e).playing.add(clipQuote(e.detail))
                "type" -> {
                    val d = e.detail.trim()
                    val n = d.toIntOrNull()
                    if (n != null) cur?.let { it.typed += n.coerceIn(1, 400) }
                    else if (d.length >= 2) ensure(e).written.add(clipQuote(d))
                }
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
                prev.reads.addAll(s.reads)
                prev.written.addAll(s.written)
                prev.playing.addAll(s.playing)
                prev.typed += s.typed
            } else {
                out.add(s)
            }
        }
        return out
    }

    private fun clipQuote(raw: String): String {
        val s = raw.trim().replace(Regex("\\s+"), " ")
        return if (s.length <= 72) s else s.take(72) + "…"
    }

    private fun score(s: Session): Int {
        var n = s.reads.size * 10 + s.written.size * 9 + s.playing.size * 8 + s.searches.size * 6
        n += s.titles.size * 2
        if (s.typed >= 8) n += 2
        return n
    }

    private fun moment(s: Session): String? {
        val bits = mutableListOf<String>()
        val play = s.playing.firstOrNull()
        val read = s.reads.firstOrNull()
        val wrote = s.written.firstOrNull()
        val search = s.searches.take(2)
        if (play != null) bits += "在听「$play」"
        if (read != null) {
            val verb = when (s.cat) {
                "chat" -> "聊天里是"
                "video" -> "画面上是"
                "browser" -> "读到"
                "music" -> "播放页上是"
                else -> "屏幕上是"
            }
            bits += "${s.label}$verb「$read」"
        } else if (play == null && s.titles.isNotEmpty()) {
            bits += "在${s.label}看到「${s.titles.first()}」"
        }
        if (search.isNotEmpty()) bits += "还搜了「${search.joinToString("」「")}」"
        if (wrote != null) bits += "自己写下「$wrote」"
        else if (s.typed >= 8 && read == null) bits += "在${s.label}写过一段，正文当时没留下"
        if (bits.isEmpty()) return null
        return bits.joinToString("，") + "。"
    }

    private fun highlights(sessions: List<Session>): String {
        val bits = mutableListOf<String>()
        for (s in sessions) {
            s.written.firstOrNull()?.let { bits += "写下「$it」" }
            s.reads.firstOrNull()?.let { bits += "「$it」" }
            s.playing.firstOrNull()?.let { bits += "听了「$it」" }
            s.searches.firstOrNull()?.let { bits += "找过「$it」" }
            if (bits.size >= 4) break
        }
        if (bits.isEmpty()) return ""
        return "今天比较清楚的是：" + bits.take(4).joinToString("，") + "。"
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
