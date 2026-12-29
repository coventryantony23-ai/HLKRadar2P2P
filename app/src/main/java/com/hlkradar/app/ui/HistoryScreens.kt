@file:OptIn(ExperimentalMaterial3Api::class)

package com.hlkradar.app.ui

import kotlinx.coroutines.flow.collectLatest

import com.hlkradar.app.sensors.SensorType

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.hlkradar.app.RadarEngine
import com.hlkradar.app.radar.AlertSettings
import com.hlkradar.app.radar.GraphColors
import com.hlkradar.app.radar.RecordSettings
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max

private val PERIODS = listOf(3_600_000L, 86_400_000L, 7 * 86_400_000L, 30 * 86_400_000L)
private val PERIOD_LABELS = listOf("1 h", "24 h", "7 days", "30 days")
private val E_PERIODS = listOf(3_600_000L, 86_400_000L, 7 * 86_400_000L, 30 * 86_400_000L, 365 * 86_400_000L)
private val E_PERIOD_LABELS = listOf("1 h", "Day", "Week", "Month", "Year")

private fun rangeText(from: Long, to: Long, p: Int): String {
    val l = Locale.getDefault()
    return when (p) {
        0 -> SimpleDateFormat("EEE d MMM yyyy", l).format(Date(from)) + "  " + SimpleDateFormat("HH:mm", l).format(Date(from)) + "–" + SimpleDateFormat("HH:mm", l).format(Date(to))
        1 -> SimpleDateFormat("EEE d MMM HH:mm", l).format(Date(from)) + " – " + SimpleDateFormat("EEE d MMM yyyy HH:mm", l).format(Date(to))
        else -> SimpleDateFormat("d MMM yyyy", l).format(Date(from)) + " – " + SimpleDateFormat("d MMM yyyy", l).format(Date(to))
    }
}

private val PALETTE = listOf(
    0xFFDC2626, 0xFFEA580C, 0xFFD97706, 0xFFCA8A04, 0xFF16A34A, 0xFF0D9488,
    0xFF0284C7, 0xFF2563EB, 0xFF7C3AED, 0xFFDB2777, 0xFF71717A, 0xFF18181B,
).map { it.toInt() }


private fun duration(seconds: Int): String = when {
    seconds < 60 -> "${seconds}s"
    seconds < 3600 -> "${seconds / 60}m ${seconds % 60}s"
    else -> "${seconds / 3600}h ${(seconds % 3600) / 60}m"
}

private fun recordingSummary(r: RecordSettings): String = when {
    !r.enabled -> "Recording is off"
    r.mode == 0 -> "Always · 24 hours a day"
    r.mode == 1 -> "Every day ${hm(r.startMin)}–${hm(r.endMin)}"
    r.timerEnd > System.currentTimeMillis() ->
        "Timer · stops ${SimpleDateFormat("d MMM HH:mm", Locale.getDefault()).format(Date(r.timerEnd))}"
    else -> "Timer finished"
}

// ======================================================================
// History
// ======================================================================

