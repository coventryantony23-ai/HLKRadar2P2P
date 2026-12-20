package com.hlkradar.app.remote

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.BatteryManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.hlkradar.app.MainActivity
import com.hlkradar.app.R
import com.hlkradar.app.RadarEngine
import com.hlkradar.app.radar.Store
import com.hlkradar.app.rules.RuleEngine
import com.hlkradar.app.sensors.SensorInfo
import com.hlkradar.app.sensors.SensorState
import com.hlkradar.app.sensors.Zone
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import org.webrtc.PeerConnection
import org.webrtc.SessionDescription
import org.webrtc.VideoTrack
import java.io.File
import java.io.FileOutputStream

data class PairRequest(val name: String, val code: String)
data class IncomingCall(val linkId: String, val sid: String, val name: String, val sdp: String, val video: Boolean)
data class AlertEntry(val ts: Long, val title: String, val text: String, val zone: String, val photos: Int)

/** Phone B's view of a live connection to Phone A. */
data class CallUi(
    val sid: String = "",
    val purpose: String = "", // live, photo, list, get, latest
    val state: String = "",
    val active: Boolean = false,
    val video: VideoTrack? = null,
    val recording: Boolean = false,
    val talking: Boolean = false,
    val liveSensors: List<RemoteSensor> = emptyList(),
)

/**
 * Everything between Phone A (station) and Phone B (viewer):
 * pairing, status, alerts, the remote alarm, live calls, photos, videos and files.
 */
