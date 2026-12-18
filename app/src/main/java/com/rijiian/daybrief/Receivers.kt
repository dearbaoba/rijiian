package com.rijiian.daybrief

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val prefs = Prefs(context)
        if (!prefs.monitoring) return
        MonitorService.start(context)
        Scheduler.schedule(context)
    }
}

class BriefingReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!Prefs(context).monitoring) {
            Scheduler.cancel(context)
            return
        }
        val pending = goAsync()
        Thread {
            val pm = context.getSystemService(PowerManager::class.java)
            val lock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "rijiian:brief")
            lock?.acquire(20_000L)
            try {
                val composed = Briefings.generate(context)
                Notif.showBrief(context, composed.headline, composed.body)
            } catch (_: Exception) {
            } finally {
                try {
                    Scheduler.schedule(context)
                } catch (_: Exception) {
                }
                if (lock?.isHeld == true) lock.release()
                pending.finish()
            }
        }.start()
    }
}