@Composable
fun HistoryScreen(vm: RadarEngine, onOpenRecording: () -> Unit) {
    val rec by vm.recordSettings.collectAsState()
    val recNow by vm.recordingNow.collectAsState()
    val colors by vm.graphColors.collectAsState()
    val shared by vm.sharedAlerts.collectAsState()
    val own by vm.ownAlerts.collectAsState()
    val sensors by vm.sensors.collectAsState()
    var sensorFilter by rememberSaveable { mutableStateOf<String?>(null) }
    val alerts = sensorFilter?.let { own[it] } ?: shared
    val maxM = 6f
    val names = sensors.associate { it.id to it.name }
    var period by rememberSaveable { mutableIntStateOf(1) }
    var filter by rememberSaveable { mutableIntStateOf(0) } // 0 all, 1 red, 2 rose, 3 far
    var showColors by rememberSaveable { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var data by remember { mutableStateOf<RadarEngine.HistoryData?>(null) }
    val zoneFilter = when (filter) { 1 -> 3; 2 -> 2; 3 -> 1; else -> null }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val selected = sensors.find { it.id == sensorFilter }
    val isRadar = selected?.type == SensorType.RADAR
    val zoom = rememberChartZoom(period to sensorFilter)
    val zoomedIn = zoom.zoom >= 2f
    var energy by remember { mutableStateOf<List<EnergySample>?>(null) }
    var ePeriod by rememberSaveable { mutableIntStateOf(1) }
    var eBack by rememberSaveable { mutableIntStateOf(0) } // how many periods back from now
    var eAverage by rememberSaveable { mutableStateOf(false) }
    var oldest by remember { mutableStateOf<Long?>(null) }
    val eNow = remember(ePeriod, eBack, refresh) { System.currentTimeMillis() }
    val eTo = eNow - eBack * E_PERIODS[ePeriod]
    val eFrom = eTo - E_PERIODS[ePeriod]
    val eZoom = rememberChartZoom(listOf(ePeriod, eBack, sensorFilter))

    if (isRadar && sensorFilter != null) {
        LaunchedEffect(sensorFilter, ePeriod, eBack, eAverage, refresh) {
            oldest = vm.oldestEnergy(sensorFilter!!)
            androidx.compose.runtime.snapshotFlow { eZoom.start to eZoom.end }.collectLatest { (a, b) ->
                delay(200)
                while (true) {
                    val span = eTo - eFrom
                    val vFrom = eFrom + (span * a).toLong()
                    val vTo = eFrom + (span * b).toLong()
                    val pad = (vTo - vFrom) / 20
                    energy = vm.loadEnergyRange(vFrom - pad, vTo + pad, sensorFilter!!, 500, eAverage)
                    delay(if (eBack == 0) 15_000 else 600_000)
                }
            }
        }
    }

    LaunchedEffect(period, filter, refresh, sensorFilter, zoomedIn) {
        while (true) {
            if (isRadar && sensorFilter != null) {
                // energy is loaded above
            } else {
                data = vm.loadHistory(PERIODS[period], if (selected != null) null else zoneFilter, sensorFilter, if (zoomedIn) 1200 else 240)
            }
            delay(10_000)
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Header("History", "Detection log · kept for ${rec.retentionDays} days")
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {

            // Recording status
            Panel(border = if (recNow) Green else Line, borderWidth = if (recNow) 2.dp else 1.dp) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            when {
                                recNow -> "● Recording now"
                                rec.enabled -> "Recording on · waiting"
                                else -> "Not recording"
                            },
                            fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                            color = if (recNow) Green else Ink,
                        )
                        Text(recordingSummary(rec), fontSize = 12.sp, color = Muted)
                    }
                    Switch(
                        checked = rec.enabled,
                        onCheckedChange = { vm.updateRecord(rec.copy(enabled = it)) },
                        colors = SwitchDefaults.colors(checkedTrackColor = Ink),
                    )
                }
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 40.dp).clip(RoundedCornerShape(8.dp)).clickable(onClick = onOpenRecording),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Recording time & settings", fontSize = 14.sp, modifier = Modifier.weight(1f))
                    Text("›", fontSize = 20.sp, color = Muted)
                }
            }

            if (sensors.size > 1) {
                ToneChips(listOf("All sensors") + sensors.map { it.name }, sensors.indexOfFirst { it.id == sensorFilter } + 1) {
                    sensorFilter = if (it == 0) null else sensors[it - 1].id
                }
            }
            if (isRadar) {
                ToneChips(E_PERIOD_LABELS, ePeriod) { ePeriod = it; eBack = 0 }
            } else ToneChips(PERIOD_LABELS, period) { period = it }
            if (selected == null) ToneChips(listOf("All ranges", "Red", "Rose", "Far"), filter) { filter = it }

            if (isRadar) {
                Panel {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("Energy level · ${selected!!.name}", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        Text("━ moving", fontSize = 11.sp, color = EnergyMoving)
                        Text("┅ still", fontSize = 11.sp, color = EnergyStill)
                    }
                    // date + previous / next
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { eBack++ }) { Text("‹ Earlier", color = Ink) }
                        Text(rangeText(eFrom, eTo, ePeriod), fontSize = 13.sp, fontWeight = FontWeight.SemiBold, textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.weight(1f))
                        TextButton(onClick = { if (eBack > 0) eBack-- }, enabled = eBack > 0) { Text("Later ›", color = if (eBack > 0) Ink else Line) }
                    }
                    ToneChips(listOf("Peak", "Average"), if (eAverage) 1 else 0) { eAverage = it == 1 }
                    EnergyChart(energy.orEmpty(), eFrom, eTo, eZoom, 260.dp, showNow = eBack == 0)
                    OverviewStrip(eZoom, "Whole period · drag the box")
                    ZoomBar(eZoom)
                    val list = energy.orEmpty()
                    if (list.isNotEmpty()) {
                        val peak = list.maxBy { it.moving }
                        val dfmt = SimpleDateFormat("d MMM yyyy HH:mm", Locale.getDefault())
                        Text(
                            "Highest moving ${peak.moving.toInt()} on ${dfmt.format(Date(peak.ts))} · average moving ${"%.0f".format(list.map { it.moving }.average())}, still ${"%.0f".format(list.map { it.still }.average())}",
                            fontSize = 12.sp, color = Ink,
                        )
                    }
                    SwitchRow("Save radar energy 24/7 (kept 1 year)", rec.energyAlways, { vm.updateRecord(rec.copy(energyAlways = it)) })
                    Hint(
                        (if (eAverage) "Average" else "Highest") + " energy (0–100) in each time step. Saved every second while the radar is connected, " +
                            (if (rec.energyAlways) "24 hours a day" else "only during the recording time") + ". Detailed points for the last week, minute summaries for a year." +
                            (oldest?.let { " Saved since " + SimpleDateFormat("d MMM yyyy HH:mm", Locale.getDefault()).format(Date(it)) + "." } ?: " Nothing saved yet — keep the radar connected."),
                    )
                }
            } else if (selected != null) {
                SensorTimeline(data, selected.name, selected.type, zoom, PERIODS[period])
            } else Panel {
                Text(
                    when (filter) {
                        1 -> "Very near (red) detections"
                        2 -> "In range (rose) detections"
                        3 -> "Far detections"
                        else -> "Closest distance over time"
                    },
                    fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                )
                HistoryChart(data, colors, alerts, maxM, filter, PERIODS[period], zoom)
                OverviewStrip(zoom, "Whole period · drag the box")
                ZoomBar(zoom)
            }

            if (!isRadar) ZoneSummary(data, colors)

            // Colours
            Panel {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 32.dp).clickable { showColors = !showColors },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Graph colours", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    Swatch(Color(colors.red), Color(colors.red))
                    Swatch(Color(colors.rose), Color(colors.rose))
                    Swatch(Color(colors.far), Color(colors.far))
                    Text(if (showColors) "  ▲" else "  ▼", fontSize = 12.sp, color = Muted)
                }
                if (showColors) {
                    ColorRow("Very near (red range)", colors.red) { vm.updateColors(colors.copy(red = it)) }
                    ColorRow("In range (rose range)", colors.rose) { vm.updateColors(colors.copy(rose = it)) }
                    ColorRow("Far range", colors.far) { vm.updateColors(colors.copy(far = it)) }
                    TextButton(onClick = { vm.updateColors(GraphColors()) }) { Text("Reset colours", color = Ink) }
                }
            }

            // Event list
            val events = if (isRadar) emptyList() else data?.events.orEmpty()
            if (!isRadar) Text(if (selected != null) "EVENTS" else "ZONE VISITS", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Muted)
            if (isRadar) {
            } else if (events.isEmpty()) {
                Text("Nothing recorded in this period yet.", fontSize = 13.sp, color = Muted)
            } else {
                val fmt = SimpleDateFormat(if (period <= 1) "HH:mm:ss" else "d MMM HH:mm", Locale.getDefault())
                Panel {
                    events.take(50).forEach { e ->
                        val col = Color(zoneColor(e.zone, colors))
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(10.dp).clip(CircleShape).background(col))
                            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                                Text("${fmt.format(Date(e.start))} · ${zoneName(e.zone)} · ${names[e.sensor] ?: "Removed sensor"}", fontSize = 14.sp)
                                Text(
                                    (if (e.minCm > 0) "closest %.2f m · ".format(e.minCm / 100f) else "") + duration(((e.end - e.start) / 1000).toInt() + 1),
                                    fontSize = 12.sp, color = Muted,
                                )
                            }
                        }
                    }
                    if (events.size > 50) Text("Showing the latest 50", fontSize = 12.sp, color = Muted)
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            try {
                                val f = vm.exportCsv(PERIODS[period])
                                val uri = FileProvider.getUriForFile(context, context.packageName + ".files", f)
                                val send = Intent(Intent.ACTION_SEND)
                                    .setType("text/csv")
                                    .putExtra(Intent.EXTRA_STREAM, uri)
                                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                context.startActivity(Intent.createChooser(send, "Export log"))
                            } catch (e: Exception) {
                                vm.message.value = "Export failed: ${e.message}"
                            }
                        }
                    },
                    modifier = Modifier.weight(1f).height(48.dp),
                ) { Text("Export CSV") }
                OutlinedButton(onClick = { confirmClear = true }, modifier = Modifier.weight(1f).height(48.dp)) { Text("Clear log") }
            }
            data?.let { d ->
                val since = d.oldest?.let { SimpleDateFormat("d MMM HH:mm", Locale.getDefault()).format(Date(it)) } ?: "—"
                Text("Log size %.1f MB · oldest entry %s".format(d.dbBytes / 1_048_576f, since), fontSize = 12.sp, color = Muted)
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            containerColor = Color.White,
            title = { Text("Clear the whole log?") },
            text = { Text("All recorded detections are deleted from this phone. This can't be undone.") },
            confirmButton = {
                Button(onClick = {
                    vm.clearLog()
                    confirmClear = false
                    refresh++
                }) { Text("Clear") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel", color = Ink) } },
        )
    }
}

