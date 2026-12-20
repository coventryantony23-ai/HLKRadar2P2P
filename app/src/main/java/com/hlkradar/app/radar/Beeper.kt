package com.hlkradar.app.radar

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/**
 * Makes the alert tones itself (AudioTrack) so each beep can be sent to a chosen
 * output: the phone speaker or headphones (wired, USB or Bluetooth).
 */
@Suppress("DEPRECATION")
class Beeper(context: Context) {

    enum class Tone { BEEP, BEEP2, CHIME, CONTINUOUS, SIREN_HIGH, SIREN_LOW }

    companion object {
        const val OUTPUT_AUTO = 0
        const val OUTPUT_SPEAKER = 1
        const val OUTPUT_HEADPHONES = 2
        private const val RATE = 44_100

        fun isHeadphone(type: Int): Boolean =
            type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                (Build.VERSION.SDK_INT >= 31 && type == AudioDeviceInfo.TYPE_BLE_HEADSET)

        fun isBluetooth(type: Int): Boolean =
            type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                (Build.VERSION.SDK_INT >= 31 && type == AudioDeviceInfo.TYPE_BLE_HEADSET)

        fun typeLabel(type: Int): String = when {
            isBluetooth(type) -> "Bluetooth"
            type == AudioDeviceInfo.TYPE_USB_HEADSET -> "USB"
            else -> "wired"
        }
    }

    private val audio: AudioManager = context.getSystemService(AudioManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val cache = HashMap<String, ShortArray>()

    private val vibrator: Vibrator? =
        if (Build.VERSION.SDK_INT >= 31) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }

    fun headphones(): AudioDeviceInfo? =
        audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { isHeadphone(it.type) }

    private fun speaker(): AudioDeviceInfo? =
        audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }

    /** Plays one tone. Returns false when nothing could be played (headphones chosen but none connected). */
    fun play(tone: Tone, durationMs: Int, s: AlertSettings): Boolean {
        val target: AudioDeviceInfo? = when (s.output) {
            OUTPUT_SPEAKER -> speaker()
            OUTPUT_HEADPHONES -> headphones() ?: if (s.fallbackToSpeaker) speaker() else null
            else -> null
        }
        if (s.output == OUTPUT_HEADPHONES && target == null) {
            vibrate(durationMs, s)
            return false
        }
        // Bluetooth headphones wake up slowly and cut off the start of short sounds.
        val btRoute = target?.let { isBluetooth(it.type) } ?: (headphones()?.let { isBluetooth(it.type) } == true)
        val pcm = samples(tone, durationMs, if (btRoute) 120 else 0)

        try {
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(pcm.size * 2)
                .build()
            track.write(pcm, 0, pcm.size)
            if (target != null) track.setPreferredDevice(target)
            track.setVolume(s.volume.coerceIn(0, 100) / 100f)
            track.play()
            val lengthMs = pcm.size * 1000L / RATE
            main.postDelayed({
                try {
                    track.stop()
                } catch (_: Exception) {
                }
                track.release()
            }, lengthMs + 150)
        } catch (e: Exception) {
            return false
        }
        vibrate(durationMs, s)
        return true
    }

    private fun vibrate(durationMs: Int, s: AlertSettings) {
        if (!s.vibrate) return
        try {
            vibrator?.vibrate(VibrationEffect.createOneShot(durationMs.toLong(), VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (_: Exception) {
        }
    }

    private fun samples(tone: Tone, durationMs: Int, leadMs: Int): ShortArray =
        cache.getOrPut("$tone/$durationMs/$leadMs") {
            val lead = RATE * leadMs / 1000
            val n = RATE * durationMs / 1000
            val fade = min(RATE * 5 / 1000, n / 2)
            val out = ShortArray(lead + n)
            var phase = 0.0
            for (i in 0 until n) {
                val t = i.toDouble() / n
                val freq = when (tone) {
                    Tone.BEEP -> 1000.0
                    Tone.BEEP2 -> 1500.0
                    Tone.CHIME -> if (t < 0.5) 880.0 else 1320.0
                    Tone.CONTINUOUS -> 1200.0
                    Tone.SIREN_HIGH -> 900.0 + 700.0 * t
                    Tone.SIREN_LOW -> 1600.0 - 700.0 * t
                }
                phase += 2 * PI * freq / RATE
                val env = when {
                    i < fade -> i.toDouble() / fade
                    i > n - fade -> (n - i).toDouble() / fade
                    else -> 1.0
                }
                out[lead + i] = (sin(phase) * env * 0.8 * Short.MAX_VALUE).toInt().toShort()
            }
            out
        }

    fun release() {
        cache.clear()
    }
}
