package com.rijiian.daybrief

import android.content.Context

data class Made(val composed: Composed, val note: String?)

object Briefings {
    fun generate(ctx: Context, day: String = Times.dayKey()): Made {
        val start = Times.startOfDayKey(day)
        val next = Times.startOfDayKey(Times.nextDay(day))
        val now = System.currentTimeMillis()
        val anchor = if (day == Times.dayKey(now)) now else (next - 1).coerceAtLeast(start)
        val events = Store.events(start, anchor + 1)
        val local = BriefingEngine.compose(events, anchor)
        val key = Prefs(ctx).grokKey.trim()
        if (key.isEmpty()) {
            Store.saveBrief(day, now, local.screenMin, local.body)
            return Made(local, null)
        }
        return try {
            val text = GrokBrief.write(key, events, anchor)
            val headline = text.lineSequence().map { it.trim() }
                .firstOrNull { it.length in 4..28 && !it.startsWith("日笺") && !it.startsWith("——") }
                ?: "今天的日笺"
            val composed = Composed(local.screenMin, headline.take(28), text)
            Store.saveBrief(day, now, composed.screenMin, composed.body)
            Made(composed, null)
        } catch (e: Exception) {
            Store.saveBrief(day, now, local.screenMin, local.body)
            Made(local, (e.message ?: "Grok 没有写成") + "。已改用手机本地的简报。")
        }
    }
}
