package com.hlkradar.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

val EnergyMoving = Color(0xFF2563EB)
val EnergyStill = Color(0xFFEA580C)

/** Zoom of a time graph: how much (1x–16x) and which part is shown (center 0..1). */
@Stable
class ChartZoom(private val maxZoom: Float = 16f) {
    var zoom by mutableFloatStateOf(1f)
        private set
    var center by mutableFloatStateOf(0.5f)
        private set

    val start: Float get() = (center - 0.5f / zoom).coerceIn(0f, 1f - 1f / zoom)
    val end: Float get() = start + 1f / zoom

    fun zoomBy(f: Float) {
        zoom = (zoom * f).coerceIn(1f, maxZoom)
        center = center.coerceIn(0.5f / zoom, 1f - 0.5f / zoom)
    }

    fun panBy(fraction: Float) {
        center = (center + fraction).coerceIn(0.5f / zoom, 1f - 0.5f / zoom)
    }

    fun moveTo(fraction: Float) {
        center = fraction.coerceIn(0.5f / zoom, 1f - 0.5f / zoom)
    }

    fun reset() {
        zoom = 1f
        center = 0.5f
    }
}

@Composable
fun rememberChartZoom(key: Any? = null) = remember(key) { ChartZoom() }

/** Two fingers: pinch to zoom and move. One finger (when zoomed): drag sideways to move. Vertical scrolling still works. */
fun Modifier.zoomGestures(z: ChartZoom): Modifier = pointerInput(z) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        do {
            val event = awaitPointerEvent()
            val pressed = event.changes.filter { it.pressed }
            if (pressed.size >= 2) {
                val zc = event.calculateZoom()
                val pan = event.calculatePan()
                z.zoomBy(zc)
                z.panBy(-pan.x / size.width / z.zoom)
                event.changes.forEach { it.consume() }
            } else if (pressed.size == 1 && z.zoom > 1.01f) {
                val ch = pressed[0]
                val d = ch.positionChange()
                if (abs(d.x) > abs(d.y)) {
                    z.panBy(-d.x / size.width / z.zoom)
                    ch.consume()
                }
            }
        } while (event.changes.any { it.pressed })
    }
}

/** − zoom% + Reset, under every graph. */
@Composable
fun ZoomBar(z: ChartZoom, hint: Boolean = true) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { z.zoomBy(1f / 1.5f) }, modifier = Modifier.size(44.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
            Text("−", fontSize = 20.sp, color = Ink)
        }
        Text("${(z.zoom * 100).roundToInt()}%", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(52.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        OutlinedButton(onClick = { z.zoomBy(1.5f) }, modifier = Modifier.size(44.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)) {
            Text("+", fontSize = 20.sp, color = Ink)
        }
        OutlinedButton(onClick = { z.reset() }, modifier = Modifier.height(44.dp)) { Text("Reset", fontSize = 13.sp, color = Ink) }
        if (hint) Text("Pinch to zoom ·\ndrag to move", fontSize = 11.sp, color = Muted, lineHeight = 14.sp)
    }
}

/** Strip showing the whole period, with a box for the zoomed part. Drag or tap to move. */
@Composable
fun OverviewStrip(z: ChartZoom, label: String) {
    if (z.zoom <= 1.01f) return
    BoxWithConstraints(
        Modifier.fillMaxWidth().height(24.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xFFF4F4F5))
            .pointerInput(z) { detectTapGestures { p -> z.moveTo(p.x / size.width) } }
            .pointerInput(z) { detectDragGestures { change, drag -> change.consume(); z.panBy(drag.x / size.width) } },
    ) {
        val total = maxWidth
        Text(label, fontSize = 11.sp, color = Muted, modifier = Modifier.padding(start = 8.dp).align(Alignment.CenterStart))
        Box(
            Modifier.offset(x = total * z.start).width(total * (1f / z.zoom)).fillMaxHeight().padding(vertical = 2.dp)
                .border(2.dp, Ink, RoundedCornerShape(4.dp)),
        )
    }
}

