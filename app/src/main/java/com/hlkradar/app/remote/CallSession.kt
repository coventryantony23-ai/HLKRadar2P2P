package com.hlkradar.app.remote

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import org.webrtc.AudioTrack
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.VideoTrack
import java.io.File
import java.nio.ByteBuffer

/**
 * One direct phone-to-phone connection (WebRTC): picture, sound and a data channel
 * for commands and files. ICE candidates are gathered before the offer/answer is
 * sent, so each side sends just one message through the relay.
 */
class CallSession(
    context: Context,
    private val iceServers: List<PeerConnection.IceServer>,
    private val listener: Listener,
) {
    interface Listener {
        fun onLocalDescription(sdp: SessionDescription)
        fun onConnected() {}
        fun onDataOpen() {}
        fun onClosed(reason: String) {}
        fun onRemoteVideo(track: VideoTrack) {}
        fun onText(o: JSONObject) {}
        fun onFileStart(o: JSONObject) {}
        fun onFileChunk(bytes: ByteArray) {}
        fun onFileEnd(o: JSONObject) {}
    }

    private val main = Handler(Looper.getMainLooper())
    private var pc: PeerConnection? = null
    private var dc: DataChannel? = null
    private var audioSource: org.webrtc.AudioSource? = null
    private var mic: AudioTrack? = null
    private var sent = false
    @Volatile
    var closed = false
        private set

    init {
        WebRtcEnv.init(context)
    }

    private fun sdp(onCreate: (SessionDescription) -> Unit = {}, onSet: () -> Unit = {}) = object : SdpObserver {
        override fun onCreateSuccess(s: SessionDescription?) {
            if (s != null) main.post { onCreate(s) }
        }

        override fun onSetSuccess() {
            main.post { onSet() }
        }

        override fun onCreateFailure(e: String?) {
            main.post { close("Setup failed: $e") }
        }

        override fun onSetFailure(e: String?) {
            main.post { close("Setup failed: $e") }
        }
    }

    private val observer = object : PeerConnection.Observer {
        override fun onSignalingChange(state: PeerConnection.SignalingState?) {}
        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
            main.post {
                when (state) {
                    PeerConnection.IceConnectionState.CONNECTED, PeerConnection.IceConnectionState.COMPLETED -> listener.onConnected()
                    PeerConnection.IceConnectionState.FAILED -> close("Could not connect directly. Add a TURN server in settings.")
                    PeerConnection.IceConnectionState.DISCONNECTED -> main.postDelayed({
                        if (pc?.iceConnectionState() == PeerConnection.IceConnectionState.DISCONNECTED) close("Connection lost")
                    }, 6_000)
                    else -> {}
                }
            }
        }

        override fun onIceConnectionReceivingChange(receiving: Boolean) {}
        override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {
            if (state == PeerConnection.IceGatheringState.COMPLETE) main.post { sendLocal() }
        }

        override fun onIceCandidate(candidate: IceCandidate?) {}
        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
        override fun onAddStream(stream: MediaStream?) {}
        override fun onRemoveStream(stream: MediaStream?) {}
        override fun onDataChannel(channel: DataChannel?) {
            if (channel != null) main.post { attach(channel) }
        }

        override fun onRenegotiationNeeded() {}
        override fun onTrack(transceiver: RtpTransceiver?) {
            val t = transceiver?.receiver?.track()
            if (t is VideoTrack) main.post { listener.onRemoteVideo(t) }
        }
    }

    private fun newPc(): PeerConnection? {
        val cfg = PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_ONCE
        }
        val p = WebRtcEnv.factory.createPeerConnection(cfg, observer)
        pc = p
        return p
    }

    private fun addMic(p: PeerConnection, enabled: Boolean) {
        val src = WebRtcEnv.factory.createAudioSource(MediaConstraints())
        val t = WebRtcEnv.factory.createAudioTrack("mic" + System.nanoTime(), src)
        t.setEnabled(enabled)
        audioSource = src
        mic = t
        p.addTrack(t, listOf("s"))
    }

    /** Phone B: asks for picture/sound (or only data) from Phone A. */
    fun createOffer(wantVideo: Boolean, wantAudio: Boolean) {
        val p = newPc() ?: return close("WebRTC not available")
        if (wantAudio) addMic(p, enabled = false)
        if (wantVideo) {
            p.addTransceiver(MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO, RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.RECV_ONLY))
        }
        attach(p.createDataChannel("ctl", DataChannel.Init().apply { ordered = true }))
        p.createOffer(sdp(onCreate = { s -> p.setLocalDescription(sdp(onSet = { waitForGathering() }), s) }), MediaConstraints())
    }

    /** Phone A: answers with its camera and microphone (if allowed). */
    fun answer(offer: String, video: VideoTrack?, withMic: Boolean) {
        val p = newPc() ?: return close("WebRTC not available")
        p.setRemoteDescription(sdp(onSet = {
            if (video != null) p.addTrack(video, listOf("s"))
            if (withMic) addMic(p, enabled = true)
            p.createAnswer(sdp(onCreate = { s -> p.setLocalDescription(sdp(onSet = { waitForGathering() }), s) }), MediaConstraints())
        }), SessionDescription(SessionDescription.Type.OFFER, offer))
    }

    fun setRemoteAnswer(answer: String) {
        pc?.setRemoteDescription(sdp(), SessionDescription(SessionDescription.Type.ANSWER, answer))
    }

    private fun waitForGathering() {
        if (pc?.iceGatheringState() == PeerConnection.IceGatheringState.COMPLETE) sendLocal()
        else main.postDelayed({ sendLocal() }, 5_000) // send what we have after 5 s
    }

    private fun sendLocal() {
        if (sent || closed) return
        val d = pc?.localDescription ?: return
        sent = true
        listener.onLocalDescription(d)
    }

    fun setMicEnabled(on: Boolean) {
        mic?.setEnabled(on)
    }

    private fun attach(d: DataChannel) {
        dc = d
        d.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previousAmount: Long) {}
            override fun onStateChange() {
                val st = d.state()
                main.post {
                    if (st == DataChannel.State.OPEN) listener.onDataOpen()
                    if (st == DataChannel.State.CLOSED && !closed) close("Ended")
                }
            }

            override fun onMessage(buffer: DataChannel.Buffer) {
                val bytes = ByteArray(buffer.data.remaining())
                buffer.data.get(bytes)
                if (buffer.binary) {
                    main.post { listener.onFileChunk(bytes) }
                } else {
                    val o = runCatching { JSONObject(String(bytes)) }.getOrNull() ?: return
                    main.post {
                        when (o.optString("t")) {
                            "file" -> listener.onFileStart(o)
                            "file_end" -> listener.onFileEnd(o)
                            else -> listener.onText(o)
                        }
                    }
                }
            }
        })
    }

    fun sendText(o: JSONObject): Boolean {
        val d = dc ?: return false
        if (d.state() != DataChannel.State.OPEN) return false
        return d.send(DataChannel.Buffer(ByteBuffer.wrap(o.toString().toByteArray()), false))
    }

    /** Sends a file over the data channel (in the background). */
    fun sendFile(file: File, header: JSONObject, onDone: () -> Unit = {}) {
        Thread {
            try {
                val d = dc ?: return@Thread
                if (!sendText(header.put("t", "file").put("name", file.name).put("size", file.length()))) return@Thread
                file.inputStream().use { input ->
                    val buf = ByteArray(16 * 1024)
                    while (!closed) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        while (!closed && d.bufferedAmount() > 1_000_000L) Thread.sleep(20)
                        d.send(DataChannel.Buffer(ByteBuffer.wrap(buf.copyOf(n)), true))
                    }
                }
                sendText(JSONObject().put("t", "file_end").put("name", file.name))
            } catch (_: Exception) {
            } finally {
                main.post(onDone)
            }
        }.start()
    }

    fun close(reason: String = "Ended") {
        if (closed) return
        closed = true
        try {
            dc?.unregisterObserver()
            dc?.close()
            pc?.close()
            pc?.dispose()
        } catch (_: Exception) {
        }
        try {
            mic?.dispose()
            audioSource?.dispose()
        } catch (_: Exception) {
        }
        dc = null
        pc = null
        mic = null
        audioSource = null
        listener.onClosed(reason)
    }
}
