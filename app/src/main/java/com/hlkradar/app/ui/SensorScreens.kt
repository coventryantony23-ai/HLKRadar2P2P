@file:OptIn(ExperimentalMaterial3Api::class)

package com.hlkradar.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.hlkradar.app.RadarEngine
import com.hlkradar.app.radar.AlertSettings
import com.hlkradar.app.radar.Ld2410
import com.hlkradar.app.radar.RadarLink
import com.hlkradar.app.radar.RadarReport
import com.hlkradar.app.remote.WebRtcEnv
import com.hlkradar.app.rules.Condition
import com.hlkradar.app.rules.Rule
import com.hlkradar.app.rules.RuleAction
import com.hlkradar.app.rules.describe
import com.hlkradar.app.rules.statesFor
import com.hlkradar.app.sensors.SensorInfo
import com.hlkradar.app.sensors.SensorState
import com.hlkradar.app.sensors.SensorType
import com.hlkradar.app.sensors.Zone
import com.hlkradar.app.sensors.zoneLabel
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoTrack
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

// ======================================================================
// Dashboard
// ======================================================================

@Composable
fun SensorsScreen(vm: RadarEngine, nav: Nav) {
    val sensors by vm.sensors.collectAsState()
    val states by vm.states.collectAsState()
    val rec by vm.recordingNow.collectAsState()
    val rules by vm.rules.collectAsState()
    var room by rememberSaveable { mutableStateOf("") }
    val rooms = sensors.map { it.room }.filter { it.isNotBlank() }.distinct()
    val shown = sensors.filter { room.isBlank() || it.room == room }
    val online = states.values.count { it.online }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Column {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, top = 16.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Sensors", fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    Text("${sensors.size} sensors · $online online" + if (rec) " · ● Recording" else "", fontSize = 12.sp, color = Muted)
                }
                Button(onClick = { nav.go("add") }, modifier = Modifier.height(44.dp)) { Text("+ Add") }
            }
            androidx.compose.material3.HorizontalDivider(color = Line)
        }
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (rooms.isNotEmpty()) {
                ToneChips(listOf("All rooms") + rooms, if (room.isBlank()) 0 else rooms.indexOf(room) + 1) {
                    room = if (it == 0) "" else rooms[it - 1]
                }
            }
            if (sensors.isEmpty()) {
                Panel(border = Ink, borderWidth = 2.dp) {
                    Text("Add your first sensor", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    Hint("An HLK-LD2410C radar, a Bluetooth door, motion or temperature sensor, or this phone's camera.")
                    PrimaryButton("Add a sensor") { nav.go("add") }
                }
            }
            val radarList = shown.filter { it.type == SensorType.RADAR }
            if (radarList.isNotEmpty()) {
                SectionLabel("HLK radars")
                radarList.forEach { s -> RadarCard(s, states[s.id]) { nav.go("radar:${s.id}") } }
            }
            val others = shown.filter { it.type != SensorType.RADAR }
            if (others.isNotEmpty()) {
                SectionLabel("Other sensors")
                Panel {
                    others.forEach { s ->
                        val st = states[s.id] ?: SensorState()
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(RoundedCornerShape(8.dp)).clickable { nav.go("sensor:${s.id}") },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(s.name, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                                Text(s.type.label + (st.battery?.let { " · battery $it%" } ?: "") + if (s.room.isNotBlank()) " · ${s.room}" else "",
                                    fontSize = 12.sp, color = Muted)
                            }
                            val col = when {
                                !st.online -> Muted
                                st.zone == Zone.RED -> RedText
                                st.zone == Zone.ROSE -> RoseText
                                else -> Ink
                            }
                            Text(st.text, fontSize = 13.sp, fontWeight = if (st.active) FontWeight.Bold else FontWeight.Normal, color = col)
                        }
                    }
                }
            }
            Panel(Modifier.clickable { nav.go("rules") }) {
                NavRow("Rules (when this, do that)", "${rules.count { it.enabled }} on") { nav.go("rules") }
            }
            val radarsCount = sensors.count { it.type == SensorType.RADAR }
            if (radarsCount > 0) {
                Hint("Bluetooth: $radarsCount radar connection${if (radarsCount > 1) "s" else ""} in use. Phones manage about 4–7 at once. Door, motion and climate sensors only broadcast, so they don't use one.")
            }
        }
    }
}

@Composable
private fun RadarCard(s: SensorInfo, st: SensorState?, onClick: () -> Unit) {
    val zone = st?.zone ?: Zone.NONE
    val (bg, border, txt) = zoneColors(zone.name)
    Panel(Modifier.clickable(onClick = onClick), border = if (st?.online == true) border else FarStroke, borderWidth = if (zone == Zone.RED || zone == Zone.ROSE) 2.dp else 1.dp, background = bg) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(s.name, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text("LD2410C" + if (s.room.isNotBlank()) " · ${s.room}" else "", fontSize = 12.sp, color = Muted)
            }
            if (st?.online == true && st.distanceCm != null) {
                Column(horizontalAlignment = Alignment.End) {
                    Text("%.2f m".format(st.distanceCm / 100f), fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Text(zoneLabel(zone), fontSize = 11.sp, fontWeight = FontWeight.Bold, color = txt)
                }
            } else {
                Text(st?.text ?: "Offline", fontSize = 12.sp, color = Muted)
            }
        }
    }
}

