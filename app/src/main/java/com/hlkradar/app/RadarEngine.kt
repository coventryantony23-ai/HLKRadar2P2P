package com.hlkradar.app

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.hlkradar.app.radar.AlertSettings
import com.hlkradar.app.radar.Beeper
import com.hlkradar.app.radar.BleScanner
import com.hlkradar.app.radar.BtHome
import com.hlkradar.app.radar.GraphColors
import com.hlkradar.app.radar.MotionSettings
import com.hlkradar.app.radar.RadarLink
import com.hlkradar.app.radar.RadarLog
import com.hlkradar.app.radar.RadarReport
import com.hlkradar.app.radar.RecordSettings
import com.hlkradar.app.radar.Store
import com.hlkradar.app.remote.AlarmPlayer
import com.hlkradar.app.remote.CameraHub
import com.hlkradar.app.remote.CameraMotion
import com.hlkradar.app.remote.MediaFiles
import com.hlkradar.app.remote.Mp4Recorder
import com.hlkradar.app.remote.PhotoGrabber
import com.hlkradar.app.remote.RemoteManager
import com.hlkradar.app.remote.Role
import com.hlkradar.app.rules.Rule
import com.hlkradar.app.rules.RuleAction
import com.hlkradar.app.rules.RuleEngine
import com.hlkradar.app.sensors.RadarSensor
import com.hlkradar.app.sensors.SensorInfo
import com.hlkradar.app.sensors.SensorState
import com.hlkradar.app.sensors.SensorType
import com.hlkradar.app.sensors.Zone
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import kotlin.coroutines.resume

