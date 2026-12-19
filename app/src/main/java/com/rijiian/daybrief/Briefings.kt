package com.rijiian.daybrief

import android.content.Context

data class Made(val composed: Composed, val note: String?)

object Briefings {
    fun generate(ctx: Context, day: String = Times.dayKey(), step: (String) -> Unit = {}): Made {
        val start = Times.startOfDayKey(day)
        val next = Times.startOfDayKey(Times.nextDay(day))
        val now = System.currentTimeMillis()
        val anchor = if (day == Times.dayKey(now)) now else (next - 1).coerceAtLeast(start)
        step("第 1 步 · 读取记录\n正在打开 ${Times.prettyDay(day)} 的本地记录。")
        val events = Store.events(start, anchor + 1)
        step("第 1 步 · 读取记录\n读到 ${events.size} 条。")
        val local = BriefingEngine.compose(events, anchor)
        val key = Prefs(ctx).grokKey.trim()
        RunLog.line("生成 ${day} 记录 ${events.size} 条 网络 ${RunLog.network(ctx)}")
        if (key.isEmpty()) {
            step("没有 API 密钥，不往外提交。下面是手机本地写成的结果。\n\n${local.body}")
            Store.saveBrief(day, now, local.screenMin, local.body)
            return Made(local, null)
        }
        return try {
            val template = Prefs(ctx).grokPrompt.ifBlank { GrokBrief.defaultPrompt }
            val text = GrokBrief.write(key, events, anchor, step, template)
            val headline = text.lineSequence().map { it.trim() }
                .firstOrNull { it.length in 4..28 && !it.startsWith("日笺") && !it.startsWith("——") && !it.startsWith("第 ") }
                ?: "今天的日笺"
            val composed = Composed(local.screenMin, headline.take(28), text)
            Store.saveBrief(day, now, composed.screenMin, composed.body)
            Made(composed, null)
        } catch (e: Exception) {
            val why = e.message ?: "Grok 没有写成"
            RunLog.line("生成中断 ${RunLog.chain(e)}")
            step("没有写成\n$why\n已改用手机本地的简报。\n\n${local.body}")
            Store.saveBrief(day, now, local.screenMin, local.body)
            Made(local, "$why。已改用手机本地的简报。")
        }
    }
}