// ======================================================================
// Add a sensor
// ======================================================================

@Composable
fun AddSensorScreen(vm: RadarEngine, nav: Nav) {
    var type by rememberSaveable { mutableStateOf(SensorType.RADAR) }
    var address by rememberSaveable { mutableStateOf<String?>(null) }
    var name by rememberSaveable { mutableStateOf("") }
    var room by rememberSaveable { mutableStateOf("") }
    val found by vm.scanner.found.collectAsState()
    val scanning by vm.scanner.scanning.collectAsState()
    val sensors by vm.sensors.collectAsState()
    var showAll by rememberSaveable { mutableStateOf(false) }

    DisposableEffect(Unit) { onDispose { vm.scanner.stopDiscovery() } }
    val pickCtx = androidx.compose.ui.platform.LocalContext.current
    // Android's own device picker: works even when an app's own scan finds nothing
    val pickLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartIntentSenderForResult(),
    ) { res ->
        if (res.resultCode != android.app.Activity.RESULT_OK) return@rememberLauncherForActivityResult
        @Suppress("DEPRECATION")
        val dev = when (val x = res.data?.getParcelableExtra<android.os.Parcelable>(android.companion.CompanionDeviceManager.EXTRA_DEVICE)) {
            is android.bluetooth.le.ScanResult -> x.device
            is android.bluetooth.BluetoothDevice -> x
            else -> null
        }
        if (dev != null) {
            val n = try { dev.name } catch (_: SecurityException) { null }
            android.util.Log.i("HLKRadar", "picker chose ${dev.address} $n")
            vm.scanner.addFound(dev.address, n, 0)
            address = dev.address
            if (name.isBlank()) name = "Radar ${dev.address.takeLast(5).replace(":", "")}"
        }
    }
    fun openPicker() {
        try {
            val cdm = pickCtx.getSystemService(android.companion.CompanionDeviceManager::class.java)
            if (cdm == null) {
                android.widget.Toast.makeText(pickCtx, "This phone has no device picker", android.widget.Toast.LENGTH_LONG).show()
                return
            }
            val req = android.companion.AssociationRequest.Builder()
                .addDeviceFilter(android.companion.BluetoothLeDeviceFilter.Builder().build())
                .setSingleDevice(false)
                .build()
            cdm.associate(req, object : android.companion.CompanionDeviceManager.Callback() {
                @Deprecated("old API")
                override fun onDeviceFound(chooserLauncher: android.content.IntentSender) {
                    pickLauncher.launch(androidx.activity.result.IntentSenderRequest.Builder(chooserLauncher).build())
                }
                override fun onFailure(error: CharSequence?) {
                    android.util.Log.i("HLKRadar", "picker failed: $error")
                    android.widget.Toast.makeText(pickCtx, "Picker: ${error ?: "no devices found"}", android.widget.Toast.LENGTH_LONG).show()
                }
            }, null)
        } catch (e: Exception) {
            android.util.Log.i("HLKRadar", "picker error: $e")
            android.widget.Toast.makeText(pickCtx, "Could not open the picker: ${e.message}", android.widget.Toast.LENGTH_LONG).show()
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Header("Add a sensor", "Step 1: choose the type", onBack = { nav.back() })
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SensorType.entries.chunked(2).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    row.forEach { t ->
                        val sel = t == type
                        Column(
                            Modifier.weight(1f).height(80.dp).clip(RoundedCornerShape(12.dp)).background(Color.White)
                                .border(if (sel) 2.dp else 1.dp, if (sel) Ink else Line, RoundedCornerShape(12.dp))
                                .clickable {
                                    type = t
                                    address = null
                                }.padding(12.dp),
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Text(t.label, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                            Text(t.hint, fontSize = 11.sp, color = Muted)
                        }
                    }
                }
            }

            if (type != SensorType.CAMERA) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SectionLabel("Step 2: found nearby")
                    Box(Modifier.weight(1f))
                    if (scanning) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Ink)
                }
                SecondaryButton(if (scanning) "Scanning…" else "Scan for ${type.label.lowercase()}") { vm.scanner.startDiscovery() }
                if (type == SensorType.RADAR) {
                    SecondaryButton("Pick from phone's Bluetooth list") { vm.scanner.stopDiscovery(); openPicker() }
                    Hint("Not found by Scan? This opens Android's own device list – choose HLK-LD2410_xxxx there.")
                }
                val seenCount by vm.scanner.seenCount.collectAsState()
                val ctx = androidx.compose.ui.platform.LocalContext.current
                if (vm.scanner.locationNeededAndOff()) {
                    Panel(border = Red) {
                        Text("Location is off", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Red)
                        Hint("On Android 11 and older, phones can't find Bluetooth devices unless Location (GPS) is on.")
                        SecondaryButton("Open Location settings") {
                            try { ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS)) } catch (_: Exception) {}
                        }
                    }
                }
                if (!scanning && seenCount > 0) Hint("The scan saw $seenCount Bluetooth devices." + if (type == SensorType.RADAR && found.none { it.isRadar }) " No radar among them – tick \"Show all\" below, or enter the radar's address by hand." else "")
                val list = found.filter { f ->
                    when (type) {
                        SensorType.RADAR -> f.isRadar || showAll
                        else -> f.bthome != null || showAll
                    }
                }
                if (list.isEmpty()) {
                    Hint(
                        if (type == SensorType.RADAR) "Make sure the radar is powered. It appears as HLK-LD2410_xxxx."
                        else "Press the button on the sensor (or open/close it) so it sends a signal. Sensors must use the BTHome format, without encryption.",
                    )
                } else {
                    Panel {
                        list.take(20).forEach { f ->
                            val added = sensors.any { it.address == f.address }
                            val sel = address == f.address
                            Row(
                                Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(RoundedCornerShape(8.dp))
                                    .background(if (sel) Color(0xFFF4F4F5) else Color.White)
                                    .clickable(enabled = !added) {
                                        address = f.address
                                        if (name.isBlank()) name = if (f.isRadar) "Radar ${f.name.takeLast(4)}" else f.name
                                    }.padding(horizontal = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(f.name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                    val extra = f.bthome?.let { r ->
                                        listOfNotNull(
                                            r.temperature?.let { "%.1f °C".format(it) }, r.humidity?.let { "%.0f%%".format(it) },
                                            r.open?.let { if (it) "open" else "closed" }, r.motion?.let { if (it) "motion" else "no motion" },
                                            r.battery?.let { "battery $it%" }, if (r.encrypted) "encrypted (not supported)" else null,
                                        ).joinToString(" · ")
                                    } ?: f.address
                                    Text("${f.rssi} dBm · $extra", fontSize = 12.sp, color = Muted)
                                }
                                Text(if (added) "✓ Added" else if (sel) "Selected" else "Choose", fontSize = 12.sp, color = if (added) Green else Ink)
                            }
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.material3.Checkbox(checked = showAll, onCheckedChange = { showAll = it })
                    Hint("Show all Bluetooth devices")
                }
                if (type == SensorType.RADAR) {
                    var manual by rememberSaveable { mutableStateOf("") }
                    val clean = manual.uppercase().replace("-", ":").trim()
                    val valid = Regex("^([0-9A-F]{2}:){5}[0-9A-F]{2}$").matches(clean)
                    Panel {
                        Text("Or enter the radar's address", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Hint("Like 1A:2B:3C:4D:5E:6F. You can see it in the HLKRadar app, or in this app on your other phone (Sensors → radar → settings).")
                        TextFieldRow("Address (MAC)", manual) { manual = it.take(17) }
                        SecondaryButton(if (valid) "Use this address" else "Type a full address") {
                            if (valid) {
                                address = clean
                                if (name.isBlank()) name = "Radar ${clean.takeLast(5).replace(":", "")}"
                            }
                        }
                    }
                }
            } else {
                Hint("Uses this phone's camera to watch for movement. You'll set the detection areas next.")
            }

            Panel(border = Ink, borderWidth = 2.dp) {
                Text("Step 3: name and place it", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                TextFieldRow("Name", name) { name = it.take(24) }
                TextFieldRow("Room", room) { room = it.take(20) }
                PrimaryButton("Save sensor", enabled = (type == SensorType.CAMERA || address != null) && name.isNotBlank()) {
                    val info = SensorInfo(
                        id = vm.newSensorId(), type = type, name = name.trim(), room = room.trim(), address = address,
                        treatAs = if (type == SensorType.CLIMATE) 0 else 2,
                    )
                    vm.addSensor(info)
                    nav.back()
                    if (type == SensorType.CAMERA) nav.go("motion")
                }
            }
        }
    }
}

// ======================================================================
// One sensor's settings
// ======================================================================

@Composable
fun SensorSettingsScreen(vm: RadarEngine, nav: Nav, id: String) {
    val sensors by vm.sensors.collectAsState()
    val states by vm.states.collectAsState()
    val s = sensors.find { it.id == id } ?: return Text("Sensor removed", Modifier.padding(20.dp))
    val st = states[id] ?: SensorState()
    var name by remember(id) { mutableStateOf(s.name) }
    var room by remember(id) { mutableStateOf(s.room) }
    var confirmRemove by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Header(s.name, s.type.label + (st.battery?.let { " · battery $it%" } ?: ""), onBack = { nav.back() })
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val (bg, border, txt) = zoneColors(st.zone.name)
            Panel(border = border, borderWidth = 2.dp, background = bg) {
                Text("NOW", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = txt)
                Text(st.text.ifBlank { "—" }, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                if (!st.online) Hint("Not receiving this sensor")
            }

            Panel {
                TextFieldRow("Name", name) { name = it.take(24) }
                TextFieldRow("Room", room) { room = it.take(20) }
                if (name != s.name || room != s.room) {
                    PrimaryButton("Save") { vm.updateSensor(s.copy(name = name.trim().ifBlank { s.name }, room = room.trim())) }
                }
            }

            if (s.type != SensorType.RADAR && s.type != SensorType.CLIMATE) {
                SectionLabel(if (s.type == SensorType.CAMERA) "When motion is seen in the detection area, treat it as" else "When it triggers, treat it as")
                ToneChips(listOf("Info only", "Rose", "Red"), s.treatAs) { vm.updateSensor(s.copy(treatAs = it)) }
            }

            Panel {
                SwitchRow("Beep on this phone", s.beep, { vm.updateSensor(s.copy(beep = it)) })
                SwitchRow("Record in History", s.record, { vm.updateSensor(s.copy(record = it)) })
                SwitchRow("Send to Phone B", s.sendToRemote, { vm.updateSensor(s.copy(sendToRemote = it)) })
                SwitchRow("Take photos when red", s.photoOnTrigger, { vm.updateSensor(s.copy(photoOnTrigger = it)) })
            }

            when (s.type) {
                SensorType.RADAR -> Panel {
                    NavRow("Live radar view") { nav.go("radar:${s.id}") }
                    NavRow("Password & Bluetooth") { nav.go("security:${s.id}") }
                    Hint("Zone distances and beep sounds are in the Alerts tab.")
                }
                SensorType.CAMERA -> Panel { NavRow("Detection areas & sensitivity") { nav.go("motion") } }
                else -> Hint("Address ${s.address ?: "—"}")
            }

            OutlinedButton(onClick = { confirmRemove = true }, modifier = Modifier.fillMaxWidth().height(48.dp)) { Text("Remove sensor", color = RedText) }
        }
    }

    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            containerColor = Color.White,
            title = { Text("Remove ${s.name}?") },
            text = { Text("Its history stays in the log. Rules that use it stop working.") },
            confirmButton = {
                Button(onClick = {
                    confirmRemove = false
                    vm.removeSensor(s.id)
                    nav.back()
                }) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("Cancel", color = Ink) } },
        )
    }
}