class RemoteManager(
    private val context: Context,
    private val engine: RadarEngine,
    private val store: Store,
    private val scope: CoroutineScope,
) {
    val settings = MutableStateFlow(store.loadRemote())
    val links = MutableStateFlow(store.loadLinks())
    val relayConnected = MutableStateFlow(false)

    // station
    val pendingLink = MutableStateFlow<Link?>(null)
    val pairCode = MutableStateFlow<String?>(null)
    val pairExpires = MutableStateFlow(0L)
    val pairRequest = MutableStateFlow<PairRequest?>(null)
    val incomingCall = MutableStateFlow<IncomingCall?>(null)
    val inCallWith = MutableStateFlow<String?>(null)

    // viewer
    val stationStatus = MutableStateFlow(StationStatus())
    val alertLog = MutableStateFlow<List<AlertEntry>>(emptyList())
    val call = MutableStateFlow(CallUi())
    val remoteMedia = MutableStateFlow<List<MediaItem>>(emptyList())
    val transfer = MutableStateFlow<String?>(null)
    private var viewerPairCode: String? = null

    private val deviceId = store.deviceId
    private var relay: Relay? = null
    private val parts = HashMap<String, Array<String?>>()
    private var statusJob: Job? = null
    private var lastStatusSent = 0L
    private var lastZones = ""

    // calls
    private var session: CallSession? = null
    private var sessionLink: Link? = null
    private var stationRecorder: Mp4Recorder? = null
    private var viewerRecorder: Mp4Recorder? = null
    private val getQueue = ArrayDeque<String>()
    private var incomingFile: FileOutputStream? = null
    private var incomingTmp: File? = null
    private var incomingHeader: JSONObject? = null
    private var incomingReceived = 0L
    private var savedAudioMode = AudioManager.MODE_NORMAL
    private var lastAlertTs = 0L

    val isStation get() = settings.value.role == Role.STATION
    val isViewer get() = settings.value.role == Role.VIEWER

    init {
        createChannels()
    }

    // ================================================================ setup

    fun updateSettings(s: RemoteSettings) {
        val relayChanged = s.relay != settings.value.relay || s.ntfyUrl != settings.value.ntfyUrl ||
            s.firebaseUrl != settings.value.firebaseUrl || s.serverUrl != settings.value.serverUrl ||
            s.role != settings.value.role
        settings.value = s
        store.saveRemote(s)
        if (relayChanged) restart()
        engine.ensureService()
    }

    private fun saveLinks(list: List<Link>) {
        links.value = list
        store.saveLinks(list)
    }

    fun restart() {
        relay?.stop()
        relay = null
        relayConnected.value = false
        statusJob?.cancel()
        val s = settings.value
        if (s.role == Role.NONE) return
        val r = when (s.relay) {
            1 -> if (s.firebaseUrl.isNotBlank()) FirebaseRelay(s.firebaseUrl) else null
            2 -> if (s.serverUrl.isNotBlank()) WsRelay(s.serverUrl) else null
            else -> NtfyRelay(s.ntfyUrl)
        }
        if (r == null) {
            engine.toast("Set the relay address in Remote settings")
            return
        }
        r.onMessage = { topic, body -> onRelayMessage(topic, body) }
        relay = r
        r.start(currentTopics())
        scope.launch { r.connected.collect { relayConnected.value = it } }
        statusJob = scope.launch {
            delay(1_500)
            while (true) {
                if (isStation) publishStatus(force = true)
                if (isViewer) links.value.forEach { send(it, JSONObject().put("t", "hello").put("name", s.deviceName)) }
                delay(if (isStation) 20_000 else 60_000)
            }
        }
    }

    private fun currentTopics(): Set<String> {
        val t = HashSet<String>()
        links.value.forEach { t.add(it.topic) }
        pendingLink.value?.let { t.add(it.topic) }
        pairCode.value?.let { t.add(Crypto.pairTopic(it)) }
        viewerPairCode?.let { t.add(Crypto.pairTopic(it)) }
        return t
    }

    private fun refreshTopics() {
        relay?.updateTopics(currentTopics())
    }

    // ================================================================ messaging

    private fun envelope(key: String, plain: String) = JSONObject().put("f", deviceId).put("d", Crypto.encrypt(key, plain)).toString()

    private fun publishRaw(topic: String, key: String, o: JSONObject) {
        val r = relay ?: return
        val enc = Crypto.encrypt(key, o.toString())
        if (enc.length <= 3_200) {
            r.publish(topic, JSONObject().put("f", deviceId).put("d", enc).toString())
            return
        }
        // the free relay takes messages up to 4 KB: split the encrypted text into parts
        val mid = Crypto.randomId(8)
        val chunks = enc.chunked(3_000)
        chunks.forEachIndexed { i, c ->
            r.publish(topic, JSONObject().put("f", deviceId).put("m", mid).put("i", i).put("n", chunks.size).put("d", c).toString())
        }
    }

    private fun send(link: Link, o: JSONObject) = publishRaw(link.topic, link.key, o)

    private fun onRelayMessage(topic: String, body: String) {
        val env = runCatching { JSONObject(body) }.getOrNull() ?: return
        if (env.optString("f") == deviceId) return
        var data = env.optString("d")
        if (env.has("m")) {
            val mid = env.optString("m")
            val n = env.optInt("n", 1).coerceIn(1, 64)
            val i = env.optInt("i", 0)
            val arr = parts.getOrPut(mid) { arrayOfNulls(n) }
            if (i !in arr.indices) return
            arr[i] = data
            if (arr.any { it == null }) return
            parts.remove(mid)
            data = arr.joinToString("")
        }
        if (parts.size > 50) parts.clear()
        val link = links.value.find { it.topic == topic } ?: pendingLink.value?.takeIf { it.topic == topic }
        val key = link?.key ?: pairKeyFor(topic) ?: return
        val plain = Crypto.decrypt(key, data) ?: return
        val o = runCatching { JSONObject(plain) }.getOrNull() ?: return
        if (link == null) {
            onPairMessage(topic, o)
            return
        }
        if (isStation) onStationMessage(link, o) else onViewerMessage(link, o)
    }

    private fun pairKeyFor(topic: String): String? {
        val code = pairCode.value?.takeIf { Crypto.pairTopic(it) == topic } ?: viewerPairCode?.takeIf { Crypto.pairTopic(it) == topic }
        return code?.let { Crypto.keyFromCode(it) }
    }

    // ================================================================ pairing

    /** Phone A: shows a QR code and a 6-digit code for 5 minutes. */
    fun startPairing() {
        val s = settings.value
        if (pendingLink.value == null) {
            pendingLink.value = Link(Crypto.randomId(), Crypto.newKey(), relay = s.relay, relayUrl = relayUrl(s))
        }
        pairCode.value = Crypto.sixDigits()
        pairExpires.value = System.currentTimeMillis() + 5 * 60_000L
        refreshTopics()
    }

    fun stopPairing() {
        pendingLink.value = null
        pairCode.value = null
        refreshTopics()
    }

    private fun relayUrl(s: RemoteSettings) = when (s.relay) {
        1 -> s.firebaseUrl
        2 -> s.serverUrl
        else -> s.ntfyUrl
    }

    fun qrText(): String? {
        val l = pendingLink.value ?: return null
        val s = settings.value
        return "hlkp2p:" + JSONObject().put("k", l.key).put("r", s.relay).put("u", relayUrl(s)).put("n", s.deviceName).toString()
    }

    /** Phone B: scanned QR code. */
    fun pairWithQr(text: String): Boolean {
        if (!text.startsWith("hlkp2p:")) return false
        val o = runCatching { JSONObject(text.removePrefix("hlkp2p:")) }.getOrNull() ?: return false
        val link = Link(Crypto.randomId(), o.getString("k"), peerName = o.optString("n", "Station"), claimed = true,
            relay = o.optInt("r", 0), relayUrl = o.optString("u", ""))
        adoptStationLink(link)
        return true
    }

    /** Phone B: typed the 6-digit code shown on Phone A. */
    fun pairWithCode(code: String) {
        val c = code.filter { it.isDigit() }
        if (c.length != 6) {
            engine.toast("The code has 6 digits")
            return
        }
        if (relay == null) restart()
        viewerPairCode = c
        refreshTopics()
        scope.launch {
            delay(2_000) // let the relay subscribe first
            relay?.publish(Crypto.pairTopic(c), envelope(Crypto.keyFromCode(c), JSONObject().put("t", "pair_req").put("name", settings.value.deviceName).toString()))
            engine.toast("Request sent. Accept it on Phone A.")
            delay(120_000)
            if (viewerPairCode == c) {
                viewerPairCode = null
                refreshTopics()
            }
        }
    }

    private fun onPairMessage(topic: String, o: JSONObject) {
        when (o.optString("t")) {
            "pair_req" -> if (isStation) {
                val code = pairCode.value ?: return
                pairRequest.value = PairRequest(o.optString("name", "Phone"), code)
            }
            "pair_ok" -> if (isViewer && viewerPairCode != null) {
                val link = Link(Crypto.randomId(), o.getString("k"), peerName = o.optString("n", "Station"), claimed = true,
                    relay = o.optInt("r", 0), relayUrl = o.optString("u", ""))
                viewerPairCode = null
                adoptStationLink(link)
            }
            "pair_no" -> if (isViewer) {
                viewerPairCode = null
                engine.toast("Phone A declined the pairing")
            }
        }
    }

    private fun adoptStationLink(link: Link) {
        val s = settings.value
        val ns = when (link.relay) {
            1 -> s.copy(role = Role.VIEWER, relay = 1, firebaseUrl = link.relayUrl.ifBlank { s.firebaseUrl })
            2 -> s.copy(role = Role.VIEWER, relay = 2, serverUrl = link.relayUrl.ifBlank { s.serverUrl })
            else -> s.copy(role = Role.VIEWER, relay = 0, ntfyUrl = link.relayUrl.ifBlank { s.ntfyUrl })
        }
        saveLinks(listOf(link) + links.value.filter { it.key != link.key })
        settings.value = ns
        store.saveRemote(ns)
        restart()
        engine.ensureService()
        engine.toast("Paired with ${link.peerName}")
    }

    /** Phone A: answer to a 6-digit pairing request. */
    fun answerPairRequest(accept: Boolean) {
        val req = pairRequest.value ?: return
        pairRequest.value = null
        val topic = Crypto.pairTopic(req.code)
        val key = Crypto.keyFromCode(req.code)
        if (!accept) {
            relay?.publish(topic, envelope(key, JSONObject().put("t", "pair_no").toString()))
            return
        }
        val s = settings.value
        val link = Link(Crypto.randomId(), Crypto.newKey(), peerName = req.name, claimed = true, lastSeen = System.currentTimeMillis(),
            relay = s.relay, relayUrl = relayUrl(s))
        saveLinks(links.value + link)
        refreshTopics()
        relay?.publish(topic, envelope(key, JSONObject().put("t", "pair_ok").put("k", link.key).put("r", s.relay)
            .put("u", relayUrl(s)).put("n", s.deviceName).toString()))
        engine.toast("${req.name} paired")
    }

    fun unlink(id: String) {
        saveLinks(links.value.filter { it.id != id })
        refreshTopics()
    }

    // ================================================================ station

    private fun onStationMessage(link: Link, o: JSONObject) {
        var l = link
        if (pendingLink.value?.id == link.id) {
            // first message from a viewer that scanned the QR code: it is now paired
            l = link.copy(claimed = true, peerName = o.optString("name", "Phone"), lastSeen = System.currentTimeMillis())
            saveLinks(links.value + l)
            pendingLink.value = null
            engine.toast("${l.peerName} paired")
            if (pairCode.value != null) startPairing()
        } else {
            saveLinks(links.value.map { if (it.id == link.id) it.copy(lastSeen = System.currentTimeMillis(), peerName = o.optString("name", it.peerName).ifBlank { it.peerName }) else it })
        }
        when (o.optString("t")) {
            "hello" -> send(l, statusJson())
            "alarm" -> onAlarmCommand(l, o)
            "offer" -> onOffer(l, o)
            "hangup" -> if (o.optString("sid") == call.value.sid || sessionLink?.id == l.id) session?.close("Ended by viewer")
        }
    }

    private fun onAlarmCommand(link: Link, o: JSONObject) {
        if (o.optBoolean("on")) {
            if (!settings.value.allowAlarm) {
                send(link, JSONObject().put("t", "info").put("msg", "Remote alarm is turned off on Phone A"))
                return
            }
            engine.alarm.start(o.optInt("sound", 0), o.optString("msg"), o.optBoolean("flash", true), o.optInt("dur", 60),
                "Started by ${link.peerName}")
        } else {
            engine.alarm.stop()
        }
        scope.launch {
            delay(500)
            publishStatus(force = true)
        }
    }

    fun statusJson(): JSONObject {
        val arr = JSONArray()
        val st = engine.states.value
        engine.sensors.value.filter { it.sendToRemote }.forEach { s ->
            val x = st[s.id] ?: SensorState()
            arr.put(JSONObject().put("id", s.id).put("n", s.name).put("ty", s.type.name).put("z", x.zone.name)
                .put("d", x.distanceCm ?: -1).put("x", x.text).put("o", x.online))
        }
        val bm = context.getSystemService(BatteryManager::class.java)
        return JSONObject().put("t", "status").put("n", settings.value.deviceName)
            .put("bat", bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1)
            .put("chg", bm?.isCharging ?: false)
            .put("rec", engine.recordingNow.value)
            .put("alarm", engine.alarm.active.value != null)
            .put("s", arr)
    }

    /** Sends status to every viewer: every 20 s, and quickly (max every 5 s) when a zone changes. */
    fun publishStatus(force: Boolean = false) {
        if (!isStation || relay == null) return
        val zones = engine.states.value.entries.joinToString { "${it.key}${it.value.zone}${it.value.online}" }
        val now = System.currentTimeMillis()
        if (!force && (zones == lastZones || now - lastStatusSent < 5_000)) return
        lastZones = zones
        lastStatusSent = now
        val o = statusJson()
        links.value.forEach { send(it, o) }
    }

    /** Phone A: a sensor became red/rose. */
    fun sendAlert(sensor: SensorInfo, state: SensorState, photos: Int, title: String? = null) {
        if (!isStation) return
        val o = JSONObject().put("t", "alert").put("id", sensor.id).put("title", title ?: sensor.name)
            .put("z", state.zone.name).put("d", state.distanceCm ?: -1).put("x", state.text).put("p", photos)
            .put("ts", System.currentTimeMillis())
        links.value.forEach { send(it, o) }
        publishStatus(force = true)
    }

    private fun iceServers(): List<PeerConnection.IceServer> {
        val s = settings.value
        val list = mutableListOf(
            PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer(),
            PeerConnection.IceServer.builder("stun:stun1.l.google.com:19302").createIceServer(),
        )
        if (s.turnUrl.isNotBlank()) {
            list.add(PeerConnection.IceServer.builder(s.turnUrl.trim()).setUsername(s.turnUser).setPassword(s.turnPass).createIceServer())
        }
        return list
    }

    private fun onOffer(link: Link, o: JSONObject) {
        val sid = o.optString("sid")
        val video = o.optBoolean("video")
        val needsCamera = video || o.optString("purpose") == "photo"
        val s = settings.value
        fun reject(reason: String) = send(link, JSONObject().put("t", "reject").put("sid", sid).put("reason", reason))
        if (session != null) return reject("Phone A is busy with another viewer")
        if (needsCamera && s.privacyEnabled && RuleEngine.inWindow(System.currentTimeMillis(), s.privacyFrom, s.privacyTo)) {
            return reject("Camera and microphone are off now (privacy hours)")
        }
        if (video && s.requirePin && o.optString("pin") != s.pin) return reject("pin")
        if (needsCamera && !engine.camera.hasPermission()) return reject("Phone A has no camera permission")
        if (video && !s.autoAnswer) {
            incomingCall.value = IncomingCall(link.id, sid, link.peerName, o.getString("sdp"), video)
            notifyIncoming(link.peerName)
            scope.launch {
                delay(30_000)
                if (incomingCall.value?.sid == sid) declineIncoming()
            }
            return
        }
        acceptOffer(link, sid, o.getString("sdp"), video)
    }

    fun acceptIncoming() {
        val ic = incomingCall.value ?: return
        incomingCall.value = null
        cancelNotification(NOTIF_INCOMING)
        val link = links.value.find { it.id == ic.linkId } ?: return
        acceptOffer(link, ic.sid, ic.sdp, ic.video)
    }

    fun declineIncoming() {
        val ic = incomingCall.value ?: return
        incomingCall.value = null
        cancelNotification(NOTIF_INCOMING)
        val link = links.value.find { it.id == ic.linkId } ?: return
        send(link, JSONObject().put("t", "reject").put("sid", ic.sid).put("reason", "Declined by the person at Phone A"))
    }

    private fun hasMic() = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun acceptOffer(link: Link, sid: String, sdp: String, video: Boolean) {
        val track = if (video) engine.camera.acquire("call") else null
        val withMic = video && hasMic()
        if (withMic) speakerOn(true)
        sessionLink = link
        inCallWith.value = link.peerName
        val sess = CallSession(context, iceServers(), object : CallSession.Listener {
            override fun onLocalDescription(sdp: SessionDescription) {
                send(link, JSONObject().put("t", "answer").put("sid", sid).put("sdp", sdp.description))
            }

            override fun onDataOpen() {
                scope.launch {
                    while (session != null && session?.closed == false) {
                        session?.sendText(statusJson().put("t", "live"))
                        delay(1_000)
                    }
                }
            }

            override fun onText(o: JSONObject) = onStationCommand(link, o)

            override fun onClosed(reason: String) {
                stationRecorder?.let { r ->
                    try {
                        engine.camera.track?.removeSink(r)
                    } catch (_: Exception) {
                    }
                    r.stop()
                }
                stationRecorder = null
                if (engine.camera.isUsedBy("call")) engine.camera.release("call")
                if (withMic) speakerOn(false)
                session = null
                sessionLink = null
                inCallWith.value = null
            }
        })
        session = sess
        sess.answer(sdp, track, withMic)
    }

    private fun onStationCommand(link: Link, o: JSONObject) {
        val sess = session ?: return
        when (o.optString("t")) {
            "photo" -> engine.takePhotos(1, "Asked by ${link.peerName}", keep = o.optBoolean("a", true)) { f ->
                sess.sendFile(f, JSONObject().put("kind", "photo").put("label", "Asked by ${link.peerName}").put("a", o.optBoolean("a", true))
                    .put("ts", System.currentTimeMillis())) {
                    if (!o.optBoolean("a", true)) engine.media.remove(f.name)
                }
            }
            "rec_start" -> if (o.optBoolean("a", true) && stationRecorder == null) {
                val track = engine.camera.track ?: return
                val f = engine.media.newFile("video")
                val rec = Mp4Recorder(f) { file, ok -> if (ok) engine.media.add(file, "video", "Recorded by ${link.peerName}", onPhoneA = true) }
                stationRecorder = rec
                track.addSink(rec)
            }
            "rec_stop" -> stationRecorder?.let { r ->
                engine.camera.track?.removeSink(r)
                r.stop()
                stationRecorder = null
            }
            "switch" -> engine.camera.switchCamera()
            "list" -> sess.sendText(JSONObject().put("t", "list").put("items", JSONArray(engine.media.items.value.take(60).map { it.toJson() })))
            "get" -> {
                val item = engine.media.items.value.find { it.name == o.optString("name") } ?: return
                sess.sendFile(engine.media.file(item.name), JSONObject().put("kind", item.kind).put("label", item.label).put("a", true).put("ts", item.ts))
            }
            "latest" -> {
                val since = o.optLong("since")
                val list = engine.media.items.value.filter { it.kind == "photo" && it.ts >= since }.take(5)
                sendSequential(sess, list) { sess.sendText(JSONObject().put("t", "done")) }
            }
        }
    }

    /** Files go one after another, so their pieces don't mix. */
    private fun sendSequential(sess: CallSession, items: List<MediaItem>, then: () -> Unit) {
        val item = items.firstOrNull() ?: return then()
        sess.sendFile(engine.media.file(item.name), JSONObject().put("kind", item.kind).put("label", item.label).put("a", true).put("ts", item.ts)) {
            sendSequential(sess, items.drop(1), then)
        }
    }

    @Suppress("DEPRECATION")
    private fun speakerOn(on: Boolean) {
        val am = context.getSystemService(AudioManager::class.java) ?: return
        try {
            if (on) {
                savedAudioMode = am.mode
                am.mode = AudioManager.MODE_IN_COMMUNICATION
                am.isSpeakerphoneOn = true
            } else {
                am.isSpeakerphoneOn = false
                am.mode = savedAudioMode
            }
        } catch (_: Exception) {
        }
    }

    // ================================================================ viewer

    private fun onViewerMessage(link: Link, o: JSONObject) {
        saveLinks(links.value.map { if (it.id == link.id) it.copy(lastSeen = System.currentTimeMillis()) else it })
        when (o.optString("t")) {
            "status" -> {
                val arr = o.optJSONArray("s") ?: JSONArray()
                stationStatus.value = StationStatus(
                    name = o.optString("n", link.peerName), received = System.currentTimeMillis(),
                    battery = o.optInt("bat", -1), charging = o.optBoolean("chg"), recording = o.optBoolean("rec"),
                    alarm = o.optBoolean("alarm"), sensors = parseSensors(arr),
                )
            }
            "alert" -> {
                val title = o.optString("title")
                val zone = o.optString("z")
                val d = o.optInt("d", -1)
                val text = when (zone) {
                    "RED" -> "Very near" + if (d >= 0) " · %.2f m".format(d / 100f) else ""
                    "ROSE" -> "In range" + if (d >= 0) " · %.2f m".format(d / 100f) else ""
                    else -> o.optString("x")
                }
                val photos = o.optInt("p")
                val entry = AlertEntry(o.optLong("ts", System.currentTimeMillis()), title, text, zone, photos)
                alertLog.value = (listOf(entry) + alertLog.value).take(50)
                notifyAlert(title, text + if (photos > 0) " · photo coming" else "")
                if (photos > 0 && settings.value.autoFetchPhotos && session == null) {
                    val since = entry.ts - 2_000
                    scope.launch {
                        delay(4_000) // give Phone A time to take the photos
                        startData("latest", since = since)
                    }
                }
            }
            "answer" -> if (o.optString("sid") == call.value.sid) session?.setRemoteAnswer(o.getString("sdp"))
            "reject" -> if (o.optString("sid") == call.value.sid) {
                val reason = o.optString("reason")
                session?.close(if (reason == "pin") "Phone A needs the camera PIN (set it in Remote › Settings)" else reason)
            }
            "info" -> engine.toast(o.optString("msg"))
        }
    }

    private fun parseSensors(arr: JSONArray) = (0 until arr.length()).map {
        val s = arr.getJSONObject(it)
        RemoteSensor(s.optString("id"), s.optString("n"), s.optString("ty"), s.optString("z"), s.optInt("d", -1), s.optString("x"), s.optBoolean("o"))
    }

    private fun stationLink(): Link? = links.value.firstOrNull()

    fun sendAlarm(on: Boolean, sound: Int = 0, message: String = "", flash: Boolean = true, durationS: Int = 60) {
        val l = stationLink() ?: return engine.toast("Pair with Phone A first")
        send(l, JSONObject().put("t", "alarm").put("on", on).put("sound", sound).put("msg", message).put("flash", flash).put("dur", durationS))
        engine.toast(if (on) "Alarm sent to Phone A" else "Stop sent to Phone A")
    }

    /** Phone B: live picture and sound. */
    fun startLive(recordRightAway: Boolean = false) {
        startSession("live", video = true)
        if (recordRightAway) pendingRecord = true
    }

    private var pendingRecord = false
    private var latestSince = 0L

    /** Phone B: a data-only connection to fetch a photo, the media list or files. */
    fun startData(purpose: String, name: String? = null, since: Long = 0L) {
        if (session != null) {
            // already connected: just ask
            runDataPurpose(purpose, name, since)
            return
        }
        if (name != null) getQueue.addLast(name)
        latestSince = since
        startSession(purpose, video = false)
    }

    private fun startSession(purpose: String, video: Boolean) {
        val l = stationLink() ?: return engine.toast("Pair with Phone A first")
        if (session != null) return
        val s = settings.value
        val sid = Crypto.randomId(10)
        call.value = CallUi(sid = sid, purpose = purpose, state = "Connecting to ${l.peerName}…", active = true)
        sessionLink = l
        if (video) speakerOn(true)
        val sess = CallSession(context, iceServers(), object : CallSession.Listener {
            override fun onLocalDescription(sdp: SessionDescription) {
                send(l, JSONObject().put("t", "offer").put("sid", sid).put("sdp", sdp.description).put("video", video)
                    .put("purpose", purpose).put("pin", s.stationPin))
            }

            override fun onConnected() {
                call.value = call.value.copy(state = if (video) "Live" else "Connected")
            }

            override fun onDataOpen() {
                if (video) {
                    if (s.talkMode == 1) setTalking(true)
                    if (pendingRecord) {
                        pendingRecord = false
                        setRecording(true)
                    }
                } else {
                    runDataPurpose(purpose, null, latestSince)
                }
            }

            override fun onRemoteVideo(track: VideoTrack) {
                call.value = call.value.copy(video = track)
            }

            override fun onText(o: JSONObject) = onViewerData(o)
            override fun onFileStart(o: JSONObject) = beginFile(o)
            override fun onFileChunk(bytes: ByteArray) = writeChunk(bytes)
            override fun onFileEnd(o: JSONObject) = endFile()

            override fun onClosed(reason: String) {
                viewerRecorder?.let { r ->
                    call.value.video?.removeSink(r)
                    r.stop()
                }
                viewerRecorder = null
                if (video) speakerOn(false)
                session = null
                sessionLink = null
                getQueue.clear()
                call.value = call.value.copy(state = reason, active = false, video = null, recording = false, talking = false)
                if (!video && reason != "Ended" && reason != "Done") engine.toast(reason)
            }
        })
        session = sess
        sess.createOffer(wantVideo = video, wantAudio = video)
        scope.launch {
            delay(30_000)
            if (session === sess && call.value.state.startsWith("Connecting")) sess.close("Phone A did not answer")
        }
    }

    private fun runDataPurpose(purpose: String, name: String?, since: Long) {
        val sess = session ?: return
        when (purpose) {
            "photo" -> {
                transfer.value = "Taking photo on Phone A…"
                sess.sendText(JSONObject().put("t", "photo").put("a", settings.value.alsoSaveOnA))
            }
            "list" -> sess.sendText(JSONObject().put("t", "list"))
            "get" -> {
                if (name != null) getQueue.addLast(name)
                nextGet()
            }
            "latest" -> sess.sendText(JSONObject().put("t", "latest").put("since", since))
        }
    }

    private fun nextGet() {
        val n = getQueue.removeFirstOrNull() ?: return
        transfer.value = "Downloading…"
        session?.sendText(JSONObject().put("t", "get").put("name", n))
    }

    private fun onViewerData(o: JSONObject) {
        when (o.optString("t")) {
            "live" -> call.value = call.value.copy(liveSensors = parseSensors(o.optJSONArray("s") ?: JSONArray()))
            "list" -> {
                val arr = o.optJSONArray("items") ?: JSONArray()
                val mine = engine.media.items.value.map { it.name }.toSet()
                remoteMedia.value = (0 until arr.length()).map { MediaItem.fromJson(arr.getJSONObject(it)) }
                    .map { it.copy(onThisPhone = it.name in mine, onPhoneA = true) }
                if (call.value.purpose == "list") session?.close("Done")
            }
            "done" -> if (call.value.purpose == "latest" && incomingFile == null) session?.close("Done")
        }
    }

    private fun beginFile(o: JSONObject) {
        incomingHeader = o
        incomingReceived = 0L
        val tmp = File(engine.media.dir, "incoming.tmp")
        incomingTmp = tmp
        incomingFile = FileOutputStream(tmp)
        transfer.value = "Receiving ${o.optString("kind")}…"
    }

    private fun writeChunk(bytes: ByteArray) {
        val out = incomingFile ?: return
        out.write(bytes)
        incomingReceived += bytes.size
        val size = incomingHeader?.optLong("size") ?: 0L
        if (size > 0) transfer.value = "Receiving… ${(incomingReceived * 100 / size).coerceAtMost(100)}%"
    }

    private fun endFile() {
        val h = incomingHeader ?: return
        try {
            incomingFile?.close()
        } catch (_: Exception) {
        }
        incomingFile = null
        val tmp = incomingTmp ?: return
        val name = h.optString("name")
        val dest = engine.media.file(name)
        if (settings.value.saveOnB || call.value.purpose != "live") {
            tmp.renameTo(dest)
            engine.media.add(dest, h.optString("kind", "photo"), h.optString("label", "From Phone A"), onPhoneA = h.optBoolean("a", true),
                ts = h.optLong("ts", System.currentTimeMillis()))
        } else {
            tmp.delete()
        }
        remoteMedia.value = remoteMedia.value.map { if (it.name == name) it.copy(onThisPhone = true) else it }
        transfer.value = "Saved ${h.optString("kind")}"
        scope.launch {
            delay(3_000)
            transfer.value = null
        }
        incomingHeader = null
        if (getQueue.isNotEmpty()) {
            nextGet()
        } else if (call.value.purpose == "photo" || call.value.purpose == "get") {
            scope.launch {
                delay(800)
                session?.close("Done")
            }
        }
    }

    fun hangup() {
        val l = sessionLink
        val sid = call.value.sid
        session?.close("Ended")
        if (l != null && isViewer) send(l, JSONObject().put("t", "hangup").put("sid", sid))
    }

    fun setTalking(on: Boolean) {
        session?.setMicEnabled(on)
        call.value = call.value.copy(talking = on)
    }

    fun switchCamera() {
        session?.sendText(JSONObject().put("t", "switch"))
    }

    fun requestPhotoInCall() {
        session?.sendText(JSONObject().put("t", "photo").put("a", settings.value.alsoSaveOnA))
        transfer.value = "Taking photo on Phone A…"
    }

    /** Phone B: record the live picture here and/or on Phone A. */
    fun setRecording(on: Boolean) {
        val s = settings.value
        val sess = session ?: return
        if (on) {
            if (s.saveOnB) {
                val track = call.value.video
                if (track != null) {
                    val f = engine.media.newFile("video")
                    val rec = Mp4Recorder(f) { file, ok ->
                        if (ok) engine.media.add(file, "video", "Live view from ${stationStatus.value.name.ifBlank { "Phone A" }}", onPhoneA = s.alsoSaveOnA)
                    }
                    viewerRecorder = rec
                    track.addSink(rec)
                }
            }
            if (s.alsoSaveOnA) sess.sendText(JSONObject().put("t", "rec_start").put("a", true))
            call.value = call.value.copy(recording = true)
        } else {
            viewerRecorder?.let { r ->
                call.value.video?.removeSink(r)
                r.stop()
            }
            viewerRecorder = null
            sess.sendText(JSONObject().put("t", "rec_stop"))
            call.value = call.value.copy(recording = false)
            engine.toast("Video saved" + if (s.alsoSaveOnA) " here and on Phone A" else "")
        }
    }

    // ================================================================ notifications

    private fun createChannels() {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CH_ALERTS) == null) {
            nm.createNotificationChannel(NotificationChannel(CH_ALERTS, "Alerts from Phone A", NotificationManager.IMPORTANCE_HIGH))
        }
        if (nm.getNotificationChannel(CH_CALLS) == null) {
            nm.createNotificationChannel(NotificationChannel(CH_CALLS, "Live view requests", NotificationManager.IMPORTANCE_HIGH))
        }
    }

    private fun openAppIntent() = PendingIntent.getActivity(
        context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    @SuppressLint("MissingPermission")
    private fun notify(id: Int, n: android.app.Notification) {
        try {
            context.getSystemService(NotificationManager::class.java)?.notify(id, n)
        } catch (_: Exception) {
        }
    }

    private fun cancelNotification(id: Int) {
        context.getSystemService(NotificationManager::class.java)?.cancel(id)
    }

    private fun notifyAlert(title: String, text: String) {
        val now = System.currentTimeMillis()
        if (now - lastAlertTs < 3_000) return
        lastAlertTs = now
        notify(
            NOTIF_ALERT + (now % 1000).toInt(),
            NotificationCompat.Builder(context, CH_ALERTS).setSmallIcon(R.drawable.ic_stat_radar)
                .setContentTitle(title).setContentText(text).setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true).setContentIntent(openAppIntent()).build(),
        )
    }

    private fun notifyIncoming(name: String) {
        fun action(a: String, code: Int) = PendingIntent.getBroadcast(
            context, code, Intent(context, CallActionReceiver::class.java).setAction(a), PendingIntent.FLAG_IMMUTABLE,
        )
        notify(
            NOTIF_INCOMING,
            NotificationCompat.Builder(context, CH_CALLS).setSmallIcon(R.drawable.ic_stat_radar)
                .setContentTitle("$name wants to look and listen").setContentText("Tap Accept to allow live view")
                .setPriority(NotificationCompat.PRIORITY_MAX).setCategory(NotificationCompat.CATEGORY_CALL)
                .setContentIntent(openAppIntent()).setFullScreenIntent(openAppIntent(), true).setOngoing(true)
                .addAction(0, "Accept", action(CallActionReceiver.ACCEPT, 11))
                .addAction(0, "Decline", action(CallActionReceiver.DECLINE, 12))
                .build(),
        )
    }

    companion object {
        const val CH_ALERTS = "remote_alerts"
        const val CH_CALLS = "remote_calls"
        const val NOTIF_INCOMING = 70
        const val NOTIF_ALERT = 100
    }
}
