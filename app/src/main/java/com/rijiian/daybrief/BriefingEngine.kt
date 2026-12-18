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
        val picked = choose(sessions)
        val date = Times.dateLabel(now)
        if (picked.isEmpty()) {
            val names = sessions.map { it.label }.filter { it.isNotBlank() }.distinct().take(6)
            val seen = if (names.isEmpty()) "今天几乎没有记下使用。" else "今天只记下打开过${names.joinToString("、")}，屏幕上没有留下像生活的句子。"
            val body = """
                日笺 · $date

                $seen
                文章、聊天、输入和字幕，要打开「无障碍」才会出现。歌名和视频名还要允许读取通知。听得见但屏幕上没有字的声音，记不下来。

                —— 只保存在这台手机上
            """.trimIndent()
            return Composed(st.screenMin, "今天还没有可写的内容", body)
        }

        val grouped = linkedMapOf<Int, MutableList<Session>>()
        for (s in picked) grouped.getOrPut(periodKey(s.start)) { mutableListOf() }.add(s)
        val diary = buildString {
            for ((key, list) in grouped.toSortedMap()) {
                val lines = list.mapNotNull { scene(it) }
                if (lines.isEmpty()) continue
                if (isNotEmpty()) append("\n\n")
                append(periodName(key))
                append("\n")
                append(lines.joinToString(""))
            }
        }
        val closer = spine(picked)
        val body = buildString {
            append("日笺 · $date\n\n")
            append(diary)
            if (closer.isNotBlank()) append("\n\n$closer")
            append("\n\n—— 只保存在这台手机上")
        }
        val headline = closer.ifBlank { diary.lineSequence().firstOrNull { it.length in 2..24 }.orEmpty() }.take(28).ifBlank { "今天的日笺" }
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
                "read" -> if (e.detail.length >= 2) ensure(e).reads.add(e.detail.take(4000))
                "media" -> if (e.detail.length >= 2) ensure(e).playing.add(clipQuote(e.detail))
                "type" -> {
                    val d = e.detail.trim()
                    val n = d.toIntOrNull()
                    if (n != null) cur?.let { it.typed += n.coerceIn(1, 400) }
                    else if (d.length >= 2) ensure(e).written.add(if (d.length <= 500) d else d.take(500) + "…")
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

    private val noise = Regex("点赞|评论|转发|分享|广告|跳过|开通会员|立即下载|关注|推荐|直播|商城|首页|精选|私信|粉丝|获赞|播放量|全屏|暂停|下一首|上一首|正在播放|来自专辑|每日推荐")

    private fun substance(raw: String): Int {
        val s = raw.trim()
        if (s.length !in 4..160) return 0
        if (s in boringTitle || s in boringClick) return 0
        val han = s.count { it.code in 0x4E00..0x9FFF }
        if (han < 2) return 0
        var n = han.coerceAtMost(22)
        if (s.any { it in "，。？！；" }) n += 8
        if (s.length in 12..46) n += 5
        if (s.length > 64) n -= 4
        if (Regex("今天|明天|今晚|周末|回家|吃饭|记得|想|可以|不要|已经|回来|出发|开会|孩子|爸|妈|下班").containsMatchIn(s)) n += 8
        if (s.count { it.isDigit() } > s.length / 2) n -= 8
        if (noise.containsMatchIn(s)) n -= 7
        return n
    }

    private fun fragments(raw: String): List<String> {
        return raw.split('。', '！', '？', '\n', '；')
            .map { it.trim().trim('「', '」', ' ', '，') }
            .filter { it.length in 4..160 }
    }

    private fun bestOf(texts: Collection<String>): String? {
        return texts.flatMap { fragments(it) }
            .map { it to substance(it) }
            .filter { it.second >= 8 }
            .maxByOrNull { it.second }
            ?.first
    }

    private fun anchor(s: Session): String {
        return bestOf(s.written)
            ?: bestOf(s.reads)
            ?: s.playing.firstOrNull { substance(it) >= 4 || (it.length >= 2 && !noise.containsMatchIn(it)) }.orEmpty()
                .ifBlank { s.searches.firstOrNull { substance(it) >= 6 }.orEmpty() }
    }

    private fun worth(s: Session): Int {
        val wrote = bestOf(s.written)?.let { substance(it) + 8 } ?: 0
        val read = bestOf(s.reads)?.let { substance(it) } ?: 0
        val search = s.searches.maxOfOrNull { substance(it) + 2 } ?: 0
        val play = s.playing.firstOrNull()?.let { p ->
            if (p.length < 2 || noise.containsMatchIn(p)) 0 else 8
        } ?: 0
        return maxOf(wrote, read, search, play)
    }

    private fun similar(a: String, b: String): Boolean {
        if (a.isBlank() || b.isBlank()) return false
        if (a == b || a.contains(b) || b.contains(a)) return true
        val x = a.take(8)
        val y = b.take(8)
        return x.length >= 6 && (b.contains(x) || a.contains(y))
    }

    private fun choose(sessions: List<Session>): List<Session> {
        val ranked = sessions.map { it to worth(it) }.filter { it.second >= 10 }.sortedByDescending { it.second }
        val picked = mutableListOf<Session>()
        val apps = HashMap<String, Int>()
        for ((s, w) in ranked) {
            if (picked.size >= 4) break
            if (scene(s) == null) continue
            val quote = anchor(s)
            if (quote.isNotBlank() && picked.any { similar(anchor(it), quote) }) continue
            val n = apps[s.label] ?: 0
            if (n >= 2 && w < 24) continue
            picked += s
            apps[s.label] = n + 1
        }
        return picked.sortedBy { it.start }
    }

    private fun scene(s: Session): String? {
        val read = bestOf(s.reads)
        val wrote = bestOf(s.written)
        val play = s.playing.firstOrNull { it.length >= 2 && !noise.containsMatchIn(it) }
        val query = s.searches.firstOrNull { substance(it) >= 6 }
        val wroteInRead = wrote != null && read != null && (read.contains(wrote) || wrote.contains(read))
        return when (s.cat) {
            "chat" -> when {
                wrote != null && read != null && !wroteInRead -> "在${s.label}里看到「$read」。回了一句「$wrote」。"
                wrote != null -> "在${s.label}里写下「$wrote」。"
                read != null -> "在${s.label}里留着一句：「$read」。"
                else -> null
            }
            "video" -> when {
                play != null && read != null && !similar(play, read) -> "看「$play」，画面里写着「$read」。"
                play != null -> "看了「$play」。"
                read != null -> "画面上留着一句：「$read」。"
                else -> null
            }
            "music" -> play?.let { "听着「$it」。" }
            "browser" -> read?.let { "读到一句：「$it」。" }
            "map" -> read?.let { "路上记着：「$it」。" }
            "shop" -> when {
                query != null && read != null -> "在找「$query」，页面上是「$read」。"
                query != null -> "在找「$query」。"
                read != null -> "${s.label}上写着「$read」。"
                else -> null
            }
            else -> when {
                wrote != null -> "写下：「$wrote」。"
                query != null && read != null -> "搜「$query」的时候，看到「$read」。"
                query != null -> "在找「$query」。"
                play != null && read != null && !similar(play, read) -> "听着「$play」，旁边写着「$read」。"
                play != null -> "在听「$play」。"
                read != null -> "留着一句：「$read」。"
                else -> null
            }
        }
    }

    private fun spine(sessions: List<Session>): String {
        val wrote = sessions.mapNotNull { bestOf(it.written) }.maxByOrNull { substance(it) }
        val other = sessions.mapNotNull { s ->
            (bestOf(s.reads) ?: s.playing.firstOrNull { !noise.containsMatchIn(it) })
                ?.takeIf { substance(it) >= 8 && it != wrote && (wrote == null || !similar(it, wrote)) }
        }.maxByOrNull { substance(it) }
        return when {
            wrote != null && other != null -> "如果只留一句，会是「$wrote」。旁边还晃着「$other」。"
            wrote != null -> "如果只留一句，会是「$wrote」。"
            other != null -> "这一天最清楚的，是「$other」。"
            else -> ""
        }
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