// ======================================================================
// One radar, live
// ======================================================================

@Composable
fun RadarDetailScreen(vm: RadarEngine, nav: Nav, id: String) {
    val radars by vm.radars.collectAsState()
    val sensors by vm.sensors.collectAsState()
    val r = radars[id]
    val s = sensors.find { it.id == id }
    if (r == null || s == null) {
        Text("Radar removed", Modifier.padding(20.dp))
        return
    }
    val conn by r.connection.collectAsState()
    val report by r.report.collectAsState()
    val maxM by r.maxDistanceM.collectAsState()
    val own by vm.ownAlerts.collectAsState()
    val shared by vm.sharedAlerts.collectAsState()
    val alerts = own[id] ?: shared
    val key = if (own.containsKey(id)) id else null
    val states by vm.states.collectAsState()
    val zone = states[id]?.zone ?: Zone.NONE
    var pw by rememberSaveable { mutableStateOf("") }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Header(s.name, "LD2410C" + (if (s.room.isNotBlank()) " · ${s.room}" else "") + " · " + statusText(conn), onBack = { nav.back() })
        if (conn != RadarLink.Conn.CONNECTED) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when (conn) {
                    RadarLink.Conn.CONNECTING -> Panel {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp, color = Ink)
                            Text("Connecting to ${s.name}…", fontSize = 15.sp)
                        }
                        SecondaryButton("Cancel") { r.disconnect() }
                    }
                    RadarLink.Conn.AUTH_FAILED -> Panel(border = Red, borderWidth = 2.dp) {
                        Text("Bluetooth password needed", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        Hint("Enter the radar's 6-character password. Factory default is ${Ld2410.DEFAULT_PASSWORD}.")
                        PasswordField("Password", pw) { pw = it }
                        PrimaryButton("Connect") { r.tryPassword(pw) }
                    }
                    else -> Panel {
                        Text("Not connected", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        Hint("Make sure the radar has power and is near this phone.")
                        PrimaryButton("Connect") { r.connect() }
                    }
                }
            }
        } else {
            val ev by r.energyVersion.collectAsState()
            val zoom = rememberChartZoom(id)
            Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                // small radar + small zone tag
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(Modifier.width(168.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        RadarArc(report, alerts, maxM, vm, Modifier.width(168.dp).height(90.dp))
                        SmallLegend(alerts, max(maxM, alerts.roseMaxM + 0.25f))
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        ZoneTag(report, zone, alerts, vm)
                        Text(report?.stateText ?: "Waiting for data", fontSize = 12.sp, color = Muted)
                    }
                }
                // big energy numbers
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    EnergyTile("MOVING\nENERGY", report?.movingEnergy, EnergyMoving, Color(0xFF1E40AF), Modifier.weight(1f))
                    EnergyTile("STILL\nENERGY", report?.stillEnergy, EnergyStill, Color(0xFF9A3412), Modifier.weight(1f))
                }
                StatsRow(report)
                // live energy graph
                Panel {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Energy · last 60 s", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        Text("Full graph ›", fontSize = 13.sp, color = Ink, modifier = Modifier.clickable { nav.go("energy:$id") })
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("━ moving", fontSize = 11.sp, color = EnergyMoving)
                        Text("┅ still", fontSize = 11.sp, color = EnergyStill)
                    }
                    val now = System.currentTimeMillis()
                    val samples = remember(ev) { r.energySince(60_000L) }
                    EnergyChart(samples, now - 60_000L, now, zoom, 200.dp)
                    ZoomBar(zoom)
                }
                Panel {
                    SwitchRow("Beep in range (rose)", alerts.roseEnabled, { vm.updateAlerts(key, alerts.copy(roseEnabled = it)) }, RoseFill to Rose)
                    SwitchRow("Beep very near (red)", alerts.redEnabled, { vm.updateAlerts(key, alerts.copy(redEnabled = it)) }, RedFill to Red)
                }
                SecondaryButton("Disconnect") { r.disconnect() }
            }
        }
    }
}

