package com.example.glimpse.ui.main

import android.graphics.RenderEffect as AndroidRenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.asImageBitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.glimpse.R

/*
 * Liquid glass for the preview UI (matches mockup v8).
 *
 * 1. GlassRoot paints the wallpaper once behind the whole screen.
 * 2. Each GlassSurface paints the same wallpaper again, shifted so it lines up,
 *    inside its own shape. Near the edges that copy is bent by a
 *    magnifier shader (Android 13+), so the glass looks like curved glass.
 * 3. A soft white haze along every edge and a thin light border finish the rim.
 * Below Android 13 there is no magnifier; the glass is clear with the hazy rim only.
 */

val GlassCoral = Color(0xFFFF9A7A)
val GlassMint = Color(0xFF7FF0DC)
val GlassSky = Color(0xFF9CC4FF)
val GlassSand = Color(0xFFFFE9A6)

/** Secondary text: the mockup's ink color at 66% opacity. */
val TextMuted = Color(0xFFF5F6FA).copy(alpha = 0.82f)

/** The mockup is designed on a 270dp-wide screen. The whole UI is scaled to that width. */
private val DesignWidth = 270.dp

/** Largest enlargement. Wider screens (landscape, tablets) keep this size and gain space instead. */
private const val MaxScale = 1.6f

/** The device's own density, for screens that should not be enlarged. */
val LocalBaseDensity = compositionLocalOf<Density?> { null }

/** Soft dark shadow behind text, so it stays readable on the bright parts of the wallpaper. */
private val GlassTextStyle = TextStyle(
    color = Color(0xFFF5F6FA),
    shadow = Shadow(color = Color.Black.copy(alpha = 0.6f), offset = Offset(0f, 1f), blurRadius = 6f),
)

/**
 * How much the wallpaper is darkened (0 = as drawn, 1 = black). The ribbons are bright,
 * so a little dimming keeps the light text readable everywhere.
 */
private const val WallpaperDim = 0.30f

/**
 * Extra shade inside every glass surface, on top of the dimmed wallpaper (0 = fully clear).
 * It keeps the glass look but gives the text on cards and buttons a calmer background.
 */
private const val GlassShade = 0.12f

/** The mockup wallpaper image (res/drawable-nodpi/glimpse_wallpaper.webp). */
val LocalWallpaper = compositionLocalOf<ImageBitmap?> { null }

private val rimBrush = Brush.verticalGradient(
    listOf(
        Color.White.copy(alpha = 0.8f),
        Color.White.copy(alpha = 0.1f),
        Color.White.copy(alpha = 0.4f),
    )
)

/** Size of the wallpaper area, shared by every glass surface below the root. */
val LocalGlassRootSize = compositionLocalOf<State<Size>> { mutableStateOf(Size.Zero) }

/** Loads the mockup wallpaper image from res/drawable-nodpi. Returns null if it cannot be read. */
private fun loadWallpaper(context: android.content.Context): ImageBitmap? = try {
    BitmapFactory.decodeResource(context.resources, R.drawable.glimpse_wallpaper)?.asImageBitmap()
} catch (e: Exception) {
    null
}

/**
 * Paints the screen background and enlarges the UI so a phone in portrait is laid out like the
 * 270dp-wide mockup. The enlargement is capped at [MaxScale], so landscape and tablets do not
 * blow the UI up; there the content is a centred column instead.
 */
@Composable
fun GlassRoot(content: @Composable BoxScope.() -> Unit) {
    val sizeState = remember { mutableStateOf(Size.Zero) }
    val context = LocalContext.current
    val wallpaper = remember(context) { loadWallpaper(context) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val base = LocalDensity.current
        val scale = (maxWidth / DesignWidth).coerceIn(1f, MaxScale)
        CompositionLocalProvider(
            LocalBaseDensity provides base,
            // Only the density is scaled. sp already follows density, so fontScale stays as it is.
            LocalDensity provides Density(base.density * scale, base.fontScale),
            LocalWallpaper provides wallpaper,
            LocalGlassRootSize provides sizeState,
            // Plain text style: no fixed line height, so text sits in the middle of its box.
            LocalTextStyle provides GlassTextStyle,
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .onSizeChanged { sizeState.value = Size(it.width.toFloat(), it.height.toFloat()) }
                    .drawBehind { drawGlassWallpaper(size, wallpaper) }
            ) {
                content()
            }
        }
    }
}

