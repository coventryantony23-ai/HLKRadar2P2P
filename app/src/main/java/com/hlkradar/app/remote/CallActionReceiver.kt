package com.hlkradar.app.remote

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.hlkradar.app.RadarEngine

/** Accept / Decline buttons on the "wants to look" notification (Phone A). */
class CallActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val remote = RadarEngine.get(context).remote
        when (intent.action) {
            ACCEPT -> remote.acceptIncoming()
            DECLINE -> remote.declineIncoming()
        }
    }

    companion object {
        const val ACCEPT = "com.hlkradar.p2p.ACCEPT"
        const val DECLINE = "com.hlkradar.p2p.DECLINE"
    }
}