@Composable
private fun EnergyTile(label: String, value: Int?, border: Color, labelColor: Color, modifier: Modifier) {
    Row(
        modifier.clip(RoundedCornerShape(12.dp)).background(Color.White).border(2.dp, border, RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = labelColor, lineHeight = 14.sp, modifier = Modifier.weight(1f))
        Text(value?.toString() ?: "—", fontSize = 40.sp, fontWeight = FontWeight.Bold, color = Ink)
    }
}

@Composable
private fun ZoneTag(report: RadarReport?, zone: Zone, a: AlertSettings, vm: RadarEngine) {
    val beeping = a.master && ((zone == Zone.RED && a.redEnabled) || (zone == Zone.ROSE && a.roseEnabled))
    val (bg, border, text) = zoneColors(zone.name)
    val dist = if (report != null && report.state != 0) "%.2f m".format(vm.targetCm(report, a) / 100f) else "—"
    Row(
        Modifier.clip(RoundedCornerShape(8.dp)).background(bg).border(1.dp, if (zone == Zone.FAR) FarStroke else border, RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(zoneLabel(zone) + if (beeping) " · BEEPING" else "", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = text)
        Text(dist, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Ink)
    }
}

@Composable
private fun SmallLegend(a: AlertSettings, range: Float) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        listOf(Triple("%.0f m".format(range), FarFill, FarStroke), Triple("%.1f m".format(a.roseMaxM), RoseFill, Rose), Triple("%.2f".format(a.redMaxM), RedFill, Red)).forEach { (l, f, st) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).background(f).border(1.dp, st))
                Text(" $l", fontSize = 10.sp, color = Muted)
            }
        }
    }
}