/**
 * A fully transparent liquid glass surface with rounded-square corners.
 * The centre is clear. Near every edge and corner the backdrop bends like a magnifier
 * (Android 13+) and a soft white haze fades in, so the glass looks curved.
 * Pass a very large [radius] (for example 999.dp) for a circle.
 */
@Composable
fun GlassSurface(
    modifier: Modifier = Modifier,
    radius: Dp = 20.dp,
    tint: Color = Color.Transparent,
    contentAlignment: Alignment = Alignment.TopStart,
    content: @Composable BoxScope.() -> Unit,
) {
    val rootSize by LocalGlassRootSize.current
    val wallpaper = LocalWallpaper.current
    val density = LocalDensity.current
    val shape = RoundedCornerShape(radius)
    var origin by remember { mutableStateOf(Offset.Zero) }
    var sizePx by remember { mutableStateOf(Size.Zero) }
    val radiusPx = with(density) { radius.toPx() }
    val bandPx = with(density) { 12.dp.toPx() }
    val bendPx = with(density) { 9.dp.toPx() }
    val effect = remember(sizePx.width, sizePx.height, radiusPx, bandPx, bendPx) {
        buildGlassEffect(sizePx.width, sizePx.height, radiusPx, bandPx, bendPx)
    }

    Box(
        modifier
            .onGloballyPositioned { origin = it.positionInRoot() }
            .onSizeChanged { sizePx = Size(it.width.toFloat(), it.height.toFloat()) }
            .clip(shape)
            .border(1.dp, rimBrush, shape),
        contentAlignment = contentAlignment,
    ) {
        // Backdrop: the wallpaper, shifted to line up, then bent near the edges.
        Box(
            Modifier
                .matchParentSize()
                .graphicsLayer { renderEffect = effect }
                .drawBehind {
                    translate(-origin.x, -origin.y) {
                        drawGlassWallpaper(rootSize, wallpaper)
                    }
                    drawRect(Color.Black.copy(alpha = GlassShade))
                    if (tint.alpha > 0f) drawRect(tint)
                }
        )
        // Haze: fades in toward all four edges. Where two edges meet (the corners) it adds up.
        Box(
            Modifier
                .matchParentSize()
                .drawWithCache {
                    val w = size.width
                    val h = size.height
                    val band = minOf(12.dp.toPx(), minOf(w, h) / 2f)
                    val haze = Color.White.copy(alpha = 0.26f)
                    val clear = Color.Transparent
                    val top = Brush.verticalGradient(listOf(haze, clear), startY = 0f, endY = band)
                    val bottom = Brush.verticalGradient(listOf(clear, haze), startY = h - band, endY = h)
                    val left = Brush.horizontalGradient(listOf(haze, clear), startX = 0f, endX = band)
                    val right = Brush.horizontalGradient(listOf(clear, haze), startX = w - band, endX = w)
                    onDrawBehind {
                        drawRect(top)
                        drawRect(bottom)
                        drawRect(left)
                        drawRect(right)
                    }
                }
        )
        content()
    }
}

/** Shows [content] at the device's normal size, for screens with their own full layout. */
@Composable
fun UnscaledContent(content: @Composable () -> Unit) {
    val base = LocalBaseDensity.current ?: LocalDensity.current
    CompositionLocalProvider(
        LocalDensity provides base,
        LocalTextStyle provides MaterialTheme.typography.bodyLarge,
        content = content,
    )
}

/**
 * Dimmed scrim with a glass sheet at the bottom.
 * - Tapping the scrim or pressing back closes the sheet (the app stays open).
 * - Taps on the sheet itself stay in the sheet.
 * - The sheet moves up with the keyboard, and scrolls if the screen is short.
 */
