package com.example.glimpse.ui.main

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.glimpse.ui.photo.RemoteThumbnail
import com.example.glimpse.ui.theme.TextPrimary

/** Liquid glass card with 26dp corners. Nothing is opaque: the wallpaper shows through. */
@Composable
fun RaisedCard(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, content: @Composable () -> Unit) {
    val tap = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier
    GlassSurface(modifier.then(tap), radius = 20.dp) {
        content()
    }
}

/** Glass button in a pill shape. Mockup size: 34dp high, or 28dp when [compact]. */
@Composable
fun RaisedButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = true,
    enabled: Boolean = true,
    compact: Boolean = false,
) {
    GlassSurface(
        modifier
            .height(if (compact) 28.dp else 34.dp)
            .alpha(if (enabled) 1f else 0.45f)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        radius = 12.dp,
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            fontSize = if (compact) 11.5.sp else 12.5.sp,
            fontWeight = if (primary) FontWeight.Bold else FontWeight.SemiBold,
            color = TextPrimary,
            modifier = Modifier.padding(horizontal = if (compact) 11.dp else 14.dp),
        )
    }
}

/**
 * Profile circle. With a photo it shows the photo. Without one it is a glass circle
 * with the first letter of the name.
 */
@Composable
fun Avatar(name: String, size: Int = 34, photo: ImageBitmap? = null, onClick: (() -> Unit)? = null) {
    val tap = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier
    if (photo != null) {
        Image(
            bitmap = photo,
            contentDescription = "프로필 사진",
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(size.dp).clip(CircleShape).then(tap),
        )
    } else {
        GlassSurface(
            Modifier.size(size.dp).then(tap),
            radius = 999.dp,
            contentAlignment = Alignment.Center,
        ) {
            Text(
                name.take(1),
                color = TextPrimary,
                fontWeight = FontWeight.SemiBold,
                fontSize = (size * 0.38f).sp,
            )
        }
    }
}

/** A photo slot shown as a square glass box (photos are shown as empty glass in preview). */
@Composable
fun PhotoTile(photo: DemoPhoto, modifier: Modifier = Modifier) {
    GlassSurface(modifier, radius = 14.dp) {}
}

/** Three glass photo boxes stacked and tilted slightly, like the album cover in the mockup. */
@Composable
fun AlbumStack(photos: List<DemoPhoto>) {
    val angles = listOf(-8f, 4f, -2f)
    Box(Modifier.width(96.dp).height(70.dp)) {
        repeat(3) { i ->
            GlassSurface(
                Modifier
                    .offset(x = (i * 22).dp, y = (6 + if (i % 2 == 0) 0 else 2).dp)
                    .size(46.dp, 56.dp)
                    .graphicsLayer { rotationZ = angles[i] },
                radius = 12.dp,
            ) {
                photos.getOrNull(i)?.let { photo ->
                    RemoteThumbnail(photo.label, photo.url, "앨범 표지", Modifier.size(46.dp, 56.dp))
                }
            }
        }
    }
}

/**
 * Rounded donut chart drawn as a glass tube with round ends and a faint track.
 * It always shows, even with no photos.
 */
@Composable
fun DonutChart(
    parts: List<Pair<Int, Color>>,
    centerTop: String,
    centerBottom: String,
    size: Dp = 104.dp,
) {
    val total = parts.sumOf { it.first }
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(size)) {
            val stroke = 13.dp.toPx()
            val inset = stroke / 2 + 4.dp.toPx()
            val arc = Size(this.size.width - inset * 2, this.size.height - inset * 2)
            val topLeft = Offset(inset, inset)
            drawArc(
                color = Color.White.copy(alpha = 0.10f), startAngle = -90f, sweepAngle = 360f, useCenter = false,
                topLeft = topLeft, size = arc, style = Stroke(width = stroke),
            )
            if (total == 0) return@Canvas
            var start = -90f
            parts.forEach { (value, color) ->
                val sweep = 360f * value / total
                if (sweep > 6f) {
                    drawArc(
                        color = color, startAngle = start + 3f, sweepAngle = sweep - 6f, useCenter = false,
                        topLeft = topLeft, size = arc, style = Stroke(width = stroke, cap = StrokeCap.Round),
                    )
                }
                start += sweep
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(centerTop, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
            Text(centerBottom, fontSize = 10.sp, color = TextMuted)
        }
    }
}