// ======================================================================
// Full energy graph for one radar
// ======================================================================

@Composable
fun EnergyScreen(vm: RadarEngine, nav: Nav, id: String) {
    val radars by vm.radars.collectAsState()
    val sensors by vm.sensors.collectAsState()
    val r = radars[id]
    val s = sensors.find { it.id == id }
    if (r == null || s == null) {
        Text("Radar removed", Modifier.padding(20.dp))
        return
    }
    val report by r.report.collectAsState()
    val ev by r.energyVersion.collectAsState()
    val gates by r.gates.collectAsState()
    val movThr by r.movingThresholds.collectAsState()
    val stillThr by r.stillThresholds.collectAsState()
    var view by rememberSaveable { mutableStateOf(0) }
    var period by rememberSaveable { mutableStateOf(0) }
    val periods = listOf(60_000L, 600_000L, 3_600_000L, 86_400_000L)
    val zoom = rememberChartZoom(period)
    val gateZoom = rememberChartZoom(id)
    var dbSamples by remember { mutableStateOf<List<EnergySample>>(emptyList()) }

    DisposableEffect(view) {
        if (view == 1) r.useEngineering(true)
        onDispose { if (view == 1) r.useEngineering(false) }
    }
    androidx.compose.runtime.LaunchedEffect(period, zoom.zoom > 2f) {
        if (period == 3) {
            while (true) {
                dbSamples = vm.loadEnergy(periods[3], id, (300 * zoom.zoom).toInt().coerceAtMost(4000))
                kotlinx.coroutines.delay(30_000)
            }
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Header("Energy · ${s.name}", "Signal strength 0–100 from the HLK-LD2410C", onBack = { nav.back() })
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                EnergyTile("MOVING\nENERGY", report?.movingEnergy, EnergyMoving, Color(0xFF1E40AF), Modifier.weight(1f))
                EnergyTile("STILL\nENERGY", report?.stillEnergy, EnergyStill, Color(0xFF9A3412), Modifier.weight(1f))
            }
            ToneChips(listOf("Over time", "Per distance gate"), view) { view = it }
            if (view == 0) {
                ToneChips(listOf("Live 1 min", "10 min", "1 h", "24 h"), period) { period = it }
                Panel {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("Energy over time", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        Text("━ moving", fontSize = 11.sp, color = EnergyMoving)
                        Text("┅ still", fontSize = 11.sp, color = EnergyStill)
                    }
                    val now = System.currentTimeMillis()
                    val samples = if (period == 3) dbSamples else remember(ev, period) { r.energySince(periods[period]) }
                    EnergyChart(samples, now - periods[period], now, zoom, 260.dp)
                    OverviewStrip(zoom, "Whole period · drag the box")
                    ZoomBar(zoom)
                    Hint(if (period == 3) "24 h comes from History (recorded every 5 s while recording is on)." else "Tap the graph to read the values at a moment.")
                }
            } else {
                Panel {
                    Text("Energy per distance gate (0.75 m each)", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("■ moving", fontSize = 11.sp, color = EnergyMoving)
                        Text("■ still", fontSize = 11.sp, color = EnergyStill)
                        Text("┅ trigger threshold", fontSize = 11.sp, color = Ink)
                    }
                    GateBars(gates?.first, gates?.second, movThr, stillThr, gateZoom, 220.dp)
                    ZoomBar(gateZoom)
                    Hint("Gate energies need the radar's engineering mode. It is on while this view is open and turns off when you leave.")
                }
            }
        }
    }
}

