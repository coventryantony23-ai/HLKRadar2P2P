@file:OptIn(ExperimentalMaterial3Api::class)

package com.hlkradar.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hlkradar.app.RadarEngine
import com.hlkradar.app.radar.Ld2410
import com.hlkradar.app.radar.RadarLink
import com.hlkradar.app.remote.Role
import com.hlkradar.app.sensors.SensorType
import kotlin.math.max
import kotlin.math.roundToInt

private fun snap(v: Float) = (v * 4f).roundToInt() / 4f

// ======================================================================
// Alerts (beeps) — shared by all radars, or per radar
// ======================================================================

@Composable
fun AlertsScreen(vm: RadarEngine) {
    val sensors by vm.sensors.collectAsState()
    val shared by vm.sharedAlerts.collectAsState()
    val own by vm.ownAlerts.collectAsState()
    val headphones by vm.headphoneName.collectAsState()
    val radars = sensors.filter { it.type == SensorType.RADAR }
    var selected by rememberSaveable { mutableStateOf<String?>(null) } // null = all radars
    val key = selected?.takeIf { own.containsKey(it) }
    val a = key?.let { own[it] } ?: shared
    fun upd(x: com.hlkradar.app.radar.AlertSettings) = vm.updateAlerts(key, x)

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Header("Beep alerts", "Choose which zones make a sound")
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (radars.isNotEmpty()) {
                Picker(
                    "Settings for",
                    selected?.let { id -> radars.find { it.id == id }?.name } ?: "All radars (shared)",
                    listOf<Pair<String?, String>>(null to "All radars (shared)") + radars.map { it.id to it.name },
                ) { selected = it }
                if (selected != null) {
                    SwitchRow("Give this radar its own settings", own.containsKey(selected), { vm.setOwnAlerts(selected!!, it) })
                    if (key == null) Hint("Off: this radar uses the shared settings below.")
                }
            }
            Panel(border = Ink, background = Ink) {
                SwitchRow("Beep sound (master)", a.master, { upd(a.copy(master = it)) }, bold = true, dark = true)
            }

            Panel(border = Rose, borderWidth = 2.dp) {
                SwitchRow("In range (rose)", a.roseEnabled, { upd(a.copy(roseEnabled = it)) }, RoseFill to Rose, bold = true)
                Text("Zone: %.2f m – %.2f m".format(a.redMaxM, a.roseMaxM), fontSize = 12.sp, color = Muted)
                Slider(value = a.roseMaxM, onValueChange = { upd(a.copy(roseMaxM = max(snap(it), a.redMaxM + 0.25f))) }, valueRange = 0.5f..6f, steps = 21)
                ToneChips(listOf("Slow beep", "Single beep", "Chime"), a.roseTone) { upd(a.copy(roseTone = it)) }
            }

            Panel(border = Red, borderWidth = 2.dp) {
                SwitchRow("Very near (red)", a.redEnabled, { upd(a.copy(redEnabled = it)) }, RedFill to Red, bold = true)
                Text("Zone: 0.00 m – %.2f m".format(a.redMaxM), fontSize = 12.sp, color = Muted)
                Slider(value = a.redMaxM, onValueChange = {
                    val red = snap(it)
                    upd(a.copy(redMaxM = red, roseMaxM = max(a.roseMaxM, red + 0.25f)))
                }, valueRange = 0.25f..3f, steps = 10)
                ToneChips(listOf("Fast beep", "Continuous", "Siren"), a.redTone) { upd(a.copy(redTone = it)) }
            }

            Panel {
                Text("Volume ${a.volume}%", fontSize = 13.sp)
                Slider(value = a.volume.toFloat(), onValueChange = { upd(a.copy(volume = it.roundToInt())) }, valueRange = 0f..100f)
                Text("Sound output", fontSize = 13.sp)
                ToneChips(listOf("Auto", "Phone speaker", "Headphones"), a.output) { upd(a.copy(output = it)) }
                Text(
                    when {
                        headphones != null -> "Headphones: $headphones"
                        a.output == 2 && a.fallbackToSpeaker -> "No headphones connected · using phone speaker"
                        a.output == 2 -> "No headphones connected · alerts are silent"
                        else -> "No headphones connected"
                    },
                    fontSize = 12.sp, color = if (headphones != null) Green else Muted,
                )
                if (a.output == 2) SwitchRow("Use phone speaker if headphones disconnect", a.fallbackToSpeaker, { upd(a.copy(fallbackToSpeaker = it)) })
                SwitchRow("Also vibrate", a.vibrate, { upd(a.copy(vibrate = it)) })
                SwitchRow("Beep only for moving targets", a.movingOnly, { upd(a.copy(movingOnly = it)) })
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { vm.testBeep(false, a) }, modifier = Modifier.weight(1f).height(48.dp),
                    colors = ButtonDefaults.outlinedButtonColors(containerColor = RoseBg, contentColor = RoseText),
                ) { Text("Test rose beep") }
                OutlinedButton(
                    onClick = { vm.testBeep(true, a) }, modifier = Modifier.weight(1f).height(48.dp),
                    colors = ButtonDefaults.outlinedButtonColors(containerColor = RedBg, contentColor = RedText),
                ) { Text("Test red beep") }
            }
            Hint("Door, motion and camera sensors use the shared beep sounds for 10 seconds when they trigger (if their Beep switch is on).")
        }
    }
}

