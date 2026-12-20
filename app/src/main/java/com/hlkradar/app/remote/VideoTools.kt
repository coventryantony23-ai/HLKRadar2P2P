package com.hlkradar.app.remote

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.YuvImage
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Handler
import android.os.HandlerThread
import com.hlkradar.app.radar.MotionSettings
import com.hlkradar.app.sensors.Zone
import org.webrtc.VideoFrame
import org.webrtc.VideoSink
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

object I420Util {
    /** Converts a frame to a correctly rotated JPEG. */
    fun toJpeg(b: VideoFrame.I420Buffer, rotation: Int, quality: Int = 85): ByteArray {
        val w = b.width
        val h = b.height
        val nv21 = ByteArray(w * h * 3 / 2)
        val y = b.dataY
        val u = b.dataU
        val v = b.dataV
        for (row in 0 until h) {
            val base = row * b.strideY
            for (col in 0 until w) nv21[row * w + col] = y.get(base + col)
        }
        var o = w * h
        for (row in 0 until h / 2) {
            for (col in 0 until w / 2) {
                nv21[o++] = v.get(row * b.strideV + col)
                nv21[o++] = u.get(row * b.strideU + col)
            }
        }
        val out = ByteArrayOutputStream()
        YuvImage(nv21, ImageFormat.NV21, w, h, null).compressToJpeg(Rect(0, 0, w, h), quality, out)
        val jpeg = out.toByteArray()
        if (rotation % 360 == 0) return jpeg
        val bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return jpeg
        val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(rotation.toFloat()) }, true)
        val out2 = ByteArrayOutputStream()
        rotated.compress(Bitmap.CompressFormat.JPEG, quality, out2)
        bmp.recycle()
        rotated.recycle()
        return out2.toByteArray()
    }
}

/** Takes one picture from a video track. */
class PhotoGrabber(private val skipFrames: Int, private val onJpeg: (ByteArray) -> Unit) : VideoSink {
    private val seen = AtomicInteger(0)
    @Volatile
    private var done = false

    override fun onFrame(frame: VideoFrame) {
        if (done || seen.incrementAndGet() <= skipFrames) return
        done = true
        val i420 = frame.buffer.toI420() ?: return
        val jpeg = try {
            I420Util.toJpeg(i420, frame.rotation)
        } finally {
            i420.release()
        }
        onJpeg(jpeg)
    }
}

/**
 * Records a video track to an MP4 file (H.264, video only) using the phone's
 * hardware encoder. Used on Phone B for the received picture and on Phone A
 * for its own camera.
 */
class Mp4Recorder(
    private val file: File,
    private val maxMs: Long = 0L,
    private val onDone: (File, Boolean) -> Unit,
) : VideoSink {
    private val thread = HandlerThread("recorder").apply { start() }
    private val handler = Handler(thread.looper)
    private var codec: MediaCodec? = null
    private var muxer: MediaMuxer? = null
    private var trackIndex = -1
    private var muxing = false
    private var width = 0
    private var height = 0
    private var firstTs = -1L
    private val pending = AtomicInteger(0)
    @Volatile
    private var stopping = false
    private var finished = false

    override fun onFrame(frame: VideoFrame) {
        if (stopping || pending.get() > 2) return
        val buf = frame.buffer.toI420() ?: return
        val ts = frame.timestampNs
        val rot = frame.rotation
        pending.incrementAndGet()
        handler.post {
            try {
                encode(buf, ts, rot)
            } catch (_: Exception) {
            } finally {
                buf.release()
                pending.decrementAndGet()
            }
        }
    }

    private fun setup(w: Int, h: Int, rotation: Int) {
        width = w and 1.inv()
        height = h and 1.inv()
        val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, 2_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, 15)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
        }
        val c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        c.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        c.start()
        codec = c
        muxer = MediaMuxer(file.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4).apply { setOrientationHint(rotation % 360) }
    }

    private fun encode(b: VideoFrame.I420Buffer, ts: Long, rotation: Int) {
        if (stopping) return
        if (codec == null) setup(b.width, b.height, rotation)
        if ((b.width and 1.inv()) != width || (b.height and 1.inv()) != height) return
        val c = codec ?: return
        if (firstTs < 0) firstTs = ts
        val ptsUs = (ts - firstTs) / 1000
        val idx = c.dequeueInputBuffer(10_000)
        if (idx >= 0) {
            val image = c.getInputImage(idx)
            if (image != null) {
                val planes = image.planes
                copyPlane(b.dataY, b.strideY, width, height, planes[0].buffer, planes[0].rowStride, planes[0].pixelStride)
                copyPlane(b.dataU, b.strideU, width / 2, height / 2, planes[1].buffer, planes[1].rowStride, planes[1].pixelStride)
                copyPlane(b.dataV, b.strideV, width / 2, height / 2, planes[2].buffer, planes[2].rowStride, planes[2].pixelStride)
                c.queueInputBuffer(idx, 0, width * height * 3 / 2, ptsUs, 0)
            } else {
                c.queueInputBuffer(idx, 0, 0, ptsUs, 0)
            }
        }
        drain(false)
        if (maxMs > 0 && ptsUs / 1000 >= maxMs) stop()
    }

    private fun copyPlane(src: java.nio.ByteBuffer, srcStride: Int, w: Int, h: Int, dst: java.nio.ByteBuffer, rowStride: Int, pixelStride: Int) {
        for (row in 0 until h) {
            val s = row * srcStride
            val d = row * rowStride
            if (pixelStride == 1) {
                for (col in 0 until w) dst.put(d + col, src.get(s + col))
            } else {
                for (col in 0 until w) dst.put(d + col * pixelStride, src.get(s + col))
            }
        }
    }

    private fun drain(end: Boolean) {
        val c = codec ?: return
        val info = MediaCodec.BufferInfo()
        var idle = 0
        while (true) {
            val out = c.dequeueOutputBuffer(info, if (end) 10_000 else 0)
            when {
                out == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!end || ++idle > 30) return
                }
                out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val m = muxer ?: return
                    trackIndex = m.addTrack(c.outputFormat)
                    m.start()
                    muxing = true
                }
                out >= 0 -> {
                    val data = c.getOutputBuffer(out)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) info.size = 0
                    if (info.size > 0 && muxing && data != null) {
                        data.position(info.offset)
                        data.limit(info.offset + info.size)
                        muxer?.writeSampleData(trackIndex, data, info)
                    }
                    c.releaseOutputBuffer(out, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return
                }
            }
        }
    }

    /** Finishes the file. Safe to call more than once. */
    fun stop() {
        stopping = true
        handler.post {
            if (finished) return@post
            finished = true
            var ok = false
            try {
                val c = codec
                if (c != null) {
                    val idx = c.dequeueInputBuffer(10_000)
                    if (idx >= 0) c.queueInputBuffer(idx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    drain(true)
                    c.stop()
                    c.release()
                }
                if (muxing) {
                    muxer?.stop()
                    ok = true
                }
                muxer?.release()
            } catch (_: Exception) {
            }
            codec = null
            muxer = null
            if (!ok) file.delete()
            onDone(file, ok)
            thread.quitSafely()
        }
    }
}

