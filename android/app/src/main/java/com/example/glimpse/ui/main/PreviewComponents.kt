package com.example.glimpse.ui.main

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.glimpse.ui.theme.*

/** Dark raised card: a soft shadow and a thin light edge give it depth. */
@Composable
fun RaisedCard(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, content: @Composable () -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    val tap = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier
    Box(
        modifier
            .shadow(14.dp, shape, ambientColor = Color.Black, spotColor = Color.Black)
            .clip(shape)
            .background(Ink2)
            .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.12f), Ink3)), shape)
            .then(tap)
    ) {
        content()
    }
}

/** Compact button (44dp high). Primary is the violet gradient; secondary is a dark raised pill. */
@Composable
fun RaisedButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = true,
    enabled: Boolean = true,
) {
    val shape = RoundedCornerShape(14.dp)
    val fill = if (primary) Brush.linearGradient(listOf(VioletLight, Violet, VioletDeep)) else Brush.verticalGradient(listOf(Ink3, Ink2))
    Box(
        modifier
            .height(44.dp)
            .graphicsLayer { alpha = if (enabled) 1f else 0.45f }
            .shadow(if (primary) 10.dp else 4.dp, shape, ambientColor = VioletDeep, spotColor = VioletDeep)
            .clip(shape)
            .background(fill)
            .border(1.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.3f), Color.Transparent)), shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge, color = if (primary) TextPrimary else TextMuted)
    }
}

@Composable
fun Avatar(name: String, size: Int = 44, onClick: (() -> Unit)? = null) {
    val tap = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier
    Box(
        Modifier
            .size(size.dp)
            .shadow(8.dp, CircleShape, ambientColor = Color.Black, spotColor = Color.Black)
            .clip(CircleShape)
            .background(Brush.linearGradient(listOf(VioletLight, VioletDeep)))
            .then(tap),
        contentAlignment = Alignment.Center,
    ) {
        Text(name.take(1), color = TextPrimary, fontWeight = FontWeight.Medium, fontSize = (size * 0.42f).sp)
    }
}

@Composable
fun PhotoTile(photo: DemoPhoto, modifier: Modifier = Modifier) {
    Box(
        modifier
            .clip(RoundedCornerShape(14.dp))
            .background(Brush.linearGradient(listOf(photo.color, photo.color.copy(alpha = 0.4f), Ink1))),
        contentAlignment = Alignment.BottomStart,
    ) {
        Text(photo.label, style = MaterialTheme.typography.labelSmall, color = TextPrimary,
            modifier = Modifier.padding(8.dp))
    }
}

/** Five photos stacked and tilted slightly, like prints on a table. */
@Composable
fun AlbumStack(photos: List<DemoPhoto>) {
    val angles = listOf(-9f, 6f, -4f, 8f, -6f)
    Box(Modifier.width(118.dp).height(92.dp)) {
        photos.take(5).forEachIndexed { i, photo ->
            PhotoTile(
                photo,
                Modifier
                    .offset(x = (i * 13).dp, y = if (i % 2 == 0) 4.dp else 0.dp)
                    .size(64.dp, 84.dp)
                    .graphicsLayer { rotationZ = angles[i] }
                    .shadow(8.dp, RoundedCornerShape(14.dp), ambientColor = Color.Black, spotColor = Color.Black),
            )
        }
    }
}

/** Donut chart with a darker ring underneath to look raised. */
@Composable
fun DonutChart(parts: List<Pair<Int, Color>>, centerTop: String, centerBottom: String) {
    val total = parts.sumOf { it.first }.coerceAtLeast(1)
    Box(Modifier.size(180.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = 26.dp.toPx()
            val inset = stroke / 2 + 10.dp.toPx()
            val arcSize = Size(size.width - inset * 2, size.height - inset * 2)
            val topLeft = Offset(inset, inset)
            drawArc(
                color = Color.Black.copy(alpha = 0.5f), startAngle = 0f, sweepAngle = 360f, useCenter = false,
                topLeft = topLeft + Offset(0f, 10.dp.toPx()), size = arcSize, style = Stroke(width = stroke),
            )
            if (parts.sumOf { it.first } == 0) {
                // No photos yet: show an empty track so the chart still appears.
                drawArc(
                    color = Ink3, startAngle = 0f, sweepAngle = 360f, useCenter = false,
                    topLeft = topLeft, size = arcSize, style = Stroke(width = stroke),
                )
            }
            var start = -90f
            parts.forEach { (value, color) ->
                val sweep = 360f * value / total
                if (sweep > 2f) {
                    drawArc(
                        color = color, startAngle = start, sweepAngle = sweep - 2f, useCenter = false,
                        topLeft = topLeft, size = arcSize, style = Stroke(width = stroke),
                    )
                }
                start += sweep
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(centerTop, style = MaterialTheme.typography.titleLarge)
            Text(centerBottom, style = MaterialTheme.typography.bodySmall, color = TextMuted)
        }
    }
}

/** Vertical bars with gradient fill and a shadow for depth. */
@Composable
fun BarChart(bars: List<Pair<String, Int>>) {
    val max = (bars.maxOfOrNull { it.second } ?: 1).coerceAtLeast(1)
    Row(
        Modifier.fillMaxWidth().height(160.dp),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.SpaceEvenly,
    ) {
        bars.forEach { (label, value) ->
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("$value", style = MaterialTheme.typography.labelSmall, color = TextMuted)
                Spacer(Modifier.height(4.dp))
                Box(
                    Modifier
                        .width(18.dp)
                        .height((110f * value / max).coerceAtLeast(4f).dp)
                        .shadow(8.dp, RoundedCornerShape(6.dp), ambientColor = VioletDeep, spotColor = VioletDeep)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Brush.verticalGradient(listOf(VioletLight, Violet, VioletDeep)))
                )
                Spacer(Modifier.height(6.dp))
                Text(label, style = MaterialTheme.typography.labelSmall, color = TextMuted)
            }
        }
    }
}

@Composable
fun SectionTitle(text: String, trailing: String? = null) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
        if (trailing != null) {
            Text(trailing, style = MaterialTheme.typography.labelLarge, color = TextMuted)
        }
    }
}

@Composable
fun ScreenHeader(title: String, onBack: (() -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            TextButton(onClick = onBack) { Text("뒤로", color = VioletLight) }
        }
        Text(title, style = MaterialTheme.typography.titleLarge)
    }
}
