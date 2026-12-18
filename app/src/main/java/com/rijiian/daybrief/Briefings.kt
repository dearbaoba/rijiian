package com.rijiian.daybrief

import android.content.Context

object Briefings {
    fun generate(ctx: Context, day: String = Times.dayKey()): Composed {
        val start = Times.startOfDayKey(day)
        val next = Times.startOfDayKey(Times.nextDay(day))
        val now = System.currentTimeMillis()
        val anchor = if (day == Times.dayKey(now)) now else (next - 1).coerceAtLeast(start)
        val events = Store.events(start, anchor + 1)
        val composed = BriefingEngine.compose(events, anchor)
        Store.saveBrief(day, now, composed.screenMin, composed.body)
        return composed
    }
}
