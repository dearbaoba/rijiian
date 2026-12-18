package com.rijiian.daybrief

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class SwipeToggle : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        DayAccessibilityService.active?.toggleSwipe()
    }

    companion object {
        const val ACTION = "com.rijiian.daybrief.SWIPE_TOGGLE"
    }
}
