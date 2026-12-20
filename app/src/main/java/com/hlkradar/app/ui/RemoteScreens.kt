@file:OptIn(ExperimentalMaterial3Api::class)

package com.hlkradar.app.ui

import android.content.Intent
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.google.zxing.BarcodeFormat
import com.hlkradar.app.RadarEngine
import com.hlkradar.app.remote.MediaItem
import com.hlkradar.app.remote.Role
import com.journeyapps.barcodescanner.BarcodeEncoder
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ======================================================================
// Role
// ======================================================================

@Composable
fun RoleScreen(vm: RadarEngine, firstRun: Boolean, onDone: () -> Unit) {
    val s by vm.remote.settings.collectAsState()
    var role by remember { mutableStateOf(s.role) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("What is this phone for?", fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Hint("One app does every job. You can change this later in Device › Remote role.")
        RoleCard("PHONE A", "Station", "Stays at home with the sensors. Detects people, records, takes photos and video, and can sound the alarm.", role == Role.STATION) { role = Role.STATION }
        RoleCard("PHONE B", "Remote viewer", "Anywhere in the world. Watch live, talk, set off the alarm, get photos and videos.", role == Role.VIEWER) { role = Role.VIEWER }
        RoleCard("ONLY THIS PHONE", "No remote", "Use the sensors, beeps and history on this phone only.", role == Role.NONE) { role = Role.NONE }
        Hint("Sensors (HLK radars, Bluetooth sensors or this phone's camera) are added in the Sensors tab. The camera works as a motion sensor if you don't have a radar.")
        PrimaryButton(if (firstRun) "Continue" else "Save") {
            vm.remote.updateSettings(vm.remote.settings.value.copy(role = role))
            onDone()
        }
    }
}

@Composable
private fun RoleCard(tag: String, title: String, text: String, selected: Boolean, onClick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Color.White)
            .border(if (selected) 2.dp else 1.dp, if (selected) Ink else Line, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(tag, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Muted)
        Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Text(text, fontSize = 13.sp, color = Color(0xFF3F3F46))
    }
}

// ======================================================================
// Remote tab
// ======================================================================

@Composable
fun RemoteHome(vm: RadarEngine, nav: Nav) {
    val s by vm.remote.settings.collectAsState()
    when (s.role) {
        Role.STATION -> StationScreen(vm, nav)
        Role.VIEWER -> ViewerScreen(vm, nav)
        Role.NONE -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            Header("Remote", "Phone A ↔ Phone B over the internet")
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Panel {
                    Text("Remote is off on this phone", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Hint("Make this phone Phone A (station, at home with the sensors) or Phone B (viewer, anywhere).")
                    PrimaryButton("Choose") { nav.go("role") }
                }
            }
        }
    }
}

@Composable
private fun RelayStatus(vm: RadarEngine): String {
    val connected by vm.remote.relayConnected.collectAsState()
    val s by vm.remote.settings.collectAsState()
    val relay = when (s.relay) { 1 -> "Firebase"; 2 -> "own server"; else -> "free relay" }
    return if (connected) "● Online via $relay" else "○ Connecting to $relay…"
}

// ---------------------------------------------------------------- station