@Composable
fun GlassSheetOverlay(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    BackHandler(onBack = onDismiss)
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .matchParentSize()
                .background(Color.Black.copy(alpha = 0.45f))
                .clickable(onClickLabel = "닫기", onClick = onDismiss)
                .semantics { contentDescription = "시트 닫기" }
        )
        GlassSurface(
            Modifier
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top))
                .navigationBarsPadding()
                .imePadding()
                .padding(start = 8.dp, end = 8.dp, bottom = 8.dp)
                .widthIn(max = 320.dp)
                .fillMaxWidth()
                // Swallow taps so they do not reach the scrim behind the sheet.
                .pointerInput(Unit) { detectTapGestures { } },
            radius = 28.dp,
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    Modifier
                        .size(width = 40.dp, height = 5.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(Color.White.copy(alpha = 0.6f))
                )
                content()
            }
        }
    }
}

// ---------- Wallpaper (mockup v8: 270 x 556 design, scaled to fill like "slice") ----------

/** Paints the mockup wallpaper image, covering the area like CSS "cover". Falls back to drawn ribbons. */
fun DrawScope.drawGlassWallpaper(target: Size, image: ImageBitmap?) {
    if (target.width <= 0f || target.height <= 0f) return
    if (image == null) {
        drawProceduralWallpaper(target)
        drawRect(Color.Black.copy(alpha = WallpaperDim), size = target)
        return
    }
    val s = maxOf(target.width / image.width, target.height / image.height)
    val ox = (target.width - image.width * s) / 2f
    val oy = (target.height - image.height * s) / 2f
    scale(s, s, pivot = Offset.Zero) {
        drawImage(image, topLeft = Offset(ox / s, oy / s))
    }
    drawRect(Color.Black.copy(alpha = WallpaperDim), size = target)
}

fun DrawScope.drawProceduralWallpaper(target: Size) {
    if (target.width <= 0f || target.height <= 0f) return
    val s = maxOf(target.width / 270f, target.height / 556f)
    val ox = (target.width - 270f * s) / 2f
    val oy = (target.height - 556f * s) / 2f
    fun p(x: Float, y: Float) = Offset(ox + x * s, oy + y * s)

    drawRect(Color(0xFF060608), size = target)

    // Warm light in the upper right.
    val glow = p(236f, 54f)
    drawCircle(
        brush = Brush.radialGradient(listOf(Color(0x38FFD9B8), Color.Transparent), center = glow, radius = 120f * s),
        radius = 120f * s,
        center = glow,
    )

    ribbon(cubic(p(-40f, 160f), p(60f, -10f), p(150f, 300f), p(320f, 120f)),
        listOf(Color(0xFFFF5E3A), Color(0xFFFFB347), Color(0xFFFFE9A6)), 92f * s, target, 0.95f)
    ribbon(cubic(p(-40f, 420f), p(50f, 300f), p(170f, 560f), p(320f, 380f)),
        listOf(Color(0xFF2EE6C5), Color(0xFF4FB3FF), Color(0xFF5F8BFF)), 80f * s, target, 0.9f)
    ribbon(cubic(p(-40f, 300f), p(80f, 220f), p(160f, 380f), p(320f, 280f)),
        listOf(Color(0xFFFF7AC8), Color(0xFFFFB3A0)), 56f * s, target, 0.85f)
    ribbon(cubic(p(-40f, 520f), p(40f, 420f), p(140f, 500f), p(320f, 430f)),
        listOf(Color(0xFFFFE9A6), Color(0xFFFF7A5C)), 34f * s, target, 0.8f)

    // Thin bright lines running along the ribbons.
    drawPath(cubic(p(-40f, 150f), p(60f, -20f), p(150f, 290f), p(320f, 110f)), Color.White.copy(alpha = 0.7f), style = Stroke(width = 1.2f * s))
    drawPath(cubic(p(-40f, 430f), p(50f, 310f), p(170f, 570f), p(320f, 390f)), Color.White.copy(alpha = 0.6f), style = Stroke(width = 1f * s))
    drawPath(cubic(p(-40f, 292f), p(80f, 212f), p(160f, 372f), p(320f, 272f)), Color.White.copy(alpha = 0.45f), style = Stroke(width = 0.9f * s))
    drawPath(cubic(p(-40f, 512f), p(40f, 412f), p(140f, 492f), p(320f, 422f)), Color.White.copy(alpha = 0.5f), style = Stroke(width = 0.8f * s))

    // A few sparkles.
    drawCircle(Color.White.copy(alpha = 0.8f), radius = 1.4f * s, center = p(200f, 90f))
    drawCircle(Color.White.copy(alpha = 0.7f), radius = 1f * s, center = p(60f, 230f))
    drawCircle(Color.White.copy(alpha = 0.7f), radius = 1.2f * s, center = p(230f, 370f))

    // Soft vignette toward the edges.
    drawRect(
        brush = Brush.radialGradient(
            listOf(Color.Transparent, Color(0xB3000000)),
            center = Offset(target.width / 2f, target.height / 2f),
            radius = maxOf(target.width, target.height) * 0.7f,
        ),
        size = target,
    )
}

