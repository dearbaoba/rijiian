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
import android.os.PowerManager
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class MonitorService : Service() {
    private val poller = Executors.newSingleThreadScheduledExecutor()
    private val briefs = Executors.newSingleThreadExecutor()
    private var registered = false
    private var stopAfterBrief = false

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
        startAsForeground(if (BriefJob.running) "正在写简报，可以离开" else "正在记下屏幕上的内容")
        val action = intent?.action
        if (action == ACTION_GENERATE) {
            val day = intent.getStringExtra(EXTRA_DAY)?.takeIf { it.length == 10 } ?: Times.dayKey()
            startBrief(day)
            return START_REDELIVER_INTENT
        }
        if (action == ACTION_STOP || !Prefs(this).monitoring) {
            if (BriefJob.running) {
                stopAfterBrief = true
                return START_REDELIVER_INTENT
            }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        poller.shutdownNow()
        if (!BriefJob.running) briefs.shutdownNow()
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
            val type = android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            startForeground(Notif.MONITOR_ID, notification, type)
        } else {
            startForeground(Notif.MONITOR_ID, notification)
        }
    }

    private fun startBrief(day: String) {
        if (BriefJob.running) return
        BriefJob.begin(day)
        note("正在写 ${Times.prettyDay(day)}，可以离开")
        briefs.execute {
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            val lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "rijiian:brief")
            lock.setReferenceCounted(false)
            lock.acquire(15 * 60 * 1000L)
            try {
                Briefings.generate(this, day) { block ->
                    BriefJob.push(block)
                    val title = block.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty()
                    if (title.isNotBlank()) note("$title · 切到后台也会继续")
                }
                BriefJob.finish(day)
                note("简报已写好")
            } catch (e: Exception) {
                BriefJob.push("没有完成\n${e.message ?: "后台写简报时中断"}")
                BriefJob.finish(day)
                note("简报没有写完")
            } finally {
                if (lock.isHeld) lock.release()
                if (stopAfterBrief || !Prefs(this).monitoring) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
    }

    private fun note(text: String) {
        try {
            val nm = getSystemService(android.app.NotificationManager::class.java)
            nm?.notify(Notif.MONITOR_ID, Notif.monitor(this, text))
        } catch (_: Exception) {
        }
    }

    private fun safeScan() {
        try {
            if (!Prefs(this).monitoring || BriefJob.running) return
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
        const val ACTION_GENERATE = "com.rijiian.daybrief.GENERATE"
        const val EXTRA_DAY = "day"

        fun start(ctx: Context) {
            try {
                androidx.core.content.ContextCompat.startForegroundService(ctx, Intent(ctx, MonitorService::class.java))
            } catch (_: Exception) {
            }
        }

        fun generate(ctx: Context, day: String) {
            try {
                val intent = Intent(ctx, MonitorService::class.java)
                    .setAction(ACTION_GENERATE)
                    .putExtra(EXTRA_DAY, day)
                androidx.core.content.ContextCompat.startForegroundService(ctx, intent)
            } catch (_: Exception) {
            }
        }

        fun stop(ctx: Context) {
            ctx.startService(Intent(ctx, MonitorService::class.java).setAction(ACTION_STOP))
        }
    }
}

object BriefJob {
    @Volatile var running: Boolean = false
    @Volatile var day: String = ""
    @Volatile var finishedDay: String? = null
    @Volatile var trace: String = ""
    private val listeners = CopyOnWriteArrayList<(String) -> Unit>()

    fun begin(day: String) {
        this.day = day
        finishedDay = null
        trace = "第 1 步 · 开始\n准备生成 ${Times.prettyDay(day)}。切到后台也会继续。"
        running = true
        emit()
    }

    fun push(block: String) {
        trace = if (trace.isBlank()) block else "$trace\n\n$block"
        emit()
    }

    fun finish(day: String) {
        finishedDay = day
        running = false
        emit()
    }

    fun listen(listener: (String) -> Unit) {
        listeners.add(listener)
        if (trace.isNotBlank()) listener(trace)
    }

    fun unlisten(listener: (String) -> Unit) {
        listeners.remove(listener)
    }

    private fun emit() {
        val snap = trace
        for (listener in listeners) {
            try {
                listener(snap)
            } catch (_: Exception) {
            }
        }
    }
}