@Composable
private fun StationScreen(vm: RadarEngine, nav: Nav) {
    val s by vm.remote.settings.collectAsState()
    val links by vm.remote.links.collectAsState()
    val inCall by vm.remote.inCallWith.collectAsState()
    var pickFrom by remember { mutableStateOf(false) }
    var pickTo by remember { mutableStateOf(false) }
    fun upd(x: com.hlkradar.app.remote.RemoteSettings) = vm.remote.updateSettings(x)

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Header("Remote · Station settings", "This phone is Phone A · ${links.size} viewer${if (links.size == 1) "" else "s"} · ${RelayStatus(vm)}")
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            inCall?.let {
                Panel(border = Green, borderWidth = 2.dp) { Text("● $it is watching now", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Green) }
            }
            Panel { NavRow("Pair a new viewer (QR code)", "${links.size} paired") { nav.go("pair") } }

            SectionLabel("When Phone B connects")
            Panel(border = Ink, borderWidth = 2.dp) {
                SwitchRow("Auto-answer live view", s.autoAnswer, { upd(s.copy(autoAnswer = it)) }, bold = true)
                Hint("Off: the person near this phone must tap Accept.")
                SwitchRow("Allow remote alarm", s.allowAlarm, { upd(s.copy(allowAlarm = it)) }, bold = true)
                SwitchRow("Ask for PIN before camera & mic", s.requirePin, { upd(s.copy(requirePin = it)) }, bold = true)
                if (s.requirePin) PasswordField("4–8 digit PIN", s.pin, max = 8) { upd(s.copy(pin = it.filter { c -> c.isDigit() })) }
            }

            SectionLabel("When a red zone is triggered")
            Panel(border = Red, borderWidth = 2.dp) {
                SwitchRow("Take photos automatically (3)", s.autoPhotoRed, { upd(s.copy(autoPhotoRed = it)) }, bold = true)
                SwitchRow("Record a 15 s video clip automatically", s.autoVideoRed, { upd(s.copy(autoVideoRed = it)) }, bold = true)
                Hint("Saved on this phone and listed for Phone B. Phone B downloads alert photos automatically.")
            }

            SectionLabel("Recordings")
            Panel {
                SwitchRow("Keep videos & photos on this phone", s.keepOnA, { upd(s.copy(keepOnA = it)) })
                val days = listOf(1, 7, 30, 0)
                Text("Delete from this phone after", fontSize = 13.sp)
                ToneChips(listOf("1 day", "7 days", "30 days", "Never"), days.indexOf(s.deleteAfterDays).coerceAtLeast(0)) { upd(s.copy(deleteAfterDays = days[it])) }
                NavRow("Open photos & videos") { nav.go("media") }
            }

            SectionLabel("This phone")
            Panel {
                SwitchRow("Dedicated station mode", s.dedicated, { upd(s.copy(dedicated = it)) }, bold = true)
                Hint("Screen stays on while the app is open. Keep the phone on a charger, with the app open, for live view in the background.")
                SwitchRow("Privacy hours (camera & mic off)", s.privacyEnabled, { upd(s.copy(privacyEnabled = it)) })
                if (s.privacyEnabled) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { pickFrom = true }, modifier = Modifier.weight(1f)) { Text("From ${hm(s.privacyFrom)}") }
                        OutlinedButton(onClick = { pickTo = true }, modifier = Modifier.weight(1f)) { Text("To ${hm(s.privacyTo)}") }
                    }
                }
                NavRow("Connection (signalling, TURN, names)") { nav.go("remoteSettings") }
            }
        }
    }
    if (pickFrom) TimeDialog("Privacy from", s.privacyFrom, { pickFrom = false }) { upd(s.copy(privacyFrom = it)); pickFrom = false }
    if (pickTo) TimeDialog("Privacy until", s.privacyTo, { pickTo = false }) { upd(s.copy(privacyTo = it)); pickTo = false }
}

// ---------------------------------------------------------------- pairing

