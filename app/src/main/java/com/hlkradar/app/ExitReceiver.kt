package com.hlkradar.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** "Stop" button on the background notification: closes the app completely. */
class ExitReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        RadarEngine.get(context).exit(null)
    }
}