/** Soft neon ribbon: a wide faint halo, a middle glow, then the bright core. */
private fun DrawScope.ribbon(path: Path, colors: List<Color>, width: Float, target: Size, alpha: Float) {
    val brush = Brush.horizontalGradient(colors, startX = 0f, endX = target.width)
    drawPath(path, brush = brush, alpha = alpha * 0.12f, style = Stroke(width = width * 2.4f, cap = StrokeCap.Round))
    drawPath(path, brush = brush, alpha = alpha * 0.22f, style = Stroke(width = width * 1.5f, cap = StrokeCap.Round))
    drawPath(path, brush = brush, alpha = alpha * 0.9f, style = Stroke(width = width, cap = StrokeCap.Round))
}

private fun cubic(a: Offset, b: Offset, c: Offset, d: Offset): Path =
    Path().apply {
        moveTo(a.x, a.y)
        cubicTo(b.x, b.y, c.x, c.y, d.x, d.y)
    }

// ---------- Glass effects ----------

/** The magnifier needs Android 13+. Below that the glass is simply clear with a hazy rim. */
private fun buildGlassEffect(
    width: Float,
    height: Float,
    radiusPx: Float,
    bandPx: Float,
    bendPx: Float,
): androidx.compose.ui.graphics.RenderEffect? {
    if (Build.VERSION.SDK_INT < 33 || width <= 0f || height <= 0f) return null
    return lensEffect(width, height, radiusPx, bandPx, bendPx).asComposeRenderEffect()
}

@RequiresApi(33)
private fun lensEffect(width: Float, height: Float, radiusPx: Float, bandPx: Float, bendPx: Float): AndroidRenderEffect {
    val shader = RuntimeShader(LENS_SKSL)
    shader.setFloatUniform("size", width, height)
    shader.setFloatUniform("radius", minOf(radiusPx, minOf(width, height) / 2f))
    shader.setFloatUniform("band", minOf(bandPx, minOf(width, height) / 2f))
    shader.setFloatUniform("bend", bendPx)
    return AndroidRenderEffect.createRuntimeShaderEffect(shader, "content")
}

/**
 * Magnifier along the rim of a rounded rectangle. Inside the band next to any edge or
 * corner, each pixel is read from further inside, more strongly the closer it is to the rim.
 * The middle of the glass is left exactly as it is, so it stays fully clear.
 */
private const val LENS_SKSL = """
uniform shader content;
uniform float2 size;
uniform float radius;
uniform float band;
uniform float bend;

float box(float2 p, float2 b, float r) {
    float2 q = abs(p) - b + float2(r, r);
    return length(max(q, float2(0.0, 0.0))) + min(max(q.x, q.y), 0.0) - r;
}

half4 main(float2 coord) {
    float2 c = size * 0.5;
    float2 p = coord - c;
    float inside = -box(p, c, radius);
    float t = clamp(1.0 - inside / band, 0.0, 1.0);
    t = t * t;
    float2 n = float2(
        box(p + float2(1.0, 0.0), c, radius) - box(p - float2(1.0, 0.0), c, radius),
        box(p + float2(0.0, 1.0), c, radius) - box(p - float2(0.0, 1.0), c, radius));
    float len = length(n);
    if (len > 0.0001) { n = n / len; } else { n = float2(0.0, 0.0); }
    return content.eval(coord - n * bend * t);
}
"""

// ---------- App icon ----------

