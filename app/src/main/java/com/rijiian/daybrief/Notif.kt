package com.rijiian.daybrief

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat

object Notif {
    const val CHANNEL_MONITOR = "monitor"
    const val CHANNEL_BRIEF = "brief"
    const val MONITOR_ID = 7
    const val BRIEF_ID = 8

    fun ensure(ctx: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        val monitor = NotificationChannel(CHANNEL_MONITOR, "记录状态", NotificationManager.IMPORTANCE_LOW).apply {
            description = "记录进行时一直显示，避免被系统杀掉"
            setShowBadge(false)
        }
        val brief = NotificationChannel(CHANNEL_BRIEF, "每晚简报", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "每天到点送来的简报"
        }
        nm.createNotificationChannel(monitor)
        nm.createNotificationChannel(brief)
    }

    fun monitor(ctx: Context, text: String): Notification {
        val open = PendingIntent.getActivity(
            ctx,
            0,
            Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(ctx, CHANNEL_MONITOR)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("日笺正在记录")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    fun showBrief(ctx: Context, headline: String, body: String) {
        ensure(ctx)
        val open = PendingIntent.getActivity(
            ctx,
            1,
            Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(ctx, CHANNEL_BRIEF)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(headline)
            .setContentText("今晚的日笺已经写好")
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        ctx.getSystemService(NotificationManager::class.java)?.notify(BRIEF_ID, n)
    }
}