/**
 * Capsule bars with month labels. Each bar has a faint full-height track, and only the
 * coloured part shows the count, so a month with no photos is an empty track.
 * The highest month is coral, the rest are mint.
 */
@Composable
fun BarChart(bars: List<Pair<String, Int>>) {
    val max = (bars.maxOfOrNull { it.second } ?: 1).coerceAtLeast(1)
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        bars.forEach { (label, value) ->
            val isTop = value == max && value > 0
            Column(
                Modifier
                    .weight(1f)
                    .semantics(mergeDescendants = true) { contentDescription = "$label 사진 ${value}장" },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Box(
                    Modifier
                        .widthIn(max = 22.dp)
                        .fillMaxWidth()
                        .height(78.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .background(Color.White.copy(alpha = 0.10f)),
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    if (value > 0) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .fillMaxHeight(value.toFloat() / max)
                                .clip(RoundedCornerShape(7.dp))
                                .background(
                                    Brush.verticalGradient(
                                        if (isTop) listOf(GlassCoral.copy(alpha = 0.98f), GlassCoral.copy(alpha = 0.45f))
                                        else listOf(GlassMint.copy(alpha = 0.95f), GlassMint.copy(alpha = 0.45f))
                                    )
                                ),
                        )
                    }
                }
                Text(label, fontSize = 9.sp, color = TextMuted, maxLines = 1)
            }
        }
    }
}

/** A thin light line between list rows. */
@Composable
fun ListDivider() {
    Box(Modifier.fillMaxWidth().height(0.5.dp).background(Color.White.copy(alpha = 0.2f)))
}

/** Large page title, like "앨범" or "내 정보" in the mockup. */
@Composable
fun PageTitle(text: String) {
    Text(text, fontSize = 27.sp, fontWeight = FontWeight.Bold, color = TextPrimary)
}

@Composable
fun SectionTitle(text: String, trailing: String? = null) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary, modifier = Modifier.weight(1f))
        if (trailing != null) {
            Text(trailing, fontSize = 12.sp, color = TextMuted)
        }
    }
}

/** Screen header: a round glass back button on the left and a centered title. */
@Composable
fun ScreenHeader(title: String, onBack: (() -> Unit)? = null) {
    Box(
        Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = TextPrimary)
        if (onBack != null) {
            GlassSurface(
                Modifier
                    .align(Alignment.CenterStart)
                    .size(34.dp)
                    .clickable(role = Role.Button, onClick = onBack)
                    .semantics { contentDescription = "뒤로" },
                radius = 999.dp,
                contentAlignment = Alignment.Center,
            ) {
                LineIconView(LineIcon.Back, TextPrimary, size = 16.dp)
            }
        }
    }
}

/** Glass text field. Shows [placeholder] while empty. */
@Composable
fun GlassField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    password: Boolean = false,
) {
    GlassSurface(
        modifier.fillMaxWidth().height(44.dp),
        radius = 12.dp,
        contentAlignment = Alignment.CenterStart,
    ) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = TextStyle(color = TextPrimary, fontSize = 14.sp),
            visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp)
                .semantics { contentDescription = placeholder },
            decorationBox = { inner ->
                if (value.isEmpty()) {
                    Text(placeholder, fontSize = 14.sp, color = TextMuted)
                }
                inner()
            },
        )
    }
}

/** White check circle used to mark a selected photo. */
@Composable
fun SelectTick(modifier: Modifier = Modifier) {
    Box(
        modifier.size(20.dp).clip(CircleShape).background(Color.White),
        contentAlignment = Alignment.Center,
    ) {
        LineIconView(LineIcon.Check, Color(0xFF09090C), size = 12.dp)
    }
}