@Composable
fun PairScreen(vm: RadarEngine, nav: Nav) {
    val s by vm.remote.settings.collectAsState()
    val links by vm.remote.links.collectAsState()
    val code by vm.remote.pairCode.collectAsState()
    val expires by vm.remote.pairExpires.collectAsState()
    val pending by vm.remote.pendingLink.collectAsState()
    var typed by remember { mutableStateOf("") }
    val scan = rememberLauncherForActivityResult(ScanContract()) { result ->
        val text = result.contents ?: return@rememberLauncherForActivityResult
        if (!vm.remote.pairWithQr(text)) vm.toast("That's not an HLK Radar pairing code")
        else nav.back()
    }

    if (s.role == Role.STATION) {
        DisposableEffect(Unit) {
            vm.remote.startPairing()
            onDispose { vm.remote.stopPairing() }
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Header("Pair phones", if (s.role == Role.STATION) "Phone A shows this · Phone B scans it" else "Scan the code shown on Phone A", onBack = { nav.back() })
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            if (s.role == Role.STATION) {
                val qr by produceState<ImageBitmap?>(null, pending) {
                    value = withContext(Dispatchers.Default) {
                        vm.remote.qrText()?.let { runCatching { BarcodeEncoder().encodeBitmap(it, BarcodeFormat.QR_CODE, 600, 600).asImageBitmap() }.getOrNull() }
                    }
                }
                Box(Modifier.size(260.dp).clip(RoundedCornerShape(16.dp)).background(Color.White).border(1.dp, Line, RoundedCornerShape(16.dp)), contentAlignment = Alignment.Center) {
                    qr?.let { Image(it, "Pairing QR code", Modifier.size(230.dp)) } ?: CircularProgressIndicator(color = Ink)
                }
                Hint("or type this code on Phone B")
                Text(code?.let { it.substring(0, 3) + " " + it.substring(3) } ?: "—", fontSize = 32.sp, fontWeight = FontWeight.Bold, letterSpacing = 6.sp)
                var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
                LaunchedEffect(Unit) { while (true) { delay(1_000); now = System.currentTimeMillis() } }
                val left = ((expires - now) / 1000).coerceAtLeast(0)
                if (left > 0) Hint("Code expires in %d:%02d".format(left / 60, left % 60))
                else OutlinedButton(onClick = { vm.remote.startPairing() }) { Text("New code") }
                Hint("Both phones need internet. The QR code also tells Phone B which connection to use.")
            } else {
                PrimaryButton("Scan QR code on Phone A") {
                    scan.launch(ScanOptions().setPrompt("Scan the code on Phone A").setBeepEnabled(false).setOrientationLocked(false).setDesiredBarcodeFormats(ScanOptions.QR_CODE))
                }
                Hint("or type the 6-digit code")
                TextFieldRow("Code from Phone A", typed, KeyboardType.Number) { typed = it.filter { c -> c.isDigit() }.take(6) }
                SecondaryButton("Pair with code") { vm.remote.pairWithCode(typed) }
                Hint("With a code, Phone A must tap Allow. Codes only work with the free relay or the same connection settings on both phones.")
            }

            if (links.isNotEmpty()) {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SectionLabel(if (s.role == Role.STATION) "Paired viewers" else "Paired station")
                    Panel {
                        links.forEach { l ->
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(l.peerName.ifBlank { "Phone" }, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                    val seen = if (l.lastSeen == 0L) "Not seen yet" else if (System.currentTimeMillis() - l.lastSeen < 90_000) "● Online"
                                    else "Last seen " + SimpleDateFormat("d MMM HH:mm", Locale.getDefault()).format(Date(l.lastSeen))
                                    Text(seen, fontSize = 12.sp, color = if (seen.startsWith("●")) Green else Muted)
                                }
                                OutlinedButton(onClick = { vm.remote.unlink(l.id) }) { Text("Unlink", fontSize = 12.sp) }
                            }
                        }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- viewer home

@Composable
private fun ViewerScreen(vm: RadarEngine, nav: Nav) {
    val links by vm.remote.links.collectAsState()
    val st by vm.remote.stationStatus.collectAsState()
    val alerts by vm.remote.alertLog.collectAsState()
    val transfer by vm.remote.transfer.collectAsState()
    val s by vm.remote.settings.collectAsState()
    val link = links.firstOrNull()

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Header("Remote · ${st.name.ifBlank { link?.peerName ?: "Phone A" }}", (if (st.online) "● Phone A online" else "○ Phone A offline") + " · " + RelayStatus(vm))
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (link == null) {
                Panel(border = Ink, borderWidth = 2.dp) {
                    Text("Pair with Phone A first", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Hint("On Phone A open Remote › Pair a new viewer, then scan its QR code here.")
                    PrimaryButton("Pair") { nav.go("pair") }
                }
                return@Column
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatBox("Sensors", "${st.sensors.count { it.online }} of ${st.sensors.size}", Modifier.weight(1f))
                StatBox("Battery A", if (st.battery >= 0) "${st.battery}%" + if (st.charging) " ⚡" else "" else "—", Modifier.weight(1f))
                StatBox("Recording", if (st.recording) "● On" else "Off", Modifier.weight(1f))
            }
            val worst = st.sensors.filter { it.online }.maxByOrNull { when (it.zone) { "RED" -> 3; "ROSE" -> 2; "FAR" -> 1; else -> 0 } }
            if (worst != null) {
                val (bg, border, txt) = zoneColors(worst.zone)
                Panel(border = border, borderWidth = 2.dp, background = bg) {
                    Text("LIVE · ${worst.name.uppercase()} · ${when (worst.zone) { "RED" -> "VERY NEAR"; "ROSE" -> "IN RANGE"; "FAR" -> "FAR"; else -> "QUIET" }}",
                        fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = txt)
                    Text(if (worst.distanceCm >= 0) "%.2f m".format(worst.distanceCm / 100f) else worst.text, fontSize = 28.sp, fontWeight = FontWeight.Bold)
                    if (!st.online) Hint("Last update " + SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(st.received)))
                }
            }
            if (st.alarm) Panel(border = Red, borderWidth = 2.dp, background = RedBg) { Text("ALARM is sounding on Phone A", fontWeight = FontWeight.Bold, color = RedText) }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                BigButton("Alarm", Color(0xFFB91C1C), Color.White, Modifier.weight(1f)) { nav.go("alarm") }
                BigButton("Look", Ink, Color.White, Modifier.weight(1f)) { nav.go("live") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                BigButton("Talk", Color.White, Ink, Modifier.weight(1f)) { nav.go("live") }
                BigButton("Photo", Color.White, Ink, Modifier.weight(1f)) { vm.remote.startData("photo") }
            }
            OutlinedButton(
                onClick = {
                    vm.remote.startLive(recordRightAway = true)
                    nav.go("live")
                },
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) { Text("● Record video from Phone A", color = RedText, fontWeight = FontWeight.Bold) }
            Hint("Videos save to: " + listOfNotNull(if (s.saveOnB) "this phone ✓" else null, if (s.alsoSaveOnA) "Phone A ✓" else null).joinToString(" · ").ifBlank { "nowhere" })
            transfer?.let { Panel(border = Ink) { Text(it, fontSize = 14.sp) } }
            Panel { NavRow("Photos & videos") { nav.go("media") } }

            if (st.sensors.isNotEmpty()) {
                SectionLabel("Sensors at Phone A")
                Panel {
                    st.sensors.forEach { x ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(x.name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                            Text(if (!x.online) "offline" else x.text, fontSize = 13.sp, color = when (x.zone) { "RED" -> RedText; "ROSE" -> RoseText; else -> Muted })
                        }
                    }
                }
            }
            if (alerts.isNotEmpty()) {
                SectionLabel("Recent alerts")
                Panel {
                    val fmt = SimpleDateFormat("d MMM HH:mm:ss", Locale.getDefault())
                    alerts.take(15).forEach { a ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(10.dp).clip(CircleShape).background(if (a.zone == "RED") Red else if (a.zone == "ROSE") Rose else Muted))
                            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                                Text("${fmt.format(Date(a.ts))} · ${a.title}", fontSize = 13.sp)
                                Text(a.text + if (a.photos > 0) " · ${a.photos} photos" else "", fontSize = 12.sp, color = Muted)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatBox(label: String, value: String, modifier: Modifier) {
    Panel(modifier) {
        Text(label, fontSize = 11.sp, color = Muted)
        Text(value, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun BigButton(text: String, bg: Color, fg: Color, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier.height(88.dp).clip(RoundedCornerShape(14.dp)).background(bg).border(2.dp, if (bg == Color.White) Ink else bg, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Text(text, color = fg, fontSize = 17.sp, fontWeight = FontWeight.Bold) }
}

// ---------------------------------------------------------------- live view

@Composable
fun LiveViewScreen(vm: RadarEngine, nav: Nav) {
    val call by vm.remote.call.collectAsState()
    val s by vm.remote.settings.collectAsState()
    val transfer by vm.remote.transfer.collectAsState()

    LaunchedEffect(Unit) { if (!call.active) vm.remote.startLive() }
    DisposableEffect(Unit) { onDispose { if (vm.remote.call.value.purpose == "live") vm.remote.hangup() } }

    Box(Modifier.fillMaxSize().background(Color(0xFF09090B))) {
        VideoView(call.video, mirror = false, modifier = Modifier.fillMaxSize(), fill = true)
        if (call.video == null) {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (call.active) CircularProgressIndicator(color = Color.White)
                Text(call.state.ifBlank { "Starting…" }, color = Color.White, textAlign = TextAlign.Center, modifier = Modifier.padding(24.dp))
                if (!call.active) Button(onClick = { vm.remote.startLive() }) { Text("Try again") }
            }
        }
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.Top) {
            Column(Modifier.background(Color(0xB309090B), RoundedCornerShape(10.dp)).padding(horizontal = 12.dp, vertical = 8.dp)) {
                Text(vm.remote.stationStatus.value.name.ifBlank { "Phone A" }, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Text(call.state, color = Color(0xFFD4D4D8), fontSize = 12.sp)
            }
            Box(Modifier.weight(1f))
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (call.recording) Text("● REC", color = Color.White, fontWeight = FontWeight.Bold, modifier = Modifier.background(Red, RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 6.dp))
                call.liveSensors.filter { it.zone == "RED" || it.zone == "ROSE" }.take(2).forEach {
                    Text("${it.name} · ${it.text}", color = Color.White, fontSize = 12.sp, modifier = Modifier.background(Color(0xB309090B), RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 6.dp))
                }
            }
        }
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color(0xE609090B)).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            transfer?.let { Text(it, color = Color.White, fontSize = 13.sp) }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("Save to", color = Color.White, fontSize = 13.sp)
                CheckLabel("This phone", s.saveOnB) { vm.remote.updateSettings(s.copy(saveOnB = it)) }
                CheckLabel("Phone A", s.alsoSaveOnA) { vm.remote.updateSettings(s.copy(alsoSaveOnA = it)) }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                RoundButton("Flip") { vm.remote.switchCamera() }
                RoundButton("Photo") { vm.remote.requestPhotoInCall() }
                RoundButton(if (call.recording) "Stop rec" else "Record", if (call.recording) Red else Color(0xFF3F3F46)) { vm.remote.setRecording(!call.recording) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                if (s.talkMode == 0) {
                    Box(
                        Modifier.weight(1f).height(56.dp).clip(RoundedCornerShape(28.dp)).background(if (call.talking) Green else Color.White)
                            .pointerInput(Unit) {
                                detectTapGestures(onPress = {
                                    vm.remote.setTalking(true)
                                    tryAwaitRelease()
                                    vm.remote.setTalking(false)
                                })
                            },
                        contentAlignment = Alignment.Center,
                    ) { Text(if (call.talking) "Talking…" else "Hold to talk", color = if (call.talking) Color.White else Ink, fontWeight = FontWeight.Bold) }
                } else {
                    Button(
                        onClick = { vm.remote.setTalking(!call.talking) }, modifier = Modifier.weight(1f).height(56.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = if (call.talking) Green else Color.White, contentColor = if (call.talking) Color.White else Ink),
                    ) { Text(if (call.talking) "Mic on · tap to mute" else "Mic off · tap to talk", fontWeight = FontWeight.Bold) }
                }
                Box(Modifier.size(56.dp).clip(CircleShape).background(Red).clickable {
                    vm.remote.hangup()
                    nav.back()
                }, contentAlignment = Alignment.Center) { Text("✕", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold) }
            }
        }
    }
}

@Composable
private fun CheckLabel(text: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { onChange(!checked) }) {
        androidx.compose.material3.Checkbox(checked = checked, onCheckedChange = onChange)
        Text(text, color = Color.White, fontSize = 13.sp)
    }
}

@Composable
private fun RoundButton(text: String, bg: Color = Color(0xFF3F3F46), onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(56.dp).clip(CircleShape).background(bg).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
            Text(text.take(1), color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        }
        Text(text, color = Color.White, fontSize = 11.sp)
    }
}

// ---------------------------------------------------------------- alarm

@Composable
fun AlarmScreen(vm: RadarEngine, nav: Nav) {
    val st by vm.remote.stationStatus.collectAsState()
    var sound by rememberSaveable { mutableIntStateOf(0) }
    var msg by rememberSaveable { mutableStateOf("You are being monitored. Please leave.") }
    var flash by rememberSaveable { mutableStateOf(true) }
    var dur by rememberSaveable { mutableIntStateOf(1) }
    var slide by remember { mutableFloatStateOf(0f) }
    val durations = listOf(30, 60, 180, 0)

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Header("Alarm on Phone A", "Plays at full alarm volume, even in silent mode", onBack = { nav.back() })
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (st.alarm) Panel(border = Red, borderWidth = 2.dp, background = RedBg) { Text("ALARM is sounding now", fontWeight = FontWeight.Bold, color = RedText) }
            Panel(border = Ink, borderWidth = 2.dp) {
                Text("Sound", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                RadioOption(sound == 0, "Siren", "Rising and falling tone") { sound = 0 }
                RadioOption(sound == 1, "Alarm beeps", "Fast loud beeps") { sound = 1 }
                RadioOption(sound == 2, "Voice message", "Spoken on Phone A, repeated") { sound = 2 }
                if (sound == 2) TextFieldRow("Message", msg) { msg = it.take(120) }
            }
            Panel {
                SwitchRow("Flash screen & torch", flash, { flash = it })
                Text("Stop automatically after", fontSize = 13.sp)
                ToneChips(listOf("30 s", "1 min", "3 min", "Until stopped"), dur) { dur = it }
            }
            Box(Modifier.fillMaxWidth().height(64.dp).clip(RoundedCornerShape(32.dp)).background(Color(0xFFFEE2E2)).border(2.dp, Red, RoundedCornerShape(32.dp)), contentAlignment = Alignment.Center) {
                Text("Slide to sound alarm  →", color = RedText, fontWeight = FontWeight.Bold)
                Slider(
                    value = slide,
                    onValueChange = { slide = it },
                    onValueChangeFinished = {
                        if (slide > 0.92f) vm.remote.sendAlarm(true, sound, msg, flash, durations[dur])
                        slide = 0f
                    },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                )
            }
            OutlinedButton(onClick = { vm.remote.sendAlarm(false) }, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text("Stop alarm", fontWeight = FontWeight.Bold) }
            Hint("Phone A shows who started it. Phone A can turn off remote alarms in its settings.")
        }
    }
}

// ---------------------------------------------------------------- media

@Composable
fun MediaScreen(vm: RadarEngine, nav: Nav) {
    val items by vm.media.items.collectAsState()
    val remoteItems by vm.remote.remoteMedia.collectAsState()
    val s by vm.remote.settings.collectAsState()
    val transfer by vm.remote.transfer.collectAsState()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val context = LocalContext.current
    val kind = when (tab) { 1 -> "video"; 2 -> "photo"; else -> null }
    val shown = items.filter { kind == null || it.kind == kind }
    val fmt = SimpleDateFormat("d MMM HH:mm", Locale.getDefault())

    fun open(item: MediaItem) {
        try {
            val uri = FileProvider.getUriForFile(context, context.packageName + ".files", vm.media.file(item.name))
            context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, if (item.kind == "video") "video/mp4" else "image/jpeg").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (e: Exception) {
            vm.toast("No app to open it")
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Header("Photos & videos", "${items.size} on this phone · %.1f MB".format(items.sumOf { it.size } / 1_048_576f), onBack = { nav.back() })
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ToneChips(listOf("All", "Videos", "Photos"), tab) { tab = it }
            transfer?.let { Panel(border = Ink) { Text(it, fontSize = 14.sp) } }
            if (shown.isEmpty()) Hint("Nothing here yet.")
            else Panel {
                shown.take(80).forEach { item ->
                    Row(Modifier.fillMaxWidth().clickable { open(item) }, verticalAlignment = Alignment.CenterVertically) {
                        Thumb(vm, item)
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            Text("${if (item.kind == "video") "Video" else "Photo"} · ${fmt.format(Date(item.ts))}", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            Text(item.label, fontSize = 12.sp, color = Muted)
                            Text("Saved: this phone ✓" + if (item.onPhoneA) " · Phone A ✓" else "", fontSize = 11.sp, color = Muted)
                        }
                        Text("✕", color = Muted, modifier = Modifier.clickable { vm.media.remove(item.name) }.padding(8.dp))
                    }
                }
            }

            if (s.role == Role.VIEWER) {
                SectionLabel("On Phone A")
                SecondaryButton("Load list from Phone A") { vm.remote.startData("list") }
                if (remoteItems.isNotEmpty()) Panel {
                    remoteItems.filter { kind == null || it.kind == kind }.take(60).forEach { item ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("${if (item.kind == "video") "Video" else "Photo"} · ${fmt.format(Date(item.ts))}", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                Text(item.label + " · %.1f MB".format(item.size / 1_048_576f), fontSize = 12.sp, color = Muted)
                            }
                            if (item.onThisPhone) Text("✓ Here", fontSize = 12.sp, color = Green)
                            else OutlinedButton(onClick = { vm.remote.startData("get", item.name) }) { Text("Download", fontSize = 12.sp) }
                        }
                    }
                }
                SectionLabel("Where to save (this phone is B)")
                Panel(border = Ink, borderWidth = 2.dp) {
                    SwitchRow("Save on this phone (B)", s.saveOnB, { vm.remote.updateSettings(s.copy(saveOnB = it)) })
                    SwitchRow("Also save on Phone A", s.alsoSaveOnA, { vm.remote.updateSettings(s.copy(alsoSaveOnA = it)) })
                    SwitchRow("Download alert photos automatically", s.autoFetchPhotos, { vm.remote.updateSettings(s.copy(autoFetchPhotos = it)) })
                }
            }
            Hint("Also copied to the phone's gallery (Pictures and Movies › HLK Radar). Recordings have picture only, no sound.")
        }
    }
}

@Composable
private fun Thumb(vm: RadarEngine, item: MediaItem) {
    val bmp by produceState<ImageBitmap?>(null, item.name) {
        if (item.kind == "photo") value = withContext(Dispatchers.IO) {
            runCatching {
                val opts = BitmapFactory.Options().apply { inSampleSize = 8 }
                BitmapFactory.decodeFile(vm.media.file(item.name).path, opts)?.asImageBitmap()
            }.getOrNull()
        }
    }
    Box(Modifier.width(88.dp).height(60.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xFF52525B)), contentAlignment = Alignment.Center) {
        bmp?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        if (item.kind == "video") Text("▶", color = Color.White, fontSize = 18.sp)
    }
}

// ---------------------------------------------------------------- connection settings

@Composable
fun RemoteSettingsScreen(vm: RadarEngine, nav: Nav) {
    val saved by vm.remote.settings.collectAsState()
    var s by remember { mutableStateOf(saved) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Header("Connection", RelayStatus(vm), onBack = { nav.back() })
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Panel {
                TextFieldRow("This phone's name", s.deviceName) { s = s.copy(deviceName = it.take(30)) }
            }
            SectionLabel("Meeting point (signalling)")
            Panel {
                ToneChips(listOf("Free relay", "Firebase", "Own server"), s.relay) { s = s.copy(relay = it) }
                when (s.relay) {
                    0 -> {
                        TextFieldRow("ntfy server", s.ntfyUrl, KeyboardType.Uri) { s = s.copy(ntfyUrl = it.trim()) }
                        Hint("Free public ntfy.sh, no account. Messages are end-to-end encrypted. Fine for testing; rate-limited and without guarantees.")
                    }
                    1 -> {
                        TextFieldRow("Realtime Database URL", s.firebaseUrl, KeyboardType.Uri) { s = s.copy(firebaseUrl = it.trim()) }
                        Hint("e.g. https://your-project-default-rtdb.europe-west1.firebasedatabase.app — rules must allow read and write on /hlk. Free Spark plan is enough.")
                    }
                    else -> {
                        TextFieldRow("WebSocket URL", s.serverUrl, KeyboardType.Uri) { s = s.copy(serverUrl = it.trim()) }
                        Hint("e.g. wss://your-server/relay — run server/relay.js from the GitHub repository.")
                    }
                }
                Hint("It only helps the phones find each other. Picture and sound go directly phone to phone.")
            }
            SectionLabel("TURN relay (optional)")
            Panel {
                TextFieldRow("TURN URL (turn:host:3478)", s.turnUrl, KeyboardType.Uri) { s = s.copy(turnUrl = it.trim()) }
                TextFieldRow("Username", s.turnUser) { s = s.copy(turnUser = it) }
                PasswordField("Password", s.turnPass, max = 128) { s = s.copy(turnPass = it) }
                Hint("Needed when mobile networks block a direct link. Use the same TURN on both phones.")
            }
            if (s.role == Role.VIEWER) {
                SectionLabel("Phone B")
                Panel {
                    PasswordField("Camera PIN of Phone A (if it asks)", s.stationPin, max = 8) { s = s.copy(stationPin = it.filter { c -> c.isDigit() }) }
                    Text("Talk mode", fontSize = 13.sp)
                    ToneChips(listOf("Hold to talk", "Full call"), s.talkMode) { s = s.copy(talkMode = it) }
                }
            }
            PrimaryButton("Save") {
                vm.remote.updateSettings(s)
                nav.back()
            }
        }
    }
}

