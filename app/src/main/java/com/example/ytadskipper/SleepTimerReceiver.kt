package com.example.ytadskipper

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class SleepTimerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        YouTubeAdSkipperService.triggerSleepNow(context)
    }
}