fun statusText(c: RadarLink.Conn) = when (c) {
    RadarLink.Conn.CONNECTED -> "Connected"
    RadarLink.Conn.CONNECTING -> "Connecting…"
    RadarLink.Conn.AUTH_FAILED -> "Password needed"
    RadarLink.Conn.DISCONNECTED -> "Not connected"
}

@Composable
private fun RadarArc(report: RadarReport?, a: AlertSettings, maxM: Float, vm: RadarEngine, modifier: Modifier) {
    val range = max(maxM, a.roseMaxM + 0.25f)
    Canvas(modifier) {
        val r = min(size.width / 2f, size.height)
        val c = Offset(size.width / 2f, size.height)
        val paint = android.graphics.Paint().apply {
            textSize = 11.sp.toPx()
            isAntiAlias = true
        }

        fun DrawScope.zoneArc(m: Float, fill: Color, stroke: Color, label: String) {
            val rr = r * (m / range).coerceIn(0f, 1f)
            val tl = Offset(c.x - rr, c.y - rr)
            val sz = Size(rr * 2, rr * 2)
            drawArc(fill, 180f, 180f, true, tl, sz)
            drawArc(stroke, 180f, 180f, true, tl, sz, style = Stroke(2f))
            if (label.isNotEmpty()) {
                paint.color = stroke.toArgb()
                val tw = paint.measureText(label)
                drawContext.canvas.nativeCanvas.drawText(label, c.x + rr - tw - 6f, c.y - 6f, paint)
            }
        }

        zoneArc(range, FarFill, FarStroke, "")
        zoneArc(a.roseMaxM, RoseFill, Rose, "")
        zoneArc(a.redMaxM, RedFill, Red, "")
        drawLine(FarStroke, c, Offset(c.x, c.y - r), strokeWidth = 2f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 10f)))
        if (report != null && report.state != 0) {
            val y = c.y - r * (vm.targetCm(report, a) / 100f / range).coerceIn(0f, 1f)
            drawCircle(Ink, 5.dp.toPx(), Offset(c.x, y))
            drawCircle(Ink, 9.dp.toPx(), Offset(c.x, y), style = Stroke(1.dp.toPx()))
        }
        drawRect(Ink, Offset(c.x - 9.dp.toPx(), c.y - 5.dp.toPx()), Size(18.dp.toPx(), 5.dp.toPx()))
    }
}