private fun zoneColor(zone: Int, c: GraphColors) = when (zone) {
    3 -> c.red
    2 -> c.rose
    else -> c.far
}

private fun zoneName(zone: Int) = when (zone) {
    3 -> "Very near"
    2 -> "In range"
    else -> "Far"
}

@Composable
private fun HistoryChart(
    d: RadarEngine.HistoryData?,
    c: GraphColors,
    a: AlertSettings,
    maxM: Float,
    filter: Int,
    periodMs: Long,
    z: ChartZoom,
) {
    val red = Color(c.red)
    val rose = Color(c.rose)
    val far = Color(c.far)
    val yMax = max(maxM, a.roseMaxM + 0.5f)
    val timeFmt = SimpleDateFormat(if (periodMs <= 86_400_000L) "HH:mm" else "d MMM", Locale.getDefault())

    Canvas(Modifier.fillMaxWidth().height(230.dp).zoomGestures(z)) {
        val left = 38.dp.toPx()
        val top = 6.dp.toPx()
        val bottom = size.height - 22.dp.toPx()
        val w = size.width - left
        val h = bottom - top
        fun y(m: Float) = bottom - h * (m / yMax).coerceIn(0f, 1f)

        val paint = android.graphics.Paint().apply {
            isAntiAlias = true
            textSize = 10.sp.toPx()
            color = Muted.toArgb()
        }

        // Zone bands (the selected range is shown stronger)
        fun band(from: Float, to: Float, col: Color, on: Boolean) {
            drawRect(col.copy(alpha = if (on) 0.18f else 0.05f), Offset(left, y(to)), Size(w, y(from) - y(to)))
        }
        band(0f, a.redMaxM, red, filter == 0 || filter == 1)
        band(a.redMaxM, a.roseMaxM, rose, filter == 0 || filter == 2)
        band(a.roseMaxM, yMax, far, filter == 0 || filter == 3)

        // Y labels and lines at the zone edges
        listOf(0f, a.redMaxM, a.roseMaxM, yMax).forEach { m ->
            val yy = y(m)
            drawLine(
                Line, Offset(left, yy), Offset(size.width, yy), strokeWidth = 1f,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f)),
            )
            drawContext.canvas.nativeCanvas.drawText("%.2f".format(m), 0f, yy + 4.dp.toPx(), paint)
        }
        drawContext.canvas.nativeCanvas.drawText("m", 0f, top + 8.dp.toPx(), paint)

        // Data
        val buckets = d?.buckets.orEmpty()
        if (d != null && buckets.isNotEmpty()) {
            val full = (d.to - d.from).toFloat()
            val vFrom = d.from + (full * z.start).toLong()
            val span = full / z.zoom
            val stroke = max(2f, w / 240f * z.zoom).coerceAtMost(10f)
            buckets.forEach { b ->
                val f = (b.ts - vFrom) / span
                if (f < -0.01f || f > 1.01f) return@forEach
                val x = left + w * f.coerceIn(0f, 1f)
                val col = when (b.zone) { 3 -> red; 2 -> rose; else -> far }
                // sensors without distance (door, motion, camera) are drawn in the middle of their zone band
                val bandMid = when (b.zone) { 3 -> a.redMaxM / 2f; 2 -> (a.redMaxM + a.roseMaxM) / 2f; else -> (a.roseMaxM + yMax) / 2f }
                val yMin = if (b.maxCm == 0) y(bandMid) else y(b.minCm / 100f)
                val yMaxPx = if (b.maxCm == 0) y(bandMid) else y(b.maxCm / 100f)
                drawLine(col.copy(alpha = 0.55f), Offset(x, yMaxPx), Offset(x, yMin), strokeWidth = stroke)
                drawCircle(col, 2.5.dp.toPx(), Offset(x, yMin))
            }
        } else {
            val msg = if (d == null) "Loading…" else "No detections in this period"
            val tw = paint.measureText(msg)
            drawContext.canvas.nativeCanvas.drawText(msg, left + (w - tw) / 2f, top + h / 2f, paint)
        }

        // X labels: start, middle, now
        if (d != null) {
            val full = d.to - d.from
            val vFrom = d.from + (full * z.start).toLong()
            val vTo = d.from + (full * z.end).toLong()
            val fmt = if (z.zoom > 1.5f) SimpleDateFormat(if (vTo - vFrom <= 86_400_000L) "HH:mm" else "d MMM HH:mm", Locale.getDefault()) else timeFmt
            val labels = listOf(vFrom, (vFrom + vTo) / 2, vTo)
            labels.forEachIndexed { i, t ->
                val text = if (i == 2 && z.end >= 0.999f) "now" else fmt.format(Date(t))
                val tw = paint.measureText(text)
                val x = when (i) {
                    0 -> left
                    1 -> left + w / 2f - tw / 2f
                    else -> size.width - tw
                }
                drawContext.canvas.nativeCanvas.drawText(text, x, size.height - 4.dp.toPx(), paint)
            }
        }
    }
}

