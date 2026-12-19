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
    const val ACTION_STOP_SWIPE = "com.rijiian.daybrief.STOP_SWIPE"
    @Volatile var swipeRunning = false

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
        val note = NotificationCompat.Builder(ctx, CHANNEL_MONITOR)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("日笺正在记录")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (swipeRunning) {
            val stop = PendingIntent.getBroadcast(
                ctx,
                8,
                Intent(ctx, SwipeStopReceiver::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            note.addAction(0, "停止上滑", stop)
        }
        return note.build()
    }
}
