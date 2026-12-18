package com.rijiian.daybrief

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent

object Scheduler {
    private fun pi(ctx: Context): PendingIntent {
        val intent = Intent(ctx, BriefingReceiver::class.java)
        return PendingIntent.getBroadcast(
            ctx,
            42,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    fun cancel(ctx: Context) {
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        am.cancel(pi(ctx))
    }
}
