package com.hlkradar.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val Ink = Color(0xFF18181B)
val Muted = Color(0xFF52525B)
val Line = Color(0xFFE4E4E7)
val Bg = Color(0xFFFAFAFA)
val FarFill = Color(0xFFE4E4E7)
val FarStroke = Color(0xFFA1A1AA)
val Rose = Color(0xFFDB2777)
val RoseFill = Color(0xFFFBCFE8)
val RoseText = Color(0xFF9D174D)
val RoseBg = Color(0xFFFDF2F8)
val Red = Color(0xFFDC2626)
val RedFill = Color(0xFFFCA5A5)
val RedText = Color(0xFF991B1B)
val RedBg = Color(0xFFFEF2F2)
val Green = Color(0xFF15803D)

@Composable
fun Header(title: String, subtitle: String, onBack: (() -> Unit)? = null) {
    Column {
        Row(
            Modifier.fillMaxWidth().padding(start = if (onBack != null) 4.dp else 20.dp, end = 20.dp, top = 16.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onBack != null) {
                Box(
                    Modifier.size(44.dp).clip(RoundedCornerShape(22.dp)).clickable(onClick = onBack),
                    contentAlignment = Alignment.Center,
                ) { Text("‹", fontSize = 28.sp, color = Ink) }
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Ink)
                Text(subtitle, fontSize = 12.sp, color = Muted)
            }
        }
        HorizontalDivider(color = Line)
    }
}

@Composable
fun Panel(
    modifier: Modifier = Modifier,
    border: Color = Line,
    borderWidth: Dp = 1.dp,
    background: Color = Color.White,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(12.dp)
    Column(
        modifier.fillMaxWidth().clip(shape).background(background).border(borderWidth, border, shape)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        content = content,
    )
}

@Composable
fun Swatch(fill: Color, stroke: Color) {
    Box(Modifier.size(12.dp).background(fill).border(1.dp, stroke))
}

@Composable
fun SwitchRow(
    label: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    swatch: Pair<Color, Color>? = null,
    bold: Boolean = false,
    dark: Boolean = false,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 40.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
            if (swatch != null) Swatch(swatch.first, swatch.second)
            Text(
                label,
                fontSize = 15.sp,
                fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Normal,
                color = if (dark) Color.White else Ink,
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = if (dark) SwitchDefaults.colors(checkedTrackColor = Color(0xFF52525B)) else SwitchDefaults.colors(checkedTrackColor = Ink),
        )
    }
}

@Composable
fun InfoRow(label: String, value: String, last: Boolean = false) {
    Column {
        Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, fontSize = 14.sp, color = Muted)
            Text(value, fontSize = 14.sp, color = Ink)
        }
        if (!last) HorizontalDivider(color = Color(0xFFF4F4F5))
    }
}

@Composable
fun TabIcon(index: Int, selected: Boolean) {
    val c = if (selected) Ink else Muted
    Canvas(Modifier.size(24.dp)) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = w * 0.08f)
        when (index) {
            3 -> { // remote: two phones
                drawRoundRect(c, Offset(w * 0.08f, h * 0.2f), Size(w * 0.3f, h * 0.6f), androidx.compose.ui.geometry.CornerRadius(w * 0.05f), style = stroke)
                drawRoundRect(c, Offset(w * 0.62f, h * 0.2f), Size(w * 0.3f, h * 0.6f), androidx.compose.ui.geometry.CornerRadius(w * 0.05f), style = stroke)
                drawLine(c, Offset(w * 0.42f, h * 0.5f), Offset(w * 0.58f, h * 0.5f), w * 0.07f)
            }
            0 -> { // radar arc
                drawArc(c, 180f, 180f, false, Offset(w * 0.08f, h * 0.25f), Size(w * 0.84f, w * 0.84f), style = stroke)
                drawArc(c, 180f, 180f, false, Offset(w * 0.3f, h * 0.47f), Size(w * 0.4f, w * 0.4f), style = stroke)
                drawCircle(c, w * 0.08f, Offset(w * 0.5f, h * 0.67f))
            }
            1 -> { // speaker
                val p = Path().apply {
                    moveTo(w * 0.1f, h * 0.38f); lineTo(w * 0.3f, h * 0.38f); lineTo(w * 0.52f, h * 0.18f)
                    lineTo(w * 0.52f, h * 0.82f); lineTo(w * 0.3f, h * 0.62f); lineTo(w * 0.1f, h * 0.62f); close()
                }
                drawPath(p, c)
                drawArc(c, -50f, 100f, false, Offset(w * 0.42f, h * 0.3f), Size(w * 0.4f, h * 0.4f), style = stroke)
                drawArc(c, -50f, 100f, false, Offset(w * 0.4f, h * 0.15f), Size(w * 0.58f, h * 0.7f), style = stroke)
            }
            2 -> { // chart
                drawLine(c, Offset(w * 0.12f, h * 0.85f), Offset(w * 0.9f, h * 0.85f), w * 0.07f)
                drawLine(c, Offset(w * 0.12f, h * 0.15f), Offset(w * 0.12f, h * 0.85f), w * 0.07f)
                val p = Path().apply {
                    moveTo(w * 0.2f, h * 0.65f); lineTo(w * 0.4f, h * 0.45f); lineTo(w * 0.58f, h * 0.58f); lineTo(w * 0.85f, h * 0.25f)
                }
                drawPath(p, c, style = stroke)
            }
            else -> { // chip (device)
                drawRoundRect(c, Offset(w * 0.25f, h * 0.25f), Size(w * 0.5f, h * 0.5f), androidx.compose.ui.geometry.CornerRadius(w * 0.06f), style = stroke)
                for (i in 0..2) {
                    val y = h * (0.35f + i * 0.15f)
                    drawLine(c, Offset(w * 0.08f, y), Offset(w * 0.25f, y), w * 0.07f)
                    drawLine(c, Offset(w * 0.75f, y), Offset(w * 0.92f, y), w * 0.07f)
                }
            }
        }
    }
}
