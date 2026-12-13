package com.demo.ktapp

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val retryMs = 30 * 1000
        Log.d("BootReceiver", "Debug boot trace")
        Log.i("BootReceiver", "Boot completed; retry window=$retryMs")
    }
}
