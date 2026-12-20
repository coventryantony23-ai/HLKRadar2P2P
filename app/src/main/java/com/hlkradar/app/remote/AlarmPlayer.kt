package com.hlkradar.app.remote

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.Locale
import kotlin.math.PI
import kotlin.math.sin

/**
 * Loud alarm on this phone: siren, alarm beeps or a spoken message, at full
 * alarm volume, with an optional flashing torch. Started remotely or by rules.
 */
class AlarmPlayer(private val context: Context) {
    data class State(val by: String, val sound: Int, val flash: Boolean, val until: Long)

    val active = MutableStateFlow<State?>(null)

    private val audio = context.getSystemService(AudioManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    @Volatile
    private var running = false
    private var thread: Thread? = null
    private var torchThread: Thread? = null
    private var savedVolume = -1
    private var tts: TextToSpeech? = null

    /** sound: 0 siren, 1 alarm beeps, 2 voice message. durationS 0 = until stopped. */
    fun start(sound: Int, message: String, flash: Boolean, durationS: Int, by: String) {
        stop()
        running = true
        active.value = State(by, sound, flash, if (durationS > 0) System.currentTimeMillis() + durationS * 1000L else 0L)
        try {
            savedVolume = audio.getStreamVolume(AudioManager.STREAM_ALARM)
            audio.setStreamVolume(AudioManager.STREAM_ALARM, audio.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
        } catch (_: Exception) {
        }
        if (sound == 2) speakLoop(message.ifBlank { "Alarm" }) else toneLoop(sound)
        if (flash) torchLoop()
        if (durationS > 0) main.postDelayed({ stop() }, durationS * 1000L)
    }

    fun stop() {
        if (!running && active.value == null) return
        running = false
        main.removeCallbacksAndMessages(null)
        thread?.interrupt()
        thread = null
        torchThread?.interrupt()
        torchThread = null
        tts?.stop()
        try {
            if (savedVolume >= 0) audio.setStreamVolume(AudioManager.STREAM_ALARM, savedVolume, 0)
        } catch (_: Exception) {
        }
        savedVolume = -1
        active.value = null
    }

    private fun toneLoop(sound: Int) {
        thread = Thread {
            val rate = 22_050
            val bufSize = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(4096)
            val track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(bufSize)
                .build()
            try {
                track.play()
                val chunk = ShortArray(rate / 20) // 50 ms
                var phase = 0.0
                var t = 0L
                while (running && !Thread.currentThread().isInterrupted) {
                    for (i in chunk.indices) {
                        val sec = (t++).toDouble() / rate
                        val (freq, on) = if (sound == 0) {
                            val cyc = (sec % 1.2) / 1.2
                            val f = if (cyc < 0.5) 600 + 1600 * cyc else 1400 - 1600 * (cyc - 0.5)
                            f to true
                        } else {
                            1000.0 to ((sec % 0.4) < 0.2)
                        }
                        phase += 2 * PI * freq / rate
                        chunk[i] = if (on) (sin(phase) * 0.9 * Short.MAX_VALUE).toInt().toShort() else 0.toShort()
                    }
                    track.write(chunk, 0, chunk.size)
                }
            } catch (_: Exception) {
            } finally {
                try {
                    track.stop()
                } catch (_: Exception) {
                }
                track.release()
            }
        }.apply { start() }
    }

    private fun speakLoop(message: String) {
        val speak: () -> Unit = {
            val params = Bundle().apply { putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_ALARM) }
            tts?.speak(message, TextToSpeech.QUEUE_FLUSH, params, "alarm")
        }
        fun loop() {
            if (!running) return
            speak()
            main.postDelayed({ loop() }, 5_000)
        }
        if (tts == null) {
            tts = TextToSpeech(context) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    tts?.language = Locale.getDefault()
                    main.post { loop() }
                }
            }
        } else {
            loop()
        }
    }

    private fun torchLoop() {
        val cm = context.getSystemService(CameraManager::class.java) ?: return
        val id = try {
            cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
        } catch (_: Exception) {
            null
        } ?: return
        torchThread = Thread {
            var on = false
            try {
                while (running && !Thread.currentThread().isInterrupted) {
                    on = !on
                    try {
                        cm.setTorchMode(id, on)
                    } catch (_: Exception) {
                        break // camera busy (e.g. live view)
                    }
                    Thread.sleep(300)
                }
            } catch (_: InterruptedException) {
            } finally {
                try {
                    cm.setTorchMode(id, false)
                } catch (_: Exception) {
                }
            }
        }.apply { start() }
    }
}