/**
 * App-wide engine: all sensors (HLK radars, Bluetooth sensors, camera motion),
 * alerts, the history log, rules, camera actions and the remote link.
 * Lives for the whole process; a foreground service keeps it running.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RadarEngine private constructor(val app: Application) {

    companion object {
        @Volatile
        private var instance: RadarEngine? = null

        fun get(context: Context): RadarEngine =
            instance ?: synchronized(this) {
                instance ?: RadarEngine(context.applicationContext as Application).also {
                    instance = it
                    it.start()
                }
            }

        private const val PULSE_MS = 10_000L
    }

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val dbDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val main = Handler(Looper.getMainLooper())

    val store = Store(app)
    private val log = RadarLog(app)
    private val beeper = Beeper(app)
    val scanner = BleScanner(app)
    val media = MediaFiles(app)
    val camera = CameraHub(app)
    val alarm = AlarmPlayer(app)
    lateinit var remote: RemoteManager
        private set

    val message = MutableStateFlow<String?>(null)
    fun toast(s: String) {
        message.value = s
    }

    // ---------- sensors ----------
    val sensors = MutableStateFlow(store.loadSensors())
    val states = MutableStateFlow<Map<String, SensorState>>(emptyMap())
    val radars = MutableStateFlow<Map<String, RadarSensor>>(emptyMap())

    // ---------- alerts ----------
    val sharedAlerts = MutableStateFlow(store.loadAlerts("shared") ?: AlertSettings())
    val ownAlerts = MutableStateFlow<Map<String, AlertSettings>>(emptyMap())
    fun alertsFor(id: String?): AlertSettings = id?.let { ownAlerts.value[it] } ?: sharedAlerts.value

    // ---------- history, rules, graph ----------
    val recordSettings = MutableStateFlow(store.loadRecord())
    val graphColors = MutableStateFlow(store.loadColors())
    val recordingNow = MutableStateFlow(false)
    val statusLine = MutableStateFlow("Starting…")
    val rules = MutableStateFlow(store.loadRules())
    private val ruleEngine = RuleEngine()

    // ---------- camera motion ----------
    val motionSettings = MutableStateFlow(store.loadMotion())
    val motionLevel = MutableStateFlow(0f to 0f)
    private var motionZone = Zone.NONE
    private var motionLast = 0L
    private val cameraMotion = CameraMotion({ motionSettings.value }) { z, area, red ->
        main.post {
            motionLevel.value = area to red
            if (z != Zone.NONE) {
                if (motionZone == Zone.NONE || z.ordinal >= motionZone.ordinal) motionZone = z
                motionLast = System.currentTimeMillis()
            }
        }
    }
    private var motionRunning = false

    // ---------- headphones ----------
    val headphoneName = MutableStateFlow<String?>(null)
    private val audioManager: AudioManager = app.getSystemService(AudioManager::class.java)

    private fun start() {
        remote = RemoteManager(app, this, store, scope)
        audioManager.registerAudioDeviceCallback(object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) = refreshHeadphones()
            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) = refreshHeadphones()
        }, main)
        refreshHeadphones()
        val own = HashMap<String, AlertSettings>()
        sensors.value.filter { it.type == SensorType.RADAR }.forEach { s -> store.loadAlerts(s.id)?.let { own[s.id] = it } }
        ownAlerts.value = own

        scanner.onBtHome = { addr, _, reading -> onBtHome(addr, reading) }
        scope.launch { scanner.messages.collect { toast(it) } }
        rebuildRadars()
        scope.launch { stateLoop() }
        scope.launch { beepLoop() }
        scope.launch { secondLoop() }
        remote.restart()
    }

    private fun refreshHeadphones() {
        headphoneName.value = beeper.headphones()?.let { d ->
            val name = d.productName?.toString()?.takeIf { it.isNotBlank() } ?: "Headphones"
            "$name (${Beeper.typeLabel(d.type)})"
        }
    }

    fun hasPerm(p: String) = ContextCompat.checkSelfPermission(app, p) == PackageManager.PERMISSION_GRANTED

    // ================================================================ sensors

    private fun saveSensors(list: List<SensorInfo>) {
        sensors.value = list
        store.saveSensors(list)
        rebuildRadars()
        ensureService()
    }

    fun addSensor(info: SensorInfo) {
        scanner.stopDiscovery() // scanning slows down connecting on some phones
        saveSensors(sensors.value.filter { it.id != info.id } + info)
        // the new radar connects by itself (rebuildRadars) - don't start a second attempt here
    }

    fun updateSensor(info: SensorInfo) {
        saveSensors(sensors.value.map { if (it.id == info.id) info else it })
        radars.value[info.id]?.info = info
    }

    fun removeSensor(id: String) {
        radars.value[id]?.disconnect()
        store.saveAlerts(id, null)
        saveSensors(sensors.value.filter { it.id != id })
        states.value = states.value - id
    }

    fun newSensorId() = "s" + System.currentTimeMillis().toString(36)

    private fun rebuildRadars() {
        val current = radars.value.toMutableMap()
        val wanted = sensors.value.filter { it.type == SensorType.RADAR }
        current.keys.filter { id -> wanted.none { it.id == id } }.forEach { current.remove(it)?.disconnect() }
        wanted.forEach { info ->
            val r = current[info.id]
            if (r == null) {
                val created = RadarSensor(app, store, scope, info) { toast(it) }
                current[info.id] = created
                if (hasBluetoothPerm() && !store.bluetoothOff(info.address ?: "")) main.postDelayed({ created.connect() }, 500)
            } else {
                r.info = info
            }
        }
        radars.value = current
        scanner.setPassive(hasBluetoothPerm() && sensors.value.any { it.usesBtHome })
        val needMotion = sensors.value.any { it.type == SensorType.CAMERA }
        setMotionRunning(needMotion)
    }

    fun hasBluetoothPerm() = if (Build.VERSION.SDK_INT >= 31) hasPerm(Manifest.permission.BLUETOOTH_CONNECT) && hasPerm(Manifest.permission.BLUETOOTH_SCAN)
    else hasPerm(Manifest.permission.ACCESS_FINE_LOCATION)

    /** Called after permissions are granted. */
    fun onPermissionsChanged() {
        radars.value.values.forEach { if (it.connection.value == RadarLink.Conn.DISCONNECTED && !store.bluetoothOff(it.address)) it.connect() }
        scanner.setPassive(hasBluetoothPerm() && sensors.value.any { it.usesBtHome })
        setMotionRunning(sensors.value.any { it.type == SensorType.CAMERA })
        ensureService()
    }

    private fun setMotionRunning(on: Boolean) {
        if (on == motionRunning) return
        if (on) {
            val track = camera.acquire("motion", preferFront = motionSettings.value.frontCamera) ?: return
            track.addSink(cameraMotion)
            motionRunning = true
        } else {
            camera.track?.removeSink(cameraMotion)
            camera.release("motion")
            motionRunning = false
        }
    }

    fun updateMotion(m: MotionSettings) {
        val cameraChanged = m.frontCamera != motionSettings.value.frontCamera
        motionSettings.value = m
        store.saveMotion(m)
        if (cameraChanged && camera.track != null && camera.front != m.frontCamera) camera.switchCamera()
    }

    private fun onBtHome(address: String, r: BtHome.Reading) {
        val s = sensors.value.find { it.address == address && it.usesBtHome } ?: return
        val now = System.currentTimeMillis()
        val prev = states.value[s.id] ?: SensorState()
        val active = when (s.type) {
            SensorType.DOOR -> r.open ?: prev.active
            SensorType.MOTION -> r.motion ?: prev.active
            SensorType.CLIMATE -> false
            else -> r.open ?: r.motion ?: prev.active
        }
        val temp = r.temperature ?: prev.temperature
        val hum = r.humidity ?: prev.humidity
        val text = when {
            r.encrypted -> "Encrypted · turn off encryption on the sensor"
            s.type == SensorType.DOOR -> if (active) "Open" else "Closed"
            s.type == SensorType.MOTION -> if (active) "Motion" else "No motion"
            temp != null -> "%.1f °C".format(temp) + (hum?.let { " · %.0f%%".format(it) } ?: "")
            r.button != null -> "Button ${r.button}"
            else -> if (active) "Triggered" else "OK"
        }
        val zone = if (active) treatZone(s.treatAs) else Zone.NONE
        val st = SensorState(
            online = true, zone = zone, active = active, text = text, battery = r.battery ?: prev.battery,
            temperature = temp, humidity = hum, updated = now,
            activeSince = if (active && !prev.active) now else if (active) prev.activeSince else 0L,
        )
        setState(s, st)
    }

    private fun treatZone(t: Int) = when (t) {
        2 -> Zone.RED
        1 -> Zone.ROSE
        else -> Zone.NONE
    }

    private val lastZone = HashMap<String, Zone>()

    private fun setState(s: SensorInfo, st: SensorState) {
        val prevZone = lastZone[s.id] ?: Zone.NONE
        states.value = states.value + (s.id to st)
        lastZone[s.id] = st.zone
        if ((st.zone == Zone.RED || st.zone == Zone.ROSE) && st.zone.ordinal > prevZone.ordinal) onZoneRise(s, st)
        else if (st.zone != prevZone && isStation()) remote.publishStatus()
    }

    private val lastAlert = HashMap<String, Long>()

    /** A sensor went into the rose or red zone. */
    private fun onZoneRise(s: SensorInfo, st: SensorState) {
        val now = System.currentTimeMillis()
        var photos = 0
        val rs = remote.settings.value
        if (st.zone == Zone.RED && now - (lastAlert[s.id] ?: 0L) > 15_000L) {
            if ((s.photoOnTrigger || (isStation() && rs.autoPhotoRed)) && camera.hasPermission()) {
                photos = 3
                takePhotos(3, "${s.name} · very near")
            }
            if (isStation() && rs.autoVideoRed && camera.hasPermission()) recordClip(15, "${s.name} · very near")
        }
        if (s.sendToRemote && now - (lastAlert[s.id] ?: 0L) > 15_000L) {
            lastAlert[s.id] = now
            remote.sendAlert(s, st, photos)
        } else {
            remote.publishStatus()
        }
    }

    private fun isStation() = remote.settings.value.role == Role.STATION

    private fun zoneOf(r: RadarReport?, a: AlertSettings): Zone {
        if (r == null || r.state == 0) return Zone.NONE
        val cm = if (a.movingOnly) {
            if ((r.state and 1) == 0) return Zone.NONE
            r.movingCm
        } else {
            r.detectCm
        }
        val m = cm / 100f
        return when {
            m <= a.redMaxM -> Zone.RED
            m <= a.roseMaxM -> Zone.ROSE
            else -> Zone.FAR
        }
    }

    fun targetCm(r: RadarReport, a: AlertSettings): Int =
        if (a.movingOnly && (r.state and 1) != 0) r.movingCm else r.detectCm

    /** Radars and camera motion: 4 times a second. */
    private suspend fun stateLoop() {
        while (true) {
            val now = System.currentTimeMillis()
            sensors.value.forEach { s ->
                when (s.type) {
                    SensorType.RADAR -> {
                        val r = radars.value[s.id] ?: return@forEach
                        val conn = r.connection.value
                        val rep = r.report.value
                        val a = alertsFor(s.id)
                        val zone = if (conn == RadarLink.Conn.CONNECTED) zoneOf(rep, a) else Zone.NONE
                        val active = rep != null && rep.state != 0
                        val dist = rep?.let { targetCm(it, a) }
                        val text = when (conn) {
                            RadarLink.Conn.CONNECTED -> if (rep == null) "Waiting for data" else if (!active) "No target" else "%.2f m · %s".format(dist!! / 100f, rep.stateText)
                            RadarLink.Conn.CONNECTING -> "Connecting…"
                            RadarLink.Conn.AUTH_FAILED -> "Password needed"
                            RadarLink.Conn.DISCONNECTED -> if (store.bluetoothOff(r.address)) "Bluetooth off" else "Offline"
                        }
                        val prev = states.value[s.id]
                        val st = SensorState(
                            online = conn == RadarLink.Conn.CONNECTED, zone = zone, active = active,
                            distanceCm = if (active) dist else null, text = text, updated = now,
                            activeSince = if (active && prev?.active != true) now else prev?.activeSince ?: 0L,
                        )
                        if (st.copy(updated = 0, activeSince = 0) != prev?.copy(updated = 0, activeSince = 0)) setState(s, st)
                    }
                    SensorType.CAMERA -> {
                        if (motionZone != Zone.NONE && now - motionLast > 3_000L) motionZone = Zone.NONE
                        val active = motionZone != Zone.NONE
                        val zone = when {
                            !active || s.treatAs == 0 -> Zone.NONE
                            motionZone == Zone.RED -> Zone.RED
                            else -> Zone.ROSE
                        }
                        val text = when {
                            !camera.hasPermission() -> "Camera permission needed"
                            !motionRunning -> "Camera busy"
                            motionZone == Zone.RED -> "Motion in red box"
                            active -> "Motion"
                            else -> "No motion"
                        }
                        val prev = states.value[s.id]
                        val st = SensorState(
                            online = motionRunning, zone = zone, active = active, text = text, updated = now,
                            activeSince = if (active && prev?.active != true) now else prev?.activeSince ?: 0L,
                        )
                        if (st.copy(updated = 0, activeSince = 0) != prev?.copy(updated = 0, activeSince = 0)) setState(s, st)
                    }
                    else -> {
                        val prev = states.value[s.id]
                        if (prev == null) {
                            setState(s, SensorState(online = false, text = "Waiting for signal"))
                        } else if (prev.online && now - prev.updated > 15 * 60_000L) {
                            setState(s, prev.copy(online = false, zone = Zone.NONE, text = "No signal for 15 min"))
                        }
                    }
                }
            }
            if (!motionRunning && sensors.value.any { it.type == SensorType.CAMERA } && camera.hasPermission()) setMotionRunning(true)
            delay(250)
        }
    }

    // ================================================================ beeps

    private suspend fun beepLoop() {
        var last = Zone.NONE
        var lastSensor = ""
        var nextAt = 0L
        var flip = false
        while (true) {
            val now = SystemClock.elapsedRealtime()
            val wall = System.currentTimeMillis()
            // the most urgent sensor that may beep
            var best: SensorInfo? = null
            var bestZone = Zone.NONE
            sensors.value.forEach { s ->
                if (!s.beep) return@forEach
                val st = states.value[s.id] ?: return@forEach
                if (st.zone != Zone.RED && st.zone != Zone.ROSE) return@forEach
                if (s.type != SensorType.RADAR && wall - st.activeSince > PULSE_MS) return@forEach
                if (st.zone.ordinal > bestZone.ordinal) {
                    best = s
                    bestZone = st.zone
                }
            }
            val a = alertsFor(best?.takeIf { it.type == SensorType.RADAR }?.id)
            val key = best?.id ?: ""
            if (bestZone != last || key != lastSensor) {
                last = bestZone
                lastSensor = key
                nextAt = now
            }
            if (a.master && now >= nextAt) {
                if (bestZone == Zone.RED && a.redEnabled) {
                    when (a.redTone) {
                        0 -> { beeper.play(Beeper.Tone.BEEP, 100, a); nextAt = now + 250 }
                        1 -> { beeper.play(Beeper.Tone.CONTINUOUS, 400, a); nextAt = now + 400 }
                        else -> {
                            flip = !flip
                            beeper.play(if (flip) Beeper.Tone.SIREN_HIGH else Beeper.Tone.SIREN_LOW, 300, a)
                            nextAt = now + 320
                        }
                    }
                } else if (bestZone == Zone.ROSE && a.roseEnabled) {
                    when (a.roseTone) {
                        0 -> { beeper.play(Beeper.Tone.BEEP, 150, a); nextAt = now + 900 }
                        1 -> { beeper.play(Beeper.Tone.BEEP2, 200, a); nextAt = Long.MAX_VALUE }
                        else -> { beeper.play(Beeper.Tone.CHIME, 300, a); nextAt = now + 1500 }
                    }
                }
            }
            delay(50)
        }
    }

    fun testBeep(red: Boolean, a: AlertSettings) {
        val played = if (red) {
            when (a.redTone) {
                0 -> beeper.play(Beeper.Tone.BEEP, 100, a)
                1 -> beeper.play(Beeper.Tone.CONTINUOUS, 500, a)
                else -> beeper.play(Beeper.Tone.SIREN_HIGH, 400, a)
            }
        } else {
            when (a.roseTone) {
                0 -> beeper.play(Beeper.Tone.BEEP, 150, a)
                1 -> beeper.play(Beeper.Tone.BEEP2, 200, a)
                else -> beeper.play(Beeper.Tone.CHIME, 300, a)
            }
        }
        if (!played) toast("No headphones connected")
    }

    /** key null = settings shared by all radars. */
    fun updateAlerts(key: String?, a: AlertSettings) {
        if (key == null) {
            sharedAlerts.value = a
            store.saveAlerts("shared", a)
        } else {
            ownAlerts.value = ownAlerts.value + (key to a)
            store.saveAlerts(key, a)
        }
    }

    fun setOwnAlerts(id: String, own: Boolean) {
        if (own) updateAlerts(id, sharedAlerts.value)
        else {
            ownAlerts.value = ownAlerts.value - id
            store.saveAlerts(id, null)
        }
    }

    // ================================================================ camera actions

    private suspend fun grabJpeg(skip: Int): ByteArray? {
        val track = camera.track ?: return null
        return withTimeoutOrNull(5_000) {
            suspendCancellableCoroutine { cont ->
                lateinit var sink: PhotoGrabber
                sink = PhotoGrabber(skip) { jpeg ->
                    main.post {
                        track.removeSink(sink)
                        if (cont.isActive) cont.resume(jpeg)
                    }
                }
                track.addSink(sink)
                cont.invokeOnCancellation { main.post { track.removeSink(sink) } }
            }
        }
    }

    /** Takes photos with this phone's camera and saves them. */
    fun takePhotos(count: Int, label: String, keep: Boolean = true, onEach: ((File) -> Unit)? = null) {
        val wasRunning = camera.track != null
        camera.acquire("photo") ?: return toast("Camera not available")
        scope.launch {
            try {
                repeat(count) { i ->
                    val jpeg = grabJpeg(if (i == 0 && !wasRunning) 12 else 1) ?: return@repeat
                    val f = media.newFile("photo")
                    withContext(Dispatchers.IO) { f.writeBytes(jpeg) }
                    media.add(f, "photo", label, onPhoneA = isStation())
                    onEach?.invoke(f)
                    if (i < count - 1) delay(800)
                }
            } finally {
                camera.release("photo")
            }
        }
    }

    /** Records a short clip with this phone's camera. */
    fun recordClip(seconds: Int, label: String) {
        val track = camera.acquire("clip") ?: return
        val f = media.newFile("video")
        lateinit var rec: Mp4Recorder
        rec = Mp4Recorder(f, seconds * 1000L) { file, ok ->
            main.post {
                track.removeSink(rec)
                camera.release("clip")
                if (ok) media.add(file, "video", label, onPhoneA = isStation())
            }
        }
        track.addSink(rec)
    }

    // ================================================================ recording & history

    data class HistoryData(
        val from: Long, val to: Long,
        val buckets: List<RadarLog.Bucket>,
        val zoneSeconds: Map<Int, Int>,
        val eventCounts: Map<Int, Int>,
        val events: List<RadarLog.Event>,
        val dbBytes: Long, val oldest: Long?,
    )

    fun updateRecord(r: RecordSettings) {
        recordSettings.value = r
        store.saveRecord(r)
    }

    fun startTimer(durationMs: Long) =
        updateRecord(recordSettings.value.copy(enabled = true, mode = 2, timerEnd = System.currentTimeMillis() + durationMs))

    fun updateColors(c: GraphColors) {
        graphColors.value = c
        store.saveColors(c)
    }

    fun isRecordingTime(now: Long = System.currentTimeMillis()): Boolean {
        val s = recordSettings.value
        if (!s.enabled) return false
        return when (s.mode) {
            0 -> true
            1 -> RuleEngine.inWindow(now, s.startMin, s.endMin)
            else -> now < s.timerEnd
        }
    }

    suspend fun loadHistory(periodMs: Long, zoneFilter: Int?, sensor: String?, points: Int = 240): HistoryData = withContext(dbDispatcher) {
        val to = System.currentTimeMillis()
        val from = to - periodMs
        HistoryData(
            from, to, log.buckets(from, to, (periodMs / points).coerceAtLeast(1000L), zoneFilter, sensor),
            log.zoneSeconds(from, to, sensor), log.eventCounts(from, to, sensor),
            log.events(from, to, zoneFilter, sensor, 100), log.sizeBytes(), log.oldestSample(),
        )
    }

    suspend fun loadEnergy(periodMs: Long, sensor: String, points: Int): List<com.hlkradar.app.ui.EnergySample> {
        val to = System.currentTimeMillis()
        return loadEnergyRange(to - periodMs, to, sensor, points, false)
    }

    /** Energy between two times; peak (highest) or average per time step. */
    suspend fun loadEnergyRange(from: Long, to: Long, sensor: String, points: Int, average: Boolean): List<com.hlkradar.app.ui.EnergySample> = withContext(dbDispatcher) {
        log.energyBuckets(from, to, ((to - from) / points.coerceAtLeast(10)).coerceAtLeast(5000L), sensor)
            .map { if (average) com.hlkradar.app.ui.EnergySample(it.ts, it.avgMoving, it.avgStill) else com.hlkradar.app.ui.EnergySample(it.ts, it.moving, it.still) }
    }

    suspend fun oldestEnergy(sensor: String): Long? = withContext(dbDispatcher) { log.oldestEnergy(sensor) }

    fun clearLog() {
        scope.launch(dbDispatcher) { log.clear() }
        toast("Log cleared")
    }

    suspend fun exportCsv(periodMs: Long): File = withContext(dbDispatcher) {
        val to = System.currentTimeMillis()
        val events = log.allEvents(to - periodMs, to)
        val names = sensors.value.associate { it.id to it.name }
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
        val dir = File(app.cacheDir, "exports").apply { mkdirs() }
        val file = File(dir, "hlk-radar-log.csv")
        file.bufferedWriter().use { w ->
            w.write("sensor,start,end,duration_s,zone,closest_m\n")
            events.forEach { e ->
                val zoneName = when (e.zone) { 3 -> "very near (red)"; 2 -> "in range (rose)"; else -> "far" }
                val name = (names[e.sensor] ?: e.sensor).replace(",", " ")
                w.write("$name,${fmt.format(java.util.Date(e.start))},${fmt.format(java.util.Date(e.end))},${(e.end - e.start) / 1000},$zoneName,${"%.2f".format(java.util.Locale.US, e.minCm / 100f)}\n")
            }
        }
        file
    }

    private val curEvent = HashMap<String, Triple<Long, Zone, Int>>() // sensor -> (event id, zone, min cm)

    private class EnergyAcc(val minute: Long) {
        var n = 0; var mMax = 0; var sMax = 0; var mSum = 0f; var sSum = 0f
        fun add(m: Int, s: Int) { n++; mMax = maxOf(mMax, m); sMax = maxOf(sMax, s); mSum += m; sSum += s }
    }
    private val energyAcc = HashMap<String, EnergyAcc>()

    /** Once a second: history samples, zone visits, rules, status, pruning. */
    private suspend fun secondLoop() {
        var lastPrune = 0L
        var lastEnergyLog = 0L
        var lastScanRefresh = SystemClock.elapsedRealtime()
        while (true) {
            val now = System.currentTimeMillis()
            val recTime = isRecordingTime(now)
            val st = states.value
            recordingNow.value = recTime && st.values.any { it.online }
            try {
                withContext(dbDispatcher) {
                    sensors.value.forEach { s ->
                        val x = st[s.id]
                        val zone = x?.zone ?: Zone.NONE
                        val logIt = recTime && s.record && x != null && x.online && zone != Zone.NONE
                        val cur = curEvent[s.id]
                        if (logIt) {
                            val cm = x!!.distanceCm ?: 0
                            log.addSample(now, s.id, cm, if (x.active) 1 else 0, zone.ordinal)
                            if (cur == null || cur.second != zone) {
                                cur?.let { log.updateEvent(it.first, now, it.third) }
                                curEvent[s.id] = Triple(log.openEvent(s.id, now, zone.ordinal, cm), zone, cm)
                            } else {
                                val m = if (cm > 0) minOf(cur.third, cm) else cur.third
                                curEvent[s.id] = cur.copy(third = m)
                                log.updateEvent(cur.first, now, m)
                            }
                        } else if (cur != null) {
                            log.updateEvent(cur.first, now, cur.third)
                            curEvent.remove(s.id)
                        }
                    }
                    // HLK radar energy, 24/7 (separate from the detection schedule):
                    // every second into a per-minute summary, every 5 s as raw points
                    val energyOn = recordSettings.value.energyAlways || recTime
                    val raw5 = now - lastEnergyLog >= 5000L
                    if (raw5) lastEnergyLog = now
                    val minute = now / 60_000L * 60_000L
                    radars.value.values.forEach { r ->
                        val rep = r.report.value
                        val fresh = r.connection.value == RadarLink.Conn.CONNECTED && rep != null && now - r.lastReport.value < 5000L
                        val acc = energyAcc[r.id]
                        if (acc != null && acc.minute != minute) {
                            if (acc.n > 0) log.addEnergyMinute(acc.minute, r.id, acc.mMax, acc.sMax, acc.mSum / acc.n, acc.sSum / acc.n)
                            energyAcc.remove(r.id)
                        }
                        if (energyOn && fresh && rep != null) {
                            val a = energyAcc.getOrPut(r.id) { EnergyAcc(minute) }
                            a.add(rep.movingEnergy, rep.stillEnergy)
                            if (raw5) log.addEnergy(now, r.id, rep.movingEnergy, rep.stillEnergy)
                        }
                    }
                    if (now - lastPrune > 3_600_000L) {
                        lastPrune = now
                        log.prune(now - recordSettings.value.retentionDays * 86_400_000L)
                        log.pruneEnergy(now)
                    }
                }
            } catch (_: Exception) {
            }
            if (now - lastPrune < 1_500) {
                val days = remote.settings.value.deleteAfterDays
                if (days > 0) media.prune(days)
            }

            // rules
            ruleEngine.evaluate(rules.value, st, now).forEach { runRule(it) }

            // keep the BTHome scan alive
            if (SystemClock.elapsedRealtime() - lastScanRefresh > 20 * 60_000L) {
                lastScanRefresh = SystemClock.elapsedRealtime()
                scanner.refreshPassive()
            }

            val online = st.values.count { it.online }
            val worst = st.values.maxByOrNull { it.zone.ordinal }?.zone ?: Zone.NONE
            val roleText = when (remote.settings.value.role) {
                Role.STATION -> " · Phone A"
                Role.VIEWER -> " · Phone B"
                Role.NONE -> ""
            }
            statusLine.value = "$online of ${sensors.value.size} sensors online · " + when (worst) {
                Zone.RED -> "VERY NEAR"
                Zone.ROSE -> "In range"
                else -> "Quiet"
            } + (if (recordingNow.value) " · Recording" else "") + roleText + (alarm.active.value?.let { " · ALARM" } ?: "")
            delay(1000L - (System.currentTimeMillis() % 1000L))
        }
    }

    private fun runRule(r: Rule) {
        val title = "Rule: ${r.name}"
        if (RuleAction.BEEP in r.actions) {
            val a = sharedAlerts.value
            scope.launch {
                repeat(5) {
                    beeper.play(Beeper.Tone.BEEP2, 200, a)
                    delay(400)
                }
            }
        }
        if (RuleAction.ALARM in r.actions) alarm.start(0, "", true, 60, title)
        if (RuleAction.PHOTO in r.actions && camera.hasPermission()) takePhotos(3, title)
        if (RuleAction.VIDEO in r.actions && camera.hasPermission()) recordClip(15, title)
        if (RuleAction.ALERT in r.actions) {
            val s = sensors.value.find { it.id == r.first.sensorId }
            if (s != null) remote.sendAlert(s, states.value[s.id] ?: SensorState(), if (RuleAction.PHOTO in r.actions) 3 else 0, title)
        }
        toast("$title")
    }

    fun saveRule(r: Rule) {
        val list = if (rules.value.any { it.id == r.id }) rules.value.map { if (it.id == r.id) r else it } else rules.value + r
        rules.value = list
        store.saveRules(list)
    }

    fun deleteRule(id: String) {
        rules.value = rules.value.filter { it.id != id }
        store.saveRules(rules.value)
    }

    // ================================================================ background service

    /**
     * Stops everything (sensors, beeps, recording, remote link, background service)
     * and closes the app. It starts again next time it is opened.
     */
    fun exit(activity: android.app.Activity?) {
        try {
            alarm.stop()
            remote.hangup()
            radars.value.values.forEach { it.disconnect() }
            scanner.stopDiscovery()
            scanner.setPassive(false)
            if (motionRunning) setMotionRunning(false)
        } catch (_: Exception) {
        }
        app.stopService(Intent(app, RadarService::class.java))
        activity?.finishAndRemoveTask()
        main.postDelayed({ android.os.Process.killProcess(android.os.Process.myPid()) }, 500)
    }

    /** Starts (or updates) the foreground service with what this phone needs. */
    fun ensureService() {
        val needed = sensors.value.isNotEmpty() || remote.settings.value.role != Role.NONE
        val intent = Intent(app, RadarService::class.java)
        if (!needed) {
            app.stopService(intent)
            return
        }
        try {
            ContextCompat.startForegroundService(app, intent)
        } catch (_: Exception) {
            // not allowed from the background on newer Android; it starts next time the app is opened
        }
    }

    fun foregroundTypes(): Int {
        if (Build.VERSION.SDK_INT < 29) return 0
        var t = 0
        if (hasBluetoothPerm()) t = t or android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        val role = remote.settings.value.role
        val cameraUse = role == Role.STATION || sensors.value.any { it.type == SensorType.CAMERA }
        if (Build.VERSION.SDK_INT >= 30) {
            if (cameraUse && hasPerm(Manifest.permission.CAMERA)) t = t or android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            if (role == Role.STATION && hasPerm(Manifest.permission.RECORD_AUDIO)) t = t or android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }
        if (Build.VERSION.SDK_INT >= 34 && role != Role.NONE) t = t or android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING
        if (t == 0 && Build.VERSION.SDK_INT >= 34) t = android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING
        return t
    }
}