@Composable
private fun StatsRow(r: RadarReport?) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("Moving" to r?.movingCm, "Still" to r?.stillCm, "Detect" to r?.detectCm).forEach { (label, cm) ->
            Panel(Modifier.weight(1f)) {
                Text(label, fontSize = 11.sp, color = Muted)
                Text(if (cm == null) "—" else "%.2f m".format(cm / 100f), fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

// ======================================================================
// Video view (camera preview, live view)
// ======================================================================

@Composable
fun VideoView(track: VideoTrack?, mirror: Boolean, modifier: Modifier, fill: Boolean = false) {
    val renderer = remember { mutableStateOf<SurfaceViewRenderer?>(null) }
    AndroidView(
        factory = { ctx ->
            WebRtcEnv.init(ctx)
            SurfaceViewRenderer(ctx).apply {
                init(WebRtcEnv.egl.eglBaseContext, null)
                setScalingType(if (fill) RendererCommon.ScalingType.SCALE_ASPECT_FILL else RendererCommon.ScalingType.SCALE_ASPECT_FIT)
                setEnableHardwareScaler(true)
                renderer.value = this
            }
        },
        update = { it.setMirror(mirror) },
        modifier = modifier,
    )
    DisposableEffect(track, renderer.value) {
        val r = renderer.value
        if (track != null && r != null) {
            try {
                track.addSink(r)
            } catch (_: Exception) {
            }
        }
        onDispose {
            if (track != null && r != null) {
                try {
                    track.removeSink(r)
                } catch (_: Exception) {
                }
            }
        }
    }
    DisposableEffect(Unit) {
        onDispose { renderer.value?.release() }
    }
}

// ======================================================================
// Camera motion setup
// ======================================================================

@Composable
fun MotionScreen(vm: RadarEngine, nav: Nav) {
    val m by vm.motionSettings.collectAsState()
    val level by vm.motionLevel.collectAsState()
    val sensors by vm.sensors.collectAsState()
    val hasCameraSensor = sensors.any { it.type == SensorType.CAMERA }
    var track by remember { mutableStateOf<VideoTrack?>(null) }
    val latest by rememberUpdatedState(m)

    DisposableEffect(m.frontCamera) {
        track = vm.camera.acquire("preview", preferFront = m.frontCamera)
        onDispose {
            track = null
            vm.camera.release("preview")
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Header("Camera motion", "Use the app without an HLK radar", onBack = { nav.back() })
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (!vm.camera.hasPermission()) {
                Panel(border = Red) { Text("Allow the camera permission in Android settings to use camera motion.", fontSize = 14.sp) }
            }
            Box(Modifier.fillMaxWidth().aspectRatio(9f / 16f).clip(RoundedCornerShape(12.dp)).background(Color(0xFF3F3F46))) {
                VideoView(track, mirror = m.frontCamera, modifier = Modifier.fillMaxSize())
                Canvas(
                    Modifier.fillMaxSize().pointerInput(Unit) {
                        var target = 0 // 1 move area, 2 resize area, 3 move red, 4 resize red
                        detectDragGestures(
                            onDragStart = { p ->
                                val u = p.x / size.width
                                val v = p.y / size.height
                                val s = latest
                                target = when {
                                    abs(u - s.redR) < 0.08f && abs(v - s.redB) < 0.06f -> 4
                                    u in s.redL..s.redR && v in s.redT..s.redB -> 3
                                    abs(u - s.areaR) < 0.08f && abs(v - s.areaB) < 0.06f -> 2
                                    u in s.areaL..s.areaR && v in s.areaT..s.areaB -> 1
                                    else -> 0
                                }
                            },
                            onDrag = { change, d ->
                                change.consume()
                                val du = d.x / size.width
                                val dv = d.y / size.height
                                val s = latest
                                fun cl(x: Float) = x.coerceIn(0f, 1f)
                                val n = when (target) {
                                    1 -> {
                                        val mu = du.coerceIn(-s.areaL, 1f - s.areaR)
                                        val mv = dv.coerceIn(-s.areaT, 1f - s.areaB)
                                        s.copy(areaL = s.areaL + mu, areaR = s.areaR + mu, areaT = s.areaT + mv, areaB = s.areaB + mv)
                                    }
                                    2 -> s.copy(areaR = cl(max(s.areaL + 0.1f, s.areaR + du)), areaB = cl(max(s.areaT + 0.1f, s.areaB + dv)))
                                    3 -> {
                                        val mu = du.coerceIn(-s.redL, 1f - s.redR)
                                        val mv = dv.coerceIn(-s.redT, 1f - s.redB)
                                        s.copy(redL = s.redL + mu, redR = s.redR + mu, redT = s.redT + mv, redB = s.redB + mv)
                                    }
                                    4 -> s.copy(redR = cl(max(s.redL + 0.08f, s.redR + du)), redB = cl(max(s.redT + 0.08f, s.redB + dv)))
                                    else -> s
                                }
                                if (n != s) vm.updateMotion(n)
                            },
                        )
                    },
                ) {
                    val w = size.width
                    val h = size.height
                    drawRect(Color.White, Offset(m.areaL * w, m.areaT * h), Size((m.areaR - m.areaL) * w, (m.areaB - m.areaT) * h),
                        style = Stroke(2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 10f))))
                    drawCircle(Color.White, 8.dp.toPx(), Offset(m.areaR * w, m.areaB * h))
                    drawRect(Red.copy(alpha = 0.3f), Offset(m.redL * w, m.redT * h), Size((m.redR - m.redL) * w, (m.redB - m.redT) * h))
                    drawRect(Red, Offset(m.redL * w, m.redT * h), Size((m.redR - m.redL) * w, (m.redB - m.redT) * h), style = Stroke(2.dp.toPx()))
                    drawCircle(Red, 8.dp.toPx(), Offset(m.redR * w, m.redB * h))
                }
                Text(
                    "Motion %.0f%% · red %.0f%%".format(level.first * 100, level.second * 100),
                    color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.TopEnd).padding(8.dp).background(if (level.second > 0.04f) Red else Color(0xAA18181B), RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
            Hint("Drag a box to move it; drag its round corner to resize. Movement in the dashed area counts as in range (rose); in the red box as very near (red).")
            Panel {
                Text("Sensitivity: ${when { m.sensitivity < 35 -> "low"; m.sensitivity < 70 -> "medium"; else -> "high" }}", fontSize = 13.sp)
                Slider(value = m.sensitivity.toFloat(), onValueChange = { vm.updateMotion(m.copy(sensitivity = it.toInt())) }, valueRange = 0f..100f)
                SwitchRow("Ignore small movement (pets, curtains)", m.ignoreSmall, { vm.updateMotion(m.copy(ignoreSmall = it)) })
                SwitchRow("Use the front camera", m.frontCamera, { vm.updateMotion(m.copy(frontCamera = it)) })
            }
            if (!hasCameraSensor) {
                PrimaryButton("Add camera motion as a sensor") {
                    vm.addSensor(SensorInfo(id = vm.newSensorId(), type = SensorType.CAMERA, name = "Camera motion", treatAs = 1))
                }
            }
        }
    }
}

// ======================================================================
// Rules
// ======================================================================

@Composable
fun RulesScreen(vm: RadarEngine, nav: Nav) {
    val rules by vm.rules.collectAsState()
    val sensors by vm.sensors.collectAsState()
    var editing by remember { mutableStateOf<Rule?>(null) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Header("Rules", "Combine sensors: when this happens, do that", onBack = { nav.back() })
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (sensors.isEmpty()) Hint("Add a sensor first.")
            rules.forEach { r ->
                Panel(Modifier.clickable { editing = r }, border = if (r.enabled) Ink else Line, borderWidth = if (r.enabled) 2.dp else 1.dp) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(r.name, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        Switch(checked = r.enabled, onCheckedChange = { vm.saveRule(r.copy(enabled = it)) }, colors = SwitchDefaults.colors(checkedTrackColor = Ink))
                    }
                    Text("When " + describe(r.first, sensors), fontSize = 13.sp)
                    r.second?.let { Text("and " + describe(it, sensors) + " within ${r.withinSeconds} s", fontSize = 13.sp) }
                    if (r.timeEnabled) Text("Only ${hm(r.fromMin)}–${hm(r.toMin)}", fontSize = 13.sp)
                    Text("Then " + r.actions.joinToString(" · ") { it.label }, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            if (sensors.isNotEmpty()) {
                PrimaryButton("+ New rule") {
                    editing = Rule(id = "r" + System.currentTimeMillis().toString(36), name = "New rule",
                        first = Condition(sensors.first().id, statesFor(sensors.first().type).first().first))
                }
            }
        }
    }

    editing?.let { r ->
        RuleEditor(r, sensors, isNew = rules.none { it.id == r.id }, onSave = {
            vm.saveRule(it)
            editing = null
        }, onDelete = {
            vm.deleteRule(r.id)
            editing = null
        }, onCancel = { editing = null })
    }
}

@Composable
private fun ConditionEditor(c: Condition, sensors: List<SensorInfo>, onChange: (Condition) -> Unit) {
    val s = sensors.find { it.id == c.sensorId } ?: sensors.first()
    val states = statesFor(s.type)
    Picker("Sensor", s.name, sensors.map { it.id to it.name }) { id ->
        val ns = sensors.first { it.id == id }
        onChange(c.copy(sensorId = id, state = statesFor(ns.type).first().first))
    }
    Picker("State", states.find { it.first == c.state }?.second ?: states.first().second, states) { onChange(c.copy(state = it)) }
    if (c.state.startsWith("temp") || c.state.startsWith("hum")) {
        var txt by remember(c.state) { mutableStateOf(if (c.value == 0f) "" else c.value.toString()) }
        OutlinedTextField(
            value = txt,
            onValueChange = {
                txt = it
                it.replace(',', '.').toFloatOrNull()?.let { v -> onChange(c.copy(value = v)) }
            },
            label = { Text(if (c.state.startsWith("temp")) "°C" else "%") }, singleLine = true,
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.fillMaxWidth(),
        )
    }
    val fors = listOf(0, 5, 10, 30, 60)
    Text("For at least", fontSize = 12.sp, color = Muted)
    ToneChips(fors.map { if (it == 0) "Instantly" else "$it s" }, fors.indexOf(c.forSeconds).coerceAtLeast(0)) { onChange(c.copy(forSeconds = fors[it])) }
}

@Composable
private fun RuleEditor(start: Rule, sensors: List<SensorInfo>, isNew: Boolean, onSave: (Rule) -> Unit, onDelete: () -> Unit, onCancel: () -> Unit) {
    var r by remember { mutableStateOf(start) }
    var pickFrom by remember { mutableStateOf(false) }
    var pickTo by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onCancel,
        containerColor = Color.White,
        title = { Text(if (isNew) "New rule" else "Edit rule") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                TextFieldRow("Rule name", r.name) { r = r.copy(name = it.take(30)) }
                SectionLabel("When")
                ConditionEditor(r.first, sensors) { r = r.copy(first = it) }
                SwitchRow("And another sensor", r.second != null, {
                    r = r.copy(second = if (it) Condition(sensors.last().id, statesFor(sensors.last().type).first().first) else null)
                })
                r.second?.let { c2 ->
                    ConditionEditor(c2, sensors) { r = r.copy(second = it) }
                    val within = listOf(10, 30, 60, 300)
                    Text("Both within", fontSize = 12.sp, color = Muted)
                    ToneChips(within.map { if (it < 60) "$it s" else "${it / 60} min" }, within.indexOf(r.withinSeconds).coerceAtLeast(0)) {
                        r = r.copy(withinSeconds = within[it])
                    }
                }
                SwitchRow("Only at certain times", r.timeEnabled, { r = r.copy(timeEnabled = it) })
                if (r.timeEnabled) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { pickFrom = true }, modifier = Modifier.weight(1f)) { Text("From ${hm(r.fromMin)}") }
                        OutlinedButton(onClick = { pickTo = true }, modifier = Modifier.weight(1f)) { Text("To ${hm(r.toMin)}") }
                    }
                }
                SectionLabel("Then")
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    RuleAction.entries.take(3).forEach { a ->
                        FilterChip(selected = a in r.actions, onClick = {
                            r = r.copy(actions = if (a in r.actions) r.actions - a else r.actions + a)
                        }, label = { Text(a.label, fontSize = 12.sp) })
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    RuleAction.entries.drop(3).forEach { a ->
                        FilterChip(selected = a in r.actions, onClick = {
                            r = r.copy(actions = if (a in r.actions) r.actions - a else r.actions + a)
                        }, label = { Text(a.label, fontSize = 12.sp) })
                    }
                }
                if (!isNew) TextButton(onClick = onDelete) { Text("Delete rule", color = RedText) }
            }
        },
        confirmButton = { Button(onClick = { onSave(r) }, enabled = r.actions.isNotEmpty()) { Text("Save") } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel", color = Ink) } },
    )
    if (pickFrom) TimeDialog("From", r.fromMin, { pickFrom = false }) { r = r.copy(fromMin = it); pickFrom = false }
    if (pickTo) TimeDialog("To", r.toMin, { pickTo = false }) { r = r.copy(toMin = it); pickTo = false }
}

