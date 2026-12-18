package com.rijiian.daybrief

import android.app.Application

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Store.init(this)
        Notif.ensure(this)
        if (Prefs(this).monitoring) {
            MonitorService.start(this)
            Scheduler.schedule(this)
        }
    }
}
