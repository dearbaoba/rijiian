package com.rijiian.daybrief

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class SwipeStopReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        DayAccessibilityService.stopSwipe()
    }
}