@Composable
private fun ZoneSummary(d: RadarEngine.HistoryData?, c: GraphColors) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(3 to "Very near", 2 to "In range", 1 to "Far").forEach { (zone, label) ->
            val col = Color(zoneColor(zone, c))
            Panel(Modifier.weight(1f), border = col, borderWidth = 2.dp) {
                Text(label, fontSize = 11.sp, color = Muted)
                Text(duration(d?.zoneSeconds?.get(zone) ?: 0), fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Text("${d?.eventCounts?.get(zone) ?: 0} times", fontSize = 11.sp, color = Muted)
            }
        }
    }
}

@Composable
private fun ColorRow(label: String, selected: Int, onPick: (Int) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, fontSize = 13.sp)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PALETTE.forEach { argb ->
                val isSel = argb == selected
                Box(
                    Modifier.size(36.dp).clip(CircleShape)
                        .border(if (isSel) 3.dp else 0.dp, if (isSel) Ink else Color.Transparent, CircleShape)
                        .padding(if (isSel) 5.dp else 2.dp)
                        .clip(CircleShape)
                        .background(Color(argb))
                        .clickable { onPick(argb) },
                )
            }
        }
    }
}

// ======================================================================
// Recording time & settings
// ======================================================================

@Composable
fun RecordingScreen(vm: RadarEngine, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val rec by vm.recordSettings.collectAsState()
    val context = LocalContext.current
    var pickStart by remember { mutableStateOf(false) }
    var pickEnd by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        Header("Recording", recordingSummary(rec), onBack = onBack)
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Panel(border = Ink, background = Ink) {
                SwitchRow("Record detections", rec.enabled, { vm.updateRecord(rec.copy(enabled = it)) }, bold = true, dark = true)
            }

            Panel(border = Ink, borderWidth = 2.dp) {
                Text("When to record", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                ModeOption(rec.mode == 0, "Always", "24 hours a day, every day") { vm.updateRecord(rec.copy(mode = 0)) }
                ModeOption(rec.mode == 1, "Every day between", "Only during a daily time window") { vm.updateRecord(rec.copy(mode = 1)) }
                if (rec.mode == 1) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(start = 48.dp)) {
                        OutlinedButton(onClick = { pickStart = true }, modifier = Modifier.weight(1f).height(48.dp)) { Text("From ${hm(rec.startMin)}") }
                        OutlinedButton(onClick = { pickEnd = true }, modifier = Modifier.weight(1f).height(48.dp)) { Text("To ${hm(rec.endMin)}") }
                    }
                }
                ModeOption(rec.mode == 2, "For a set time", "Starts now and stops by itself") { vm.updateRecord(rec.copy(mode = 2)) }
                if (rec.mode == 2) {
                    val options = listOf("1 h" to 1L, "8 h" to 8L, "24 h" to 24L, "3 days" to 72L, "7 days" to 168L, "30 days" to 720L)
                    Column(Modifier.padding(start = 48.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        ToneChips(options.map { it.first }, -1) { i -> vm.startTimer(options[i].second * 3_600_000L) }
                        Text(
                            if (rec.timerEnd > System.currentTimeMillis())
                                "Stops ${SimpleDateFormat("EEE d MMM HH:mm", Locale.getDefault()).format(Date(rec.timerEnd))}"
                            else "Pick how long to record",
                            fontSize = 12.sp, color = Muted,
                        )
                    }
                }
            }

            Panel {
                Text("Keep the log for", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                val keep = listOf(1, 7, 14, 30)
                ToneChips(keep.map { if (it == 1) "1 day" else "$it days" }, keep.indexOf(rec.retentionDays)) {
                    vm.updateRecord(rec.copy(retentionDays = keep[it]))
                }
                Text("Older entries are deleted automatically. A full day with someone always in view uses about 5 MB.", fontSize = 12.sp, color = Muted)
            }

            Panel {
                Text("Recording in the background", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    "The radar must stay connected. HLK Radar keeps running with a notification while connected, and reconnects by itself if the radar drops out. For 24-hour recording, let the app run without battery limits.",
                    fontSize = 12.sp, color = Muted,
                )
                OutlinedButton(
                    onClick = {
                        try {
                            context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                        } catch (_: Exception) {
                            context.startActivity(Intent(Settings.ACTION_SETTINGS))
                        }
                    },
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                ) { Text("Battery settings") }
            }
        }
    }

    if (pickStart) TimeDialog("Start recording at", rec.startMin, { pickStart = false }) { vm.updateRecord(rec.copy(startMin = it)); pickStart = false }
    if (pickEnd) TimeDialog("Stop recording at", rec.endMin, { pickEnd = false }) { vm.updateRecord(rec.copy(endMin = it)); pickEnd = false }
}