data class EnergySample(val ts: Long, val moving: Float, val still: Float)

/**
 * Line graph of moving (blue) and still (orange, dashed) energy, 0–100.
 * Tap to read the values at a moment.
 */
@Composable
fun EnergyChart(
    samples: List<EnergySample>,
    from: Long,
    to: Long,
    z: ChartZoom,
    height: Dp,
    showNow: Boolean = true,
) {
    var tapFrac by remember { mutableStateOf<Float?>(null) }
    val span = (to - from).coerceAtLeast(1L)
    val vFrom = from + (span * z.start).toLong()
    val vTo = from + (span * z.end).toLong()
    val vSpan = (vTo - vFrom).coerceAtLeast(1L)
    val fmt = SimpleDateFormat(
        when {
            vSpan <= 2 * 3_600_000L -> "HH:mm:ss"
            vSpan <= 26 * 3_600_000L -> "d MMM HH:mm"
            vSpan <= 4 * 86_400_000L -> "EEE d MMM HH:mm"
            vSpan <= 60 * 86_400_000L -> "EEE d MMM"
            else -> "d MMM yyyy"
        },
        Locale.getDefault(),
    )
    val readFmt = SimpleDateFormat(if (vSpan <= 2 * 3_600_000L) "d MMM HH:mm:ss" else "d MMM yyyy HH:mm", Locale.getDefault())

    Canvas(
        Modifier.fillMaxWidth().height(height).zoomGestures(z)
            .pointerInput(Unit) { detectTapGestures { p -> tapFrac = if (tapFrac == null) p.x / size.width else null } },
    ) {
        val left = 30.dp.toPx()
        val top = 8.dp.toPx()
        val bottom = size.height - 20.dp.toPx()
        val w = size.width - left
        val h = bottom - top
        fun x(ts: Long) = left + w * ((ts - vFrom).toFloat() / vSpan)
        fun y(v: Float) = bottom - h * (v / 100f).coerceIn(0f, 1f)
        val paint = android.graphics.Paint().apply {
            isAntiAlias = true
            textSize = 10.sp.toPx()
            color = Muted.toArgb()
        }
        listOf(0f, 25f, 50f, 75f, 100f).forEach { v ->
            drawLine(Line, Offset(left, y(v)), Offset(size.width, y(v)), strokeWidth = 1f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f)))
            drawContext.canvas.nativeCanvas.drawText(v.toInt().toString(), 0f, y(v) + 4.dp.toPx(), paint)
        }
        val visible = samples.filter { it.ts in (vFrom - vSpan / 50)..(vTo + vSpan / 50) }
        if (visible.isEmpty()) {
            val msg = "No energy data in this period"
            drawContext.canvas.nativeCanvas.drawText(msg, left + (w - paint.measureText(msg)) / 2f, top + h / 2f, paint)
        } else {
            fun line(sel: (EnergySample) -> Float, col: Color, dashed: Boolean) {
                val path = Path()
                var started = false
                var lastTs = 0L
                val gap = vSpan / 40 // break the line where data is missing
                visible.forEach { s ->
                    val px = x(s.ts)
                    val py = y(sel(s))
                    if (!started || s.ts - lastTs > gap) path.moveTo(px, py) else path.lineTo(px, py)
                    started = true
                    lastTs = s.ts
                }
                drawPath(path, col, style = Stroke(width = 2.5.dp.toPx(), pathEffect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(14f, 9f)) else null))
            }
            line({ it.still }, EnergyStill, true)
            line({ it.moving }, EnergyMoving, false)
        }
        // time labels
        val labels = listOf(vFrom, (vFrom + vTo) / 2, vTo)
        labels.forEachIndexed { i, t ->
            val text = if (i == 2 && showNow && z.end >= 0.999f) "now" else fmt.format(Date(t))
            val tw = paint.measureText(text)
            val lx = when (i) { 0 -> left; 1 -> left + w / 2f - tw / 2f; else -> size.width - tw }
            drawContext.canvas.nativeCanvas.drawText(text, lx, size.height - 4.dp.toPx(), paint)
        }
        // tap readout
        val tf = tapFrac
        if (tf != null && visible.isNotEmpty()) {
            val ts = vFrom + ((tf * size.width - left) / w * vSpan).toLong()
            val near = visible.minByOrNull { abs(it.ts - ts) }
            if (near != null) {
                val px = x(near.ts)
                drawLine(Ink, Offset(px, top), Offset(px, bottom), strokeWidth = 1.5f)
                val label = "${readFmt.format(Date(near.ts))}  M ${near.moving.roundToInt()} · S ${near.still.roundToInt()}"
                val tw = paint.measureText(label) + 12.dp.toPx()
                val bx = (px + 6.dp.toPx()).coerceAtMost(size.width - tw)
                drawRoundRect(Ink, Offset(bx, top + 4.dp.toPx()), Size(tw, 22.dp.toPx()), androidx.compose.ui.geometry.CornerRadius(6.dp.toPx()))
                paint.color = android.graphics.Color.WHITE
                drawContext.canvas.nativeCanvas.drawText(label, bx + 6.dp.toPx(), top + 19.dp.toPx(), paint)
            }
        }
    }
}

