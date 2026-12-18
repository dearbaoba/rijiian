package com.rijiian.daybrief

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Scheduler.cancel(context)
        if (!Prefs(context).monitoring) return
        MonitorService.start(context)
    }
}

/** 旧版本用这个接收器做每晚提醒。保留类名，只为取消已经设好的闹钟。 */
class BriefingReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Scheduler.cancel(context)
    }
}