/** The Glimpse app mark: a squircle with silk ribbons, a glass frame and a spark. */
@Composable
fun GlimpseAppIcon(size: Dp = 40.dp) {
    Canvas(Modifier.size(size).clip(RoundedCornerShape(percent = 28))) {
        val u = this.size.minDimension / 64f
        fun q(x: Float, y: Float) = Offset(x * u, y * u)
        val w = 64f * u
        drawRect(Brush.linearGradient(listOf(Color(0xFF1C1E2B), Color(0xFF040508)), start = Offset.Zero, end = Offset(w, w)))
        drawPath(
            cubic(q(-6f, 16f), q(14f, -4f), q(28f, 40f), q(70f, 14f)),
            Brush.horizontalGradient(listOf(Color(0xFFFF5E3A), Color(0xFFFFB347), Color(0xFFFFE9A6)), 0f, w),
            style = Stroke(width = 15f * u, cap = StrokeCap.Round),
        )
        drawPath(
            cubic(q(-6f, 52f), q(10f, 36f), q(30f, 62f), q(70f, 40f)),
            Brush.horizontalGradient(listOf(Color(0xFF2EE6C5), Color(0xFF4FB3FF)), 0f, w),
            style = Stroke(width = 12f * u, cap = StrokeCap.Round),
        )
        drawPath(
            cubic(q(-6f, 34f), q(18f, 24f), q(30f, 44f), q(70f, 30f)),
            Brush.horizontalGradient(listOf(Color(0xFFFF7AC8), Color(0xFFFFB3A0)), 0f, w),
            style = Stroke(width = 8f * u, cap = StrokeCap.Round),
        )
        drawRoundRect(
            color = Color.White.copy(alpha = 0.12f),
            topLeft = q(13f, 14f),
            size = Size(38f * u, 36f * u),
            cornerRadius = CornerRadius(11f * u),
        )
        drawRoundRect(
            color = Color.White.copy(alpha = 0.75f),
            topLeft = q(13f, 14f),
            size = Size(38f * u, 36f * u),
            cornerRadius = CornerRadius(11f * u),
            style = Stroke(width = 1.2f * u),
        )
        val spark = Path().apply {
            moveTo(32f * u, 22f * u)
            quadraticTo(33.4f * u, 30.6f * u, 42f * u, 32f * u)
            quadraticTo(33.4f * u, 33.4f * u, 32f * u, 42f * u)
            quadraticTo(30.6f * u, 33.4f * u, 22f * u, 32f * u)
            quadraticTo(30.6f * u, 30.6f * u, 32f * u, 22f * u)
            close()
        }
        drawPath(spark, Color.White)
    }
}

// ---------- Line icons ----------

enum class LineIcon { Home, Photo, Bell, Users, User, Back, Chevron, Camera, Check, Plus, Edit, Lock, Logout, Trash }

/** Thin outline icon drawn on a 24-unit grid, like the mockup icons. */
@Composable
fun LineIconView(icon: LineIcon, color: Color, size: Dp = 22.dp, modifier: Modifier = Modifier) {
    Canvas(modifier.size(size)) {
        scale(this.size.minDimension / 24f, pivot = Offset.Zero) {
            drawLineIcon(icon, color)
        }
    }
}

