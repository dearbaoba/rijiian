package com.rijiian.daybrief

import android.content.Context

object Briefings {
    fun generate(ctx: Context, now: Long = System.currentTimeMillis()): Composed {
        val from = Times.startOfDay(now)
        val events = Store.events(from, now + 1)
        val composed = BriefingEngine.compose(events, now)
        Store.saveBrief(Times.dayKey(now), now, composed.screenMin, composed.body)
        return composed
    }
}