@Composable
private fun ModeOption(selected: Boolean, title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick),
        verticalAlignment = Alignment.Top,
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Column(Modifier.padding(top = 12.dp)) {
            Text(title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text(subtitle, fontSize = 12.sp, color = Muted)
        }
    }
}

@Composable
fun TimeDialog(title: String, initialMin: Int, onDismiss: () -> Unit, onPick: (Int) -> Unit) {
    val state = rememberTimePickerState(initialHour = initialMin / 60, initialMinute = initialMin % 60, is24Hour = true)
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color.White,
        title = { Text(title) },
        text = { TimeInput(state = state) },
        confirmButton = { Button(onClick = { onPick(state.hour * 60 + state.minute) }) { Text("OK") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = Ink) } },
    )
}


/** Detections of a door / motion / camera / BTHome sensor as blocks on a time line. */
@Composable
private fun SensorTimeline(d: RadarEngine.HistoryData?, name: String, type: SensorType, z: ChartZoom, periodMs: Long) {
    val events = d?.events.orEmpty()
    val word = if (type == SensorType.DOOR) "Opened" else "Detected"
    val total = events.sumOf { (it.end - it.start) / 1000 + 1 }
    Panel {
        Text("$name · detections", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        Text("$word ${events.size} times · ${if (type == SensorType.DOOR) "open" else "active"} ${duration(total.toInt())}", fontSize = 12.sp, color = Muted)
        val col = if (type == SensorType.DOOR) Color(0xFF7C3AED) else Ink
        Canvas(Modifier.fillMaxWidth().height(110.dp).zoomGestures(z)) {
            val paint = android.graphics.Paint().apply { isAntiAlias = true; textSize = 10.sp.toPx(); color = Muted.toArgb() }
            val top = 10.dp.toPx()
            val bottom = size.height - 22.dp.toPx()
            drawRect(Line.copy(alpha = 0.5f), Offset(0f, top), Size(size.width, bottom - top))
            if (d == null) return@Canvas
            val full = (d.to - d.from).toFloat()
            val vFrom = d.from + (full * z.start).toLong()
            val span = full / z.zoom
            events.forEach { e ->
                val x1 = size.width * ((e.start - vFrom) / span)
                val x2 = size.width * ((e.end + 1000 - vFrom) / span)
                if (x2 < 0f || x1 > size.width) return@forEach
                val a = x1.coerceAtLeast(0f)
                val b = max(x2.coerceAtMost(size.width), a + 2.dp.toPx())
                drawRect(col.copy(alpha = 0.75f), Offset(a, top), Size(b - a, bottom - top))
            }
            if (events.isEmpty()) {
                val msg = "No detections in this period"
                drawContext.canvas.nativeCanvas.drawText(msg, (size.width - paint.measureText(msg)) / 2f, (top + bottom) / 2f, paint)
            }
            val vTo = vFrom + span.toLong()
            val fmt = SimpleDateFormat(if (vTo - vFrom <= 86_400_000L) "HH:mm" else "d MMM HH:mm", Locale.getDefault())
            listOf(vFrom, (vFrom + vTo) / 2, vTo).forEachIndexed { i, t ->
                val text = if (i == 2 && z.end >= 0.999f) "now" else fmt.format(Date(t))
                val tw = paint.measureText(text)
                val x = when (i) { 0 -> 0f; 1 -> size.width / 2f - tw / 2f; else -> size.width - tw }
                drawContext.canvas.nativeCanvas.drawText(text, x, size.height - 4.dp.toPx(), paint)
            }
        }
        OverviewStrip(z, "Whole period · drag the box")
        ZoomBar(z)
    }
}
