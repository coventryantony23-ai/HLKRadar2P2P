package com.hlkradar.app.remote

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoSource
import org.webrtc.VideoTrack

/**
 * The single camera pipeline of the phone. Live view, recordings, photos and
 * camera-motion detection all share it; it runs while anyone is using it.
 */
class CameraHub(private val context: Context) {
    private var capturer: CameraVideoCapturer? = null
    private var helper: SurfaceTextureHelper? = null
    private var source: VideoSource? = null
    private val users = HashSet<String>()

    var track: VideoTrack? = null
        private set
    val running = MutableStateFlow(false)
    var front = false
        private set

    fun hasPermission() =
        ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    /** Starts the camera if needed and returns its video track (null if the camera can't be used). */
    @Synchronized
    fun acquire(user: String, preferFront: Boolean? = null): VideoTrack? {
        if (!hasPermission()) return null
        WebRtcEnv.init(context)
        if (preferFront != null && track == null) front = preferFront
        users.add(user)
        if (track == null) {
            try {
                start()
            } catch (e: Exception) {
                stop()
                users.remove(user)
                return null
            }
        }
        return track
    }

    @Synchronized
    fun release(user: String) {
        users.remove(user)
        if (users.isEmpty()) stop()
    }

    @Synchronized
    fun isUsedBy(user: String) = users.contains(user)

    private fun start() {
        val en = Camera2Enumerator(context)
        val names = en.deviceNames
        val name = names.firstOrNull { if (front) en.isFrontFacing(it) else en.isBackFacing(it) } ?: names.firstOrNull()
            ?: throw IllegalStateException("No camera")
        val cap = en.createCapturer(name, null) ?: throw IllegalStateException("No camera")
        val h = SurfaceTextureHelper.create("camera", WebRtcEnv.egl.eglBaseContext)
        val src = WebRtcEnv.factory.createVideoSource(false)
        cap.initialize(h, context, src.capturerObserver)
        cap.startCapture(1280, 720, 15)
        capturer = cap
        helper = h
        source = src
        track = WebRtcEnv.factory.createVideoTrack("cam" + System.nanoTime(), src)
        running.value = true
    }

    private fun stop() {
        try {
            capturer?.stopCapture()
        } catch (_: Exception) {
        }
        try {
            capturer?.dispose()
            track?.dispose()
            source?.dispose()
            helper?.dispose()
        } catch (_: Exception) {
        }
        capturer = null
        track = null
        source = null
        helper = null
        running.value = false
    }

    fun switchCamera() {
        capturer?.switchCamera(object : CameraVideoCapturer.CameraSwitchHandler {
            override fun onCameraSwitchDone(isFrontCamera: Boolean) {
                front = isFrontCamera
            }

            override fun onCameraSwitchError(errorDescription: String?) {}
        })
    }
}