/** Bars of moving and still energy for each 0.75 m gate, with the radar's trigger thresholds. */
@Composable
fun GateBars(moving: IntArray?, still: IntArray?, movingThr: List<Int>, stillThr: List<Int>, z: ChartZoom, height: Dp) {
    val n = maxOf(moving?.size ?: 0, still?.size ?: 0, movingThr.size, 9)
    Canvas(Modifier.fillMaxWidth().height(height).zoomGestures(z)) {
        val left = 30.dp.toPx()
        val top = 8.dp.toPx()
        val bottom = size.height - 30.dp.toPx()
        val w = size.width - left
        val h = bottom - top
        fun y(v: Float) = bottom - h * (v / 100f).coerceIn(0f, 1f)
        val paint = android.graphics.Paint().apply {
            isAntiAlias = true
            textSize = 10.sp.toPx()
            color = Muted.toArgb()
        }
        listOf(0f, 50f, 100f).forEach { v ->
            drawLine(Line, Offset(left, y(v)), Offset(size.width, y(v)), strokeWidth = 1f)
            drawContext.canvas.nativeCanvas.drawText(v.toInt().toString(), 0f, y(v) + 4.dp.toPx(), paint)
        }
        // zoom shows fewer gates, wider
        val firstGate = (z.start * n).toInt().coerceIn(0, n - 1)
        val lastGate = (z.end * n).toInt().coerceIn(firstGate + 1, n)
        val count = lastGate - firstGate
        val slot = w / count
        val bw = slot * 0.36f
        for (g in firstGate until lastGate) {
            val sx = left + (g - firstGate) * slot
            moving?.getOrNull(g)?.let { drawRect(EnergyMoving, Offset(sx + slot * 0.12f, y(it.toFloat())), Size(bw, bottom - y(it.toFloat()))) }
            still?.getOrNull(g)?.let { drawRect(EnergyStill, Offset(sx + slot * 0.12f + bw, y(it.toFloat())), Size(bw, bottom - y(it.toFloat()))) }
            movingThr.getOrNull(g)?.let {
                drawLine(Ink, Offset(sx + slot * 0.08f, y(it.toFloat())), Offset(sx + slot * 0.92f, y(it.toFloat())), strokeWidth = 2f,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 5f)))
            }
            val label = g.toString()
            drawContext.canvas.nativeCanvas.drawText(label, sx + slot / 2f - paint.measureText(label) / 2f, bottom + 14.dp.toPx(), paint)
        }
        val axis = "gate (× 0.75 m)"
        drawContext.canvas.nativeCanvas.drawText(axis, left + w / 2f - paint.measureText(axis) / 2f, size.height - 2.dp.toPx(), paint)
        if (moving == null && still == null) {
            val msg = "Waiting for gate data…"
            drawContext.canvas.nativeCanvas.drawText(msg, left + (w - paint.measureText(msg)) / 2f, top + h / 2f, paint)
        }
    }
}
