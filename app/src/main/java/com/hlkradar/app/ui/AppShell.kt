package com.hlkradar.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.animateColor
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hlkradar.app.RadarEngine

/** Simple navigation: one back stack of screens on top of the current tab. */
class Nav {
    val stack = mutableStateListOf<String>()
    fun go(route: String) = stack.add(route)
    fun back() {
        if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex)
    }
    fun clear() = stack.clear()
    val top: String? get() = stack.lastOrNull()
}

@Composable
fun HlkRadarApp(vm: RadarEngine, hasPermissions: Boolean, requestPermissions: () -> Unit) {
    MaterialTheme(
        colorScheme = lightColorScheme(
            primary = Ink, onPrimary = Color.White, secondary = Rose, background = Bg, surface = Color.White,
            secondaryContainer = Color(0xFFF4F4F5),
        ),
    ) {
        var tab by rememberSaveable { mutableIntStateOf(0) }
        val nav = remember { Nav() }
        var onboarded by remember { mutableStateOf(vm.store.onboarded) }
        val msg by vm.message.collectAsState()
        val snackbar = remember { SnackbarHostState() }

        LaunchedEffect(msg) {
            val m = msg
            if (m != null) {
                vm.message.value = null
                snackbar.showSnackbar(m)
            }
        }

        BackHandler(enabled = nav.top != null) { nav.back() }

        Scaffold(
            containerColor = Bg,
            snackbarHost = { SnackbarHost(snackbar) },
            topBar = {
                if (onboarded) {
                    TopTabs(tab) {
                        tab = it
                        nav.clear()
                    }
                }
            },
        ) { pad ->
            Box(Modifier.padding(pad).fillMaxSize()) {
                when {
                    !hasPermissions -> PermissionScreen(requestPermissions)
                    !onboarded -> RoleScreen(vm, firstRun = true) {
                        vm.store.onboarded = true
                        onboarded = true
                    }
                    else -> Route(vm, nav, tab)
                }
            }
        }

        GlobalDialogs(vm)
    }
}

@Composable
private fun Route(vm: RadarEngine, nav: Nav, tab: Int) {
    val top = nav.top
    if (top != null) {
        val (name, arg) = top.substringBefore(":") to top.substringAfter(":", "")
        when (name) {
            "radar" -> RadarDetailScreen(vm, nav, arg)
            "energy" -> EnergyScreen(vm, nav, arg)
            "sensor" -> SensorSettingsScreen(vm, nav, arg)
            "add" -> AddSensorScreen(vm, nav)
            "rules" -> RulesScreen(vm, nav)
            "motion" -> MotionScreen(vm, nav)
            "security" -> SecurityScreen(vm, nav, arg)
            "recording" -> RecordingScreen(vm, onBack = { nav.back() })
            "pair" -> PairScreen(vm, nav)
            "live" -> LiveViewScreen(vm, nav)
            "alarm" -> AlarmScreen(vm, nav)
            "media" -> MediaScreen(vm, nav)
            "remoteSettings" -> RemoteSettingsScreen(vm, nav)
            "role" -> RoleScreen(vm, firstRun = false) { nav.back() }
            else -> LaunchedEffect(top) { nav.back() }
        }
        return
    }
    when (tab) {
        0 -> SensorsScreen(vm, nav)
        1 -> AlertsScreen(vm)
        2 -> HistoryScreen(vm, onOpenRecording = { nav.go("recording") })
        3 -> RemoteHome(vm, nav)
        else -> DeviceScreen(vm, nav)
    }
}

/** Tabs at the top of the screen. */
@Composable
private fun TopTabs(selected: Int, onSelect: (Int) -> Unit) {
    androidx.compose.foundation.layout.Column(Modifier.background(Color.White)) {
        androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth().height(52.dp)) {
            listOf("Sensors", "Alerts", "History", "Remote", "Device").forEachIndexed { i, label ->
                val on = selected == i
                androidx.compose.foundation.layout.Column(
                    Modifier.weight(1f).fillMaxSize().clickable { onSelect(i) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(label, fontSize = 13.sp, fontWeight = if (on) FontWeight.Bold else FontWeight.Normal, color = if (on) Ink else Muted)
                    Box(Modifier.padding(top = 6.dp).height(3.dp).fillMaxWidth(0.7f).background(if (on) Ink else Color.Transparent))
                }
            }
        }
        androidx.compose.material3.HorizontalDivider(color = Line)
    }
}

@Composable
private fun PermissionScreen(request: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("Permissions needed", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Ink)
        Spacer(Modifier.height(8.dp))
        Text(
            "Bluetooth finds your sensors. Camera and microphone are used for live view, photos and camera motion. " +
                "Notifications show alerts.",
            fontSize = 14.sp, color = Muted, textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(16.dp))
        PrimaryButton("Allow") { request() }
    }
}

@Composable
private fun GlobalDialogs(vm: RadarEngine) {
    val incoming by vm.remote.incomingCall.collectAsState()
    val pairReq by vm.remote.pairRequest.collectAsState()
    val alarm by vm.alarm.active.collectAsState()

    incoming?.let { ic ->
        AlertDialog(
            onDismissRequest = {},
            containerColor = Color.White,
            title = { Text("${ic.name} wants to look and listen") },
            text = { Text("Allow live camera and microphone from this phone?") },
            confirmButton = { Button(onClick = { vm.remote.acceptIncoming() }) { Text("Accept") } },
            dismissButton = { TextButton(onClick = { vm.remote.declineIncoming() }) { Text("Decline", color = Ink) } },
        )
    }

    pairReq?.let { pr ->
        AlertDialog(
            onDismissRequest = {},
            containerColor = Color.White,
            title = { Text("Pair with ${pr.name}?") },
            text = { Text("${pr.name} typed this phone's code. Allow it to watch, talk and sound the alarm?") },
            confirmButton = { Button(onClick = { vm.remote.answerPairRequest(true) }) { Text("Allow") } },
            dismissButton = { TextButton(onClick = { vm.remote.answerPairRequest(false) }) { Text("Don't allow", color = Ink) } },
        )
    }

    // Alarm running on THIS phone (Phone A): flashing screen with a Stop button.
    alarm?.let { a ->
        val t = rememberInfiniteTransition(label = "flash")
        val color by t.animateColor(
            initialValue = Color(0xFFDC2626), targetValue = if (a.flash) Color.White else Color(0xFF991B1B),
            animationSpec = infiniteRepeatable(tween(300), RepeatMode.Reverse), label = "flashColor",
        )
        Box(Modifier.fillMaxSize().background(color), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("ALARM", fontSize = 48.sp, fontWeight = FontWeight.Bold, color = Ink)
                Text(a.by, fontSize = 16.sp, color = Ink)
                Button(
                    onClick = { vm.alarm.stop() },
                    colors = ButtonDefaults.buttonColors(containerColor = Ink),
                    modifier = Modifier.height(56.dp),
                ) { Text("Stop alarm", fontSize = 18.sp) }
            }
        }
    }
}