// ======================================================================
// Device: one radar's Bluetooth settings + app settings
// ======================================================================

@Composable
fun DeviceScreen(vm: RadarEngine, nav: Nav) {
    val sensors by vm.sensors.collectAsState()
    val radars by vm.radars.collectAsState()
    val remote by vm.remote.settings.collectAsState()
    val list = sensors.filter { it.type == SensorType.RADAR }
    var selected by rememberSaveable { mutableStateOf(list.firstOrNull()?.id) }
    val info = list.find { it.id == selected } ?: list.firstOrNull()
    val r = info?.let { radars[it.id] }
    var showOff by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Header("Device", "Radar Bluetooth settings and this phone")
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (info == null || r == null) {
                Panel {
                    Text("No HLK radar added", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Hint("Add one in the Sensors tab to rename it, change its password or hide its Bluetooth.")
                    PrimaryButton("Add a sensor") { nav.go("add") }
                }
            } else {
                if (list.size > 1) Picker("Radar", info.name, list.map { it.id to it.name }) { selected = it }
                val conn by r.connection.collectAsState()
                val mac by r.mac.collectAsState()
                val fw by r.firmware.collectAsState()
                val maxM by r.maxDistanceM.collectAsState()
                val timeout by r.timeoutS.collectAsState()
                val defaultPw by r.usingDefaultPassword.collectAsState()
                val connected = conn == RadarLink.Conn.CONNECTED
                var nick by remember(info.id, info.name) { mutableStateOf(info.name) }

                Panel {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(info.name, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                            Text("${info.address} · ${statusText(conn)}", fontSize = 12.sp, color = if (connected) Green else Muted)
                        }
                        if (connected) OutlinedButton(onClick = { r.disconnect() }) { Text("Disconnect") }
                        else OutlinedButton(onClick = { r.connect() }) { Text("Connect") }
                    }
                }

                Panel(border = Ink, borderWidth = 2.dp) {
                    Text("Rename", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(value = nick, onValueChange = { nick = it.take(24) }, label = { Text("Name in this app") }, singleLine = true, modifier = Modifier.weight(1f))
                        Button(onClick = {
                            vm.updateSensor(info.copy(name = nick.trim().ifBlank { info.name }))
                            vm.toast("Saved as \"${nick.trim()}\"")
                        }, modifier = Modifier.height(52.dp)) { Text("Save") }
                    }
                    Hint("Stored in this app, linked to ${mac ?: info.address}. The module itself can't be renamed.")
                }

                Panel(border = Ink, borderWidth = 2.dp) {
                    Text("Hidden Bluetooth", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    RadioOption(true, "Visible, password locked", "Shows in scans, but only phones with the password can connect") {}
                    RadioOption(false, "Turn Bluetooth off (fully hidden)", "Invisible to everyone, this app too", color = RedText) {
                        if (connected) showOff = true else vm.toast("Connect to the radar first")
                    }
                    if (connected && defaultPw) {
                        Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(RedBg).padding(10.dp)) {
                            Text("This radar still uses the factory password ${Ld2410.DEFAULT_PASSWORD}. Change it so other phones can't connect.", fontSize = 12.sp, color = RedText)
                        }
                    }
                }
                Panel { NavRow("Password") { nav.go("security:${info.id}") } }

                if (connected) {
                    Panel {
                        InfoRow("MAC", mac ?: "reading…")
                        InfoRow("Firmware", fw ?: "reading…")
                        InfoRow("Max distance", "%.2f m".format(maxM))
                        InfoRow("No-one timeout", timeout?.let { "$it s" } ?: "reading…", last = true)
                    }
                    SecondaryButton("Restart module") { r.restartModule() }
                }

                if (showOff) {
                    TurnOffDialog(info.name, onCancel = { showOff = false }) { pw -> if (r.turnBluetoothOff(pw)) showOff = false }
                }
            }

            SectionLabel("This phone")
            Panel {
                NavRow("Remote role", when (remote.role) { Role.STATION -> "Phone A (station)"; Role.VIEWER -> "Phone B (viewer)"; Role.NONE -> "Not used" }) { nav.go("role") }
                NavRow("Connection & names") { nav.go("remoteSettings") }
                NavRow("Photos & videos") { nav.go("media") }
            }
            val activity = androidx.compose.ui.platform.LocalContext.current as? android.app.Activity
            var confirmExit by remember { mutableStateOf(false) }
            OutlinedButton(onClick = { confirmExit = true }, modifier = Modifier.fillMaxWidth().height(48.dp)) {
                Text("Stop app & exit", color = RedText, fontWeight = FontWeight.SemiBold)
            }
            Hint("The app normally keeps running in the background (notification) so it can record, beep and answer Phone B. Stop it here or with Stop on the notification.")
            if (confirmExit) {
                AlertDialog(
                    onDismissRequest = { confirmExit = false },
                    containerColor = Color.White,
                    title = { Text("Stop HLK Radar?") },
                    text = { Text("Sensors, beeps, recording and the remote link stop until you open the app again.") },
                    confirmButton = { Button(onClick = { vm.exit(activity) }) { Text("Stop & exit") } },
                    dismissButton = { TextButton(onClick = { confirmExit = false }) { Text("Cancel", color = Ink) } },
                )
            }
        }
    }
}

