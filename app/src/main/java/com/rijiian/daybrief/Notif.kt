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
    const val MONITOR_ID = 7

    fun ensure(ctx: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        val monitor = NotificationChannel(CHANNEL_MONITOR, "记录状态", NotificationManager.IMPORTANCE_LOW).apply {
            description = "记录进行时一直显示，避免被系统杀掉"
            setShowBadge(false)
        }
        nm.createNotificationChannel(monitor)
    }

    fun monitor(ctx: Context, text: String): Notification {
        val open = PendingIntent.getActivity(
            ctx,
            0,
            Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val toggle = PendingIntent.getBroadcast(
            ctx,
            2,
            Intent(ctx, SwipeToggle::class.java).setAction(SwipeToggle.ACTION),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val action = if (AutoSwipe.running) "停止上滑" else "开始上滑"
        return NotificationCompat.Builder(ctx, CHANNEL_MONITOR)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("日笺正在记录")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(0, action, toggle)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }
}
