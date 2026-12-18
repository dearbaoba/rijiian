package com.rijiian.daybrief

import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.IBinder
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class MonitorService : Service() {
    private val poller = Executors.newSingleThreadScheduledExecutor()
    private var registered = false

    private val screenRx = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!Prefs(this@MonitorService).monitoring) return
            val now = System.currentTimeMillis()
            val kind = when (intent.action) {
                Intent.ACTION_SCREEN_ON -> "screen_on"
                Intent.ACTION_SCREEN_OFF -> "screen_off"
                Intent.ACTION_USER_PRESENT -> "unlock"
                else -> return
            }
            Store.insertAsync(Ev(now, kind, "", "", "", ""))
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Notif.ensure(this)
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(screenRx, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(screenRx, filter)
        }
        registered = true
        poller.scheduleWithFixedDelay({ safeScan() }, 4, 180, TimeUnit.SECONDS)
        Store.pruneAsync()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startAsForeground("正在记下屏幕上的内容")
        if (intent?.action == ACTION_STOP || !Prefs(this).monitoring) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        poller.shutdownNow()
        if (registered) {
            try {
                unregisterReceiver(screenRx)
            } catch (_: Exception) {
            }
        }
        super.onDestroy()
    }

    private fun startAsForeground(text: String) {
        val notification = Notif.monitor(this, text)
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(Notif.MONITOR_ID, notification, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(Notif.MONITOR_ID, notification)
        }
    }

    private fun safeScan() {
        try {
            if (!Prefs(this).monitoring) return
            scanUsage()
            PlayWatcher.scan(this)
            val now = System.currentTimeMillis()
            val events = Store.events(Times.startOfDay(now), now + 1)
            val min = BriefingEngine.stats(events, now).screenMin
            val text = "今天已记录 ${Times.durText(min)}"
            val nm = getSystemService(android.app.NotificationManager::class.java)
            nm?.notify(Notif.MONITOR_ID, Notif.monitor(this, text))
        } catch (_: Exception) {
        }
    }

    private fun scanUsage() {
        if (!Perms.hasUsage(this)) return
        val usm = getSystemService(UsageStatsManager::class.java) ?: return
        val now = System.currentTimeMillis()
        val prefs = Prefs(this)
        val from = maxOf(Times.startOfDay(now), prefs.lastUsageScan - 30_000)
        val events = usm.queryEvents(from, now) ?: return
        val ev = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(ev)
            val pkg = ev.packageName ?: ""
            val ts = ev.timeStamp
            val label = if (pkg.isBlank()) "" else Apps.label(this, pkg)
            when (ev.eventType) {
                UsageEvents.Event.MOVE_TO_FOREGROUND ->
                    Store.insertAsync(Ev(ts, "fg", pkg, label, "", ""))
                UsageEvents.Event.MOVE_TO_BACKGROUND, UsageEvents.Event.ACTIVITY_STOPPED ->
                    Store.insertAsync(Ev(ts, "bg", pkg, label, "", ""))
                UsageEvents.Event.SCREEN_INTERACTIVE ->
                    Store.insertAsync(Ev(ts, "screen_on", "", "", "", ""))
                UsageEvents.Event.SCREEN_NON_INTERACTIVE ->
                    Store.insertAsync(Ev(ts, "screen_off", "", "", "", ""))
                UsageEvents.Event.KEYGUARD_HIDDEN ->
                    Store.insertAsync(Ev(ts, "unlock", "", "", "", ""))
            }
        }
        prefs.lastUsageScan = now
    }

    companion object {
        const val ACTION_STOP = "com.rijiian.daybrief.STOP"

        fun start(ctx: Context) {
            try {
                androidx.core.content.ContextCompat.startForegroundService(ctx, Intent(ctx, MonitorService::class.java))
            } catch (_: Exception) {
            }
        }

        fun stop(ctx: Context) {
            ctx.startService(Intent(ctx, MonitorService::class.java).setAction(ACTION_STOP))
        }
    }
}