@Composable
private fun TurnOffDialog(name: String, onCancel: () -> Unit, onConfirm: (String) -> Unit) {
    var pw by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onCancel,
        containerColor = Color.White,
        title = { Text("Turn Bluetooth off?", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("$name will disappear from every phone, this app too. The radar keeps detecting and its OUT pin still works.", fontSize = 14.sp, color = Muted)
                Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(RedBg).border(1.dp, RedFill, RoundedCornerShape(10.dp)).padding(10.dp)) {
                    Text("To turn Bluetooth back on you need a wired connection (USB-serial to the module's TX/RX pins).", fontSize = 13.sp, color = RedText)
                }
                PasswordField("Type the password to confirm", pw) { pw = it }
            }
        },
        confirmButton = { Button(onClick = { onConfirm(pw) }, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFB91C1C))) { Text("Turn off") } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel", color = Ink) } },
    )
}

// ======================================================================
// Password for one radar
// ======================================================================

@Composable
fun SecurityScreen(vm: RadarEngine, nav: Nav, id: String) {
    val radars by vm.radars.collectAsState()
    val r = radars[id] ?: return Text("Radar removed", Modifier.padding(20.dp))
    val conn by r.connection.collectAsState()
    var current by rememberSaveable { mutableStateOf("") }
    var newPw by rememberSaveable { mutableStateOf("") }
    var confirm by rememberSaveable { mutableStateOf("") }
    var rememberPw by remember { mutableStateOf(vm.store.rememberPassword) }
    val connected = conn == RadarLink.Conn.CONNECTED

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Header("Password", r.info.name, onBack = { nav.back() })
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Panel(border = Ink, borderWidth = 2.dp) {
                Text("Set new Bluetooth password", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                PasswordField("Current password", current) { current = it }
                PasswordField("New password (exactly 6 characters)", newPw) { newPw = it }
                PasswordField("Confirm new password", confirm) { confirm = it }
                SwitchRow("Remember password in this app", rememberPw, {
                    rememberPw = it
                    r.setRememberPassword(it)
                })
                PrimaryButton("Save password", enabled = connected) {
                    if (r.changePassword(current, newPw, confirm)) {
                        current = ""
                        newPw = ""
                        confirm = ""
                    }
                }
                Hint(if (connected) "Stored encrypted on this phone. The radar restarts to apply it. Factory default is ${Ld2410.DEFAULT_PASSWORD}." else "Connect to the radar first.")
            }
        }
    }
}
