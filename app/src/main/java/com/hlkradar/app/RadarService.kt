package com.hlkradar.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Keeps the app running in the background: sensors, beeps, the 24-hour log,
 * and the remote link (Phone A answers, Phone B gets alerts).
 */
class RadarService : Service() {

    companion object {
        private const val CHANNEL_ID = "radar_status"
        private const val NOTIFICATION_ID = 1
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var collecting = false
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val engine = RadarEngine.get(this)
        createChannel()
        val notification = build(engine.statusLine.value)
        var started = false
        // try with everything this phone needs, then fall back to less
        val types = engine.foregroundTypes()
        for (t in listOf(types, types and (android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or
            android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE).inv(), 0)) {
            try {
                ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, t)
                started = true
                break
            } catch (_: Exception) {
            }
        }
        if (!started) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "hlkradar:service")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }
        if (!collecting) {
            collecting = true
            scope.launch {
                engine.statusLine.collect { text ->
                    try {
                        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, build(text))
                    } catch (_: Exception) {
                    }
                }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        super.onDestroy()
    }

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val ch = NotificationChannel(CHANNEL_ID, "Radar status", NotificationManager.IMPORTANCE_LOW)
            ch.description = "Shows that HLK Radar is running"
            ch.setShowBadge(false)
            nm.createNotificationChannel(ch)
        }
    }

    private fun build(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_radar)
            .setContentTitle("HLK Radar P2P")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(
                0, "Stop",
                PendingIntent.getBroadcast(this, 1, Intent(this, ExitReceiver::class.java), PendingIntent.FLAG_IMMUTABLE),
            )
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .apply { if (Build.VERSION.SDK_INT >= 31) setCategory(NotificationCompat.CATEGORY_SERVICE) }
            .build()
    }
}