/**
 * Camera motion sensor: compares small greyscale snapshots of the picture.
 * Movement in the detection area counts as rose, in the red box as red.
 */
class CameraMotion(private val settings: () -> MotionSettings, private val onLevel: (Zone, Float, Float) -> Unit) : VideoSink {
    private val gw = 48
    private val gh = 64
    private var prev: FloatArray? = null
    private var count = 0

    override fun onFrame(frame: VideoFrame) {
        if (++count % 3 != 0) return
        val b = frame.buffer.toI420() ?: return
        try {
            analyse(b, frame.rotation)
        } catch (_: Exception) {
        } finally {
            b.release()
        }
    }

    private fun analyse(b: VideoFrame.I420Buffer, rotation: Int) {
        val s = settings()
        val w = b.width
        val h = b.height
        val y = b.dataY
        val rot = ((rotation % 360) + 360) % 360
        // display grid: gw x gh in portrait-ish orientation (as shown on screen)
        val dispW = if (rot == 90 || rot == 270) gw else gh
        val dispH = if (rot == 90 || rot == 270) gh else gw
        val cur = FloatArray(dispW * dispH)
        for (j in 0 until dispH) {
            val v = (j + 0.5f) / dispH
            for (i in 0 until dispW) {
                val u = (i + 0.5f) / dispW
                val (rx, ry) = when (rot) {
                    90 -> v to (1f - u)
                    180 -> (1f - u) to (1f - v)
                    270 -> (1f - v) to u
                    else -> u to v
                }
                val px = (rx * (w - 1)).toInt().coerceIn(0, w - 1)
                val py = (ry * (h - 1)).toInt().coerceIn(0, h - 1)
                cur[j * dispW + i] = (y.get(py * b.strideY + px).toInt() and 0xFF).toFloat()
            }
        }
        val p = prev
        prev = cur
        if (p == null || p.size != cur.size) return
        val threshold = 8f + (100 - s.sensitivity) * 0.32f
        var areaCells = 0
        var areaMoved = 0
        var redCells = 0
        var redMoved = 0
        for (j in 0 until dispH) {
            val v = (j + 0.5f) / dispH
            for (i in 0 until dispW) {
                val u = (i + 0.5f) / dispW
                val moved = abs(cur[j * dispW + i] - p[j * dispW + i]) > threshold
                if (u in s.areaL..s.areaR && v in s.areaT..s.areaB) {
                    areaCells++
                    if (moved) areaMoved++
                }
                if (u in s.redL..s.redR && v in s.redT..s.redB) {
                    redCells++
                    if (moved) redMoved++
                }
            }
        }
        val minFrac = if (s.ignoreSmall) 0.04f else 0.015f
        val areaFrac = if (areaCells > 0) areaMoved.toFloat() / areaCells else 0f
        val redFrac = if (redCells > 0) redMoved.toFloat() / redCells else 0f
        val zone = when {
            redFrac > minFrac -> Zone.RED
            areaFrac > minFrac -> Zone.ROSE
            else -> Zone.NONE
        }
        onLevel(zone, areaFrac, redFrac)
    }
}