private fun DrawScope.drawLineIcon(icon: LineIcon, color: Color) {
    val stroke = Stroke(width = 1.7f, cap = StrokeCap.Round, join = StrokeJoin.Round)
    when (icon) {
        LineIcon.Home -> drawPath(
            Path().apply {
                moveTo(3f, 11f); lineTo(12f, 4f); lineTo(21f, 11f); lineTo(21f, 20f)
                quadraticTo(21f, 21f, 20f, 21f); lineTo(15f, 21f); lineTo(15f, 15f); lineTo(9f, 15f)
                lineTo(9f, 21f); lineTo(4f, 21f); quadraticTo(3f, 21f, 3f, 20f); close()
            },
            color, style = stroke,
        )
        LineIcon.Photo -> {
            drawRoundRect(color, topLeft = Offset(3f, 4f), size = Size(18f, 16f), cornerRadius = CornerRadius(3f), style = stroke)
            drawCircle(color, radius = 2f, center = Offset(9f, 10f), style = stroke)
            drawPath(Path().apply { moveTo(21f, 16f); lineTo(16f, 11f); lineTo(8f, 20f) }, color, style = stroke)
        }
        LineIcon.Bell -> {
            drawPath(
                Path().apply {
                    moveTo(6f, 16f); lineTo(6f, 11f)
                    arcTo(Rect(6f, 5f, 18f, 17f), 180f, 180f, false)
                    lineTo(18f, 16f); lineTo(20f, 18f); lineTo(4f, 18f); close()
                },
                color, style = stroke,
            )
            drawArc(color, startAngle = 0f, sweepAngle = 180f, useCenter = false, topLeft = Offset(10f, 18f), size = Size(4f, 4f), style = stroke)
        }
        LineIcon.Users -> {
            drawCircle(color, radius = 3.5f, center = Offset(9f, 8f), style = stroke)
            drawPath(Path().apply { moveTo(3f, 20f); arcTo(Rect(3f, 14f, 15f, 26f), 180f, 180f, false) }, color, style = stroke)
            drawCircle(color, radius = 2.5f, center = Offset(17f, 9f), style = stroke)
            drawPath(Path().apply { moveTo(16f, 14.5f); quadraticTo(21f, 14.5f, 21f, 19f) }, color, style = stroke)
        }
        LineIcon.User -> {
            drawCircle(color, radius = 4f, center = Offset(12f, 8f), style = stroke)
            drawPath(Path().apply { moveTo(4f, 21f); arcTo(Rect(4f, 13f, 20f, 29f), 180f, 180f, false) }, color, style = stroke)
        }
        LineIcon.Back -> drawPath(Path().apply { moveTo(15f, 6f); lineTo(9f, 12f); lineTo(15f, 18f) }, color, style = stroke)
        LineIcon.Chevron -> drawPath(Path().apply { moveTo(9f, 6f); lineTo(15f, 12f); lineTo(9f, 18f) }, color, style = stroke)
        LineIcon.Camera -> {
            drawPath(
                Path().apply {
                    moveTo(4f, 8f); lineTo(7f, 8f); lineTo(9f, 5f); lineTo(15f, 5f); lineTo(17f, 8f)
                    lineTo(20f, 8f); lineTo(20f, 19f); lineTo(4f, 19f); close()
                },
                color, style = stroke,
            )
            drawCircle(color, radius = 3.5f, center = Offset(12f, 13.5f), style = stroke)
        }
        LineIcon.Check -> drawPath(Path().apply { moveTo(5f, 12.5f); lineTo(9.5f, 17f); lineTo(19f, 7.5f) }, color, style = stroke)
        LineIcon.Plus -> drawPath(Path().apply { moveTo(12f, 5f); lineTo(12f, 19f); moveTo(5f, 12f); lineTo(19f, 12f) }, color, style = stroke)
        LineIcon.Edit -> drawPath(
            Path().apply {
                moveTo(4f, 20f); lineTo(8f, 20f); lineTo(19f, 9f); lineTo(15f, 5f); lineTo(4f, 16f); close()
            },
            color, style = stroke,
        )
        LineIcon.Lock -> {
            drawRoundRect(color, topLeft = Offset(5f, 11f), size = Size(14f, 10f), cornerRadius = CornerRadius(2.5f), style = stroke)
            drawPath(
                Path().apply {
                    moveTo(8f, 11f); lineTo(8f, 8f); quadraticTo(8f, 4f, 12f, 4f); quadraticTo(16f, 4f, 16f, 8f); lineTo(16f, 11f)
                },
                color, style = stroke,
            )
        }
        LineIcon.Logout -> drawPath(
            Path().apply {
                moveTo(9f, 4f); lineTo(5f, 4f); lineTo(5f, 20f); lineTo(9f, 20f)
                moveTo(15f, 8f); lineTo(19f, 12f); lineTo(15f, 16f)
                moveTo(19f, 12f); lineTo(9f, 12f)
            },
            color, style = stroke,
        )
        LineIcon.Trash -> drawPath(
            Path().apply {
                moveTo(4f, 7f); lineTo(20f, 7f)
                moveTo(9f, 7f); lineTo(9f, 4f); lineTo(15f, 4f); lineTo(15f, 7f)
                moveTo(6f, 7f); lineTo(7f, 20f); lineTo(17f, 20f); lineTo(18f, 7f)
            },
            color, style = stroke,
        )
    }
}
