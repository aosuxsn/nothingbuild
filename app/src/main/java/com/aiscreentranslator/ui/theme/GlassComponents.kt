package com.aiscreentranslator.ui.theme

import android.graphics.Paint as AndroidPaint
import android.graphics.RectF as AndroidRectF
import android.graphics.RuntimeShader
import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.aiscreentranslator.service.overlay.LiquidGlassRenderer
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

private data class AuroraBlob(
    val dark: Color,
    val light: Color,
    val darkAlpha: Float,
    val lightAlpha: Float,
    val cx: Float,      // base centre (fraction of width)
    val cy: Float,      // base centre (fraction of height)
    val ax: Float,      // horizontal drift amplitude (fraction of width)
    val ay: Float,      // vertical drift amplitude (fraction of height)
    val kx: Int,        // integer drift frequencies => the animation loops seamlessly
    val ky: Int,
    val radius: Float,  // fraction of the longest screen side
    val shift: Float    // phase offset
)

private val AuroraBlobs = listOf(
    AuroraBlob(Color(0xFF8B5CF6), Color(0xFFA78BFA), 0.40f, 0.46f, 0.14f, 0.10f, 0.10f, 0.06f, 1, 2, 0.46f, 0.0f),   // violet
    AuroraBlob(Color(0xFF22D3EE), Color(0xFF38BDF8), 0.28f, 0.40f, 0.90f, 0.26f, 0.08f, 0.09f, 2, 1, 0.42f, 1.3f),   // cyan / sky
    AuroraBlob(Color(0xFFF472B6), Color(0xFFF9A8D4), 0.26f, 0.46f, 0.72f, 0.60f, 0.12f, 0.07f, 1, 1, 0.40f, 2.4f),   // pink
    AuroraBlob(Color(0xFF3B82F6), Color(0xFF93C5FD), 0.34f, 0.40f, 0.10f, 0.72f, 0.10f, 0.08f, 2, 3, 0.44f, 3.6f),   // blue
    AuroraBlob(Color(0xFF34D399), Color(0xFF6EE7B7), 0.18f, 0.34f, 0.62f, 0.95f, 0.14f, 0.05f, 1, 2, 0.38f, 4.8f)    // mint
)

private data class AuroraStar(
    val x: Float,
    val y: Float,
    val radiusDp: Float,
    val strength: Float,
    val speed: Int,
    val seed: Float
)

private fun buildAuroraStars(count: Int): List<AuroraStar> {
    val rnd = java.util.Random(20261215L) // fixed seed => same sky every launch
    return List(count) {
        AuroraStar(
            x = rnd.nextFloat(),
            y = rnd.nextFloat(),
            radiusDp = 0.6f + rnd.nextFloat() * 1.1f,
            strength = 0.35f + rnd.nextFloat() * 0.65f,
            speed = 1 + rnd.nextInt(4),
            seed = rnd.nextFloat() * 6.2831855f
        )
    }
}

private fun DrawScope.drawAuroraBackdrop(isDark: Boolean, phase: Float, stars: List<AuroraStar>) {
    val w = size.width
    val h = size.height
    if (w <= 1f || h <= 1f) return
    val maxSide = max(w, h)

    // 1. Deep gradient base (night sky / pastel dawn)
    drawRect(
        brush = Brush.verticalGradient(
            colors = if (isDark) {
                listOf(AuroraNightTop, AuroraNightMid, AuroraNightBottom)
            } else {
                listOf(AuroraDayTop, AuroraDayMid, AuroraDayBottom)
            }
        )
    )

    // 2. Soft glowing aurora clouds that drift slowly (each one is a big radial gradient fading to transparent)
    for (b in AuroraBlobs) {
        val cx = w * (b.cx + b.ax * cos(phase * b.kx + b.shift))
        val cy = h * (b.cy + b.ay * sin(phase * b.ky + b.shift))
        val r = maxSide * b.radius
        val color = if (isDark) b.dark else b.light
        val a = if (isDark) b.darkAlpha else b.lightAlpha
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(color.copy(alpha = a), color.copy(alpha = a * 0.42f), Color.Transparent),
                center = Offset(cx, cy),
                radius = r
            ),
            radius = r,
            center = Offset(cx, cy)
        )
    }

    // 3. Twinkling stars (night mode only)
    if (isDark) {
        for (st in stars) {
            val twinkle = 0.5f + 0.5f * sin(phase * st.speed + st.seed)
            drawCircle(
                color = Color.White.copy(alpha = ((0.14f + 0.58f * twinkle) * st.strength).coerceIn(0f, 1f)),
                radius = st.radiusDp.dp.toPx(),
                center = Offset(st.x * w, st.y * h)
            )
        }
    }

    // 4. Gentle vignette for depth
    drawRect(
        brush = Brush.radialGradient(
            colors = listOf(
                Color.Transparent,
                if (isDark) Color(0x59000008) else Color(0x14304070)
            ),
            center = Offset(w / 2f, h / 2f),
            radius = maxSide * 0.78f
        )
    )
}

/**
 * Full-screen "Aurora" app background:
 * - Night mode: deep indigo → violet → teal sky with slowly drifting glowing aurora clouds and twinkling stars.
 * - Day mode: airy pastel lavender / sky / pink / mint clouds on a soft white-blue gradient.
 * Pure Compose drawing (no AGSL), so it renders identically and smoothly on every Android version.
 */
@Composable
fun PremiumDarkBackdrop(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val lg = LocalLiquidGlass.current
    val transition = rememberInfiniteTransition(label = "auroraBackdrop")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 60000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "auroraPhase"
    )
    val stars = remember { buildAuroraStars(48) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(if (lg.isDark) AuroraNightBottom else AuroraDayBottom)
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawAuroraBackdrop(isDark = lg.isDark, phase = phase, stars = stars)
        }

        content()
    }
}

/**
 * True iOS-27 Liquid Glass card surface faithfully matching `liquid_glass.html`:
 * - Translucent glass body reacting live to `LocalLiquidGlass.current.frost` (0%..100%)
 * - Directional Fresnel specular rim (-35°) + prismatic iridescent chromatic edge dispersion
 * - Top glossy inner glass glaze + bottom internal caustic bounce + soft elevation depth
 */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 28.dp,
    borderColor: Color? = null,
    glowTint: Color = Color.Transparent,
    contentPadding: Dp = 16.dp,
    content: @Composable ColumnScope.() -> Unit
) {
    val lg = LocalLiquidGlass.current
    val shape = RoundedCornerShape(cornerRadius)

    val baseGlassColor = if (lg.isDark) Color(0xFF141B30) else Color.White
    val topAlpha = if (lg.isDark) {
        (0.36f + lg.frost * 0.46f).coerceIn(0.30f, 0.88f)
    } else {
        (0.44f + lg.frost * 0.44f).coerceIn(0.40f, 0.92f)
    }
    val bottomAlpha = (topAlpha * 0.76f).coerceIn(0.22f, 0.84f)

    // Fresnel -35° directional specular rim with subtle iridescent chromatic edge!
    val rimBrush = if (borderColor != null) {
        Brush.linearGradient(
            colors = listOf(
                Color.White.copy(alpha = if (lg.isDark) 0.75f else 0.98f),
                borderColor.copy(alpha = 0.70f),
                OrbSky.copy(alpha = 0.32f),
                Color.White.copy(alpha = if (lg.isDark) 0.38f else 0.82f)
            )
        )
    } else {
        Brush.linearGradient(
            colors = if (lg.isDark) {
                listOf(
                    Color.White.copy(alpha = 0.74f),
                    OrbSky.copy(alpha = 0.42f),
                    Color.White.copy(alpha = 0.14f),
                    OrbViolet.copy(alpha = 0.36f),
                    OrbCoral.copy(alpha = 0.26f),
                    Color.White.copy(alpha = 0.56f)
                )
            } else {
                listOf(
                    Color.White.copy(alpha = 0.99f),
                    OrbSky.copy(alpha = 0.42f),
                    Color.White.copy(alpha = 0.62f),
                    OrbCoral.copy(alpha = 0.28f),
                    OrbMint.copy(alpha = 0.28f),
                    Color.White.copy(alpha = 0.92f)
                )
            }
        )
    }

    val shadowColor = if (lg.isDark) Color(0x70000A28) else Color(0x2E102044)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .shadow(
                elevation = if (lg.isDark) 14.dp else 11.dp,
                shape = shape,
                ambientColor = shadowColor,
                spotColor = shadowColor
            )
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        baseGlassColor.copy(alpha = topAlpha),
                        baseGlassColor.copy(alpha = bottomAlpha)
                    )
                )
            )
            .background(glowTint)
            .drawWithContent {
                drawContent()
                val cr = cornerRadius.toPx()
                // Top specular glass crown glaze (inset light reflection)
                drawRoundRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            Color.White.copy(alpha = if (lg.isDark) 0.20f else 0.58f),
                            Color.Transparent
                        ),
                        startY = 0f,
                        endY = size.height * 0.36f
                    ),
                    cornerRadius = CornerRadius(cr, cr)
                )
                // Bottom internal caustic bounce (liquid_glass.html line 1338)
                drawRoundRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            Color.Transparent,
                            (borderColor ?: OrbSky).copy(alpha = if (lg.isDark) 0.14f else 0.10f),
                            Color.White.copy(alpha = if (lg.isDark) 0.16f else 0.35f)
                        ),
                        startY = size.height * 0.72f,
                        endY = size.height
                    ),
                    cornerRadius = CornerRadius(cr, cr)
                )
                // Crisp iridescent Fresnel rim
                drawRoundRect(
                    brush = rimBrush,
                    cornerRadius = CornerRadius(cr, cr),
                    style = Stroke(width = 1.4.dp.toPx())
                )
            }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(contentPadding),
            content = content
        )
    }
}

/**
 * Springy Liquid Glass interactive pill button with jelly squish physics and diagonal specular sheen sweep
 * modeled after `#btn` in `liquid_glass.html`.
 */
@Composable
fun LiquidGlassActionButton(
    text: String,
    icon: ImageVector,
    accentColors: List<Color>,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()

    val scaleX by animateFloatAsState(
        targetValue = if (pressed) 1.045f else 1f,
        animationSpec = spring(dampingRatio = 0.45f, stiffness = Spring.StiffnessMedium),
        label = "btnScaleX"
    )
    val scaleY by animateFloatAsState(
        targetValue = if (pressed) 0.91f else 1f,
        animationSpec = spring(dampingRatio = 0.45f, stiffness = Spring.StiffnessMedium),
        label = "btnScaleY"
    )

    val sheenTransition = rememberInfiniteTransition(label = "btnSheen")
    val sheenProgress by sheenTransition.animateFloat(
        initialValue = -0.6f,
        targetValue = 1.8f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 3600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "sheenPos"
    )

    val shape = RoundedCornerShape(29.dp)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(58.dp)
            .graphicsLayer {
                this.scaleX = scaleX
                this.scaleY = scaleY
            }
            .shadow(16.dp, shape, ambientColor = accentColors.first().copy(alpha = 0.48f), spotColor = accentColors.first().copy(alpha = 0.48f))
            .clip(shape)
            .background(Brush.horizontalGradient(accentColors))
            .drawBehind {
                // Top liquid specular highlight
                drawRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(Color.White.copy(alpha = 0.34f), Color.Transparent),
                        startY = 0f,
                        endY = size.height * 0.52f
                    )
                )
                // Animated diagonal liquid shimmer sweep across the pill
                val sweepX = size.width * sheenProgress
                drawRect(
                    brush = Brush.linearGradient(
                        colors = listOf(
                            Color.Transparent,
                            Color.White.copy(alpha = 0.34f),
                            Color.Transparent
                        ),
                        start = Offset(sweepX - 130f, 0f),
                        end = Offset(sweepX + 130f, size.height)
                    )
                )
            }
            .border(
                width = 1.4.dp,
                brush = Brush.linearGradient(
                    listOf(
                        Color.White.copy(alpha = 0.88f),
                        OrbSky.copy(alpha = 0.45f),
                        Color.White.copy(alpha = 0.30f),
                        Color.White.copy(alpha = 0.72f)
                    )
                ),
                shape = shape
            )
            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(imageVector = icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = text,
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

/**
 * Compact Liquid Glass gradient button (50dp) for secondary actions — sits nicely side-by-side in a Row
 * (pass `Modifier.weight(1f)`). Same springy jelly press + glossy rim as [LiquidGlassActionButton].
 */
@Composable
fun LiquidGlassPillButton(
    text: String,
    icon: ImageVector,
    accentColors: List<Color>,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.94f else 1f,
        animationSpec = spring(dampingRatio = 0.5f, stiffness = Spring.StiffnessMedium),
        label = "pillBtnScale"
    )

    val shape = RoundedCornerShape(25.dp)
    Box(
        modifier = modifier
            .height(50.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .shadow(
                10.dp,
                shape,
                ambientColor = accentColors.first().copy(alpha = 0.45f),
                spotColor = accentColors.first().copy(alpha = 0.45f)
            )
            .clip(shape)
            .background(Brush.horizontalGradient(accentColors))
            .drawBehind {
                drawRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(Color.White.copy(alpha = 0.32f), Color.Transparent),
                        startY = 0f,
                        endY = size.height * 0.55f
                    )
                )
            }
            .border(
                width = 1.2.dp,
                brush = Brush.linearGradient(
                    listOf(
                        Color.White.copy(alpha = 0.85f),
                        OrbSky.copy(alpha = 0.40f),
                        Color.White.copy(alpha = 0.55f)
                    )
                ),
                shape = shape
            )
            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 10.dp)
        ) {
            Icon(imageVector = icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(19.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge,
                color = Color.White,
                fontWeight = FontWeight.Bold,
                maxLines = 1
            )
        }
    }
}

/**
 * Springy iOS-27 Liquid Glass Pill Switch modeled directly on `#sw` in `liquid_glass.html`!
 * When toggled, the capsule knob expands (`scale 1.38x`) and morphs into clear refractive liquid glass
 * with bright Fresnel rim and elastic jelly overshoot before settling back!
 */
@Composable
fun LiquidGlassSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    var liquidMorphActive by remember { mutableStateOf(false) }

    LaunchedEffect(liquidMorphActive) {
        if (liquidMorphActive) {
            delay(420L)
            liquidMorphActive = false
        }
    }

    val trackColor by animateColorAsState(
        targetValue = if (checked) LiquidGreen else Color(0x59787880),
        animationSpec = tween(260),
        label = "switchTrack"
    )
    val knobOffset by animateDpAsState(
        targetValue = if (checked) 26.dp else 3.dp,
        animationSpec = spring(dampingRatio = 0.50f, stiffness = Spring.StiffnessMediumLow),
        label = "switchKnobOffset"
    )
    val knobScaleX by animateFloatAsState(
        targetValue = if (liquidMorphActive) 1.36f else 1f,
        animationSpec = spring(dampingRatio = 0.42f, stiffness = Spring.StiffnessMedium),
        label = "swScaleX"
    )
    val knobScaleY by animateFloatAsState(
        targetValue = if (liquidMorphActive) 1.24f else 1f,
        animationSpec = spring(dampingRatio = 0.42f, stiffness = Spring.StiffnessMedium),
        label = "swScaleY"
    )
    val solidFillAlpha by animateFloatAsState(
        targetValue = if (liquidMorphActive) 0.22f else 0.98f,
        animationSpec = tween(200),
        label = "swGlassAlpha"
    )

    Box(
        modifier = modifier
            .width(68.dp)
            .height(34.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) {
                liquidMorphActive = true
                onCheckedChange(!checked)
            },
        contentAlignment = Alignment.CenterStart
    ) {
        // Track
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(17.dp))
                .background(trackColor)
                .border(1.dp, Color.White.copy(alpha = 0.40f), RoundedCornerShape(17.dp))
        )
        // Morphing Liquid Glass Capsule Knob (matches `#sw .knob.lq` in liquid_glass.html!)
        Box(
            modifier = Modifier
                .offset(x = knobOffset)
                .width(39.dp)
                .height(28.dp)
                .graphicsLayer {
                    scaleX = knobScaleX
                    scaleY = knobScaleY
                }
                .shadow(if (liquidMorphActive) 8.dp else 4.dp, RoundedCornerShape(14.dp))
                .clip(RoundedCornerShape(14.dp))
                .background(
                    Brush.verticalGradient(
                        listOf(
                            Color.White.copy(alpha = solidFillAlpha),
                            Color(0xFFEAF2FF).copy(alpha = (solidFillAlpha * 0.85f).coerceAtLeast(0.14f))
                        )
                    )
                )
                .border(
                    width = if (liquidMorphActive) 1.8.dp else 1.1.dp,
                    brush = Brush.linearGradient(
                        listOf(
                            Color.White,
                            OrbSky.copy(alpha = if (liquidMorphActive) 0.55f else 0.15f),
                            Color.White.copy(alpha = 0.85f)
                        )
                    ),
                    shape = RoundedCornerShape(14.dp)
                )
        )
    }
}

/**
 * Custom iOS-27 Liquid Glass Slider modeled directly on `#r` + `#k` in `liquid_glass.html`:
 * - Sleek `#0A84FF` liquid fill bar
 * - Wide glossy capsule knob that expands into clear refractive crystal glass (`scale 1.38x`) while dragging
 *   and bounces like jelly on release!
 */
@Composable
fun LiquidGlassSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    modifier: Modifier = Modifier
) {
    val span = (valueRange.endInclusive - valueRange.start).coerceAtLeast(0.0001f)
    val fraction = ((value - valueRange.start) / span).coerceIn(0f, 1f)
    var isDragging by remember { mutableStateOf(false) }

    val knobScaleX by animateFloatAsState(
        targetValue = if (isDragging) 1.38f else 1f,
        animationSpec = spring(dampingRatio = 0.44f, stiffness = Spring.StiffnessMedium),
        label = "sliderScaleX"
    )
    val knobScaleY by animateFloatAsState(
        targetValue = if (isDragging) 1.28f else 1f,
        animationSpec = spring(dampingRatio = 0.44f, stiffness = Spring.StiffnessMedium),
        label = "sliderScaleY"
    )
    val knobFillAlpha by animateFloatAsState(
        targetValue = if (isDragging) 0.22f else 0.98f,
        animationSpec = tween(180),
        label = "sliderFillAlpha"
    )

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(38.dp)
            .pointerInput(valueRange) {
                detectTapGestures { offset ->
                    val p = (offset.x / size.width.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
                    onValueChange(valueRange.start + p * span)
                }
            }
            .pointerInput(valueRange) {
                detectHorizontalDragGestures(
                    onDragStart = { isDragging = true },
                    onDragEnd = { isDragging = false },
                    onDragCancel = { isDragging = false },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        val p = (change.position.x / size.width.toFloat().coerceAtLeast(1f)).coerceIn(0f, 1f)
                        onValueChange(valueRange.start + p * span)
                    }
                )
            },
        contentAlignment = Alignment.CenterStart
    ) {
        val knobW = 40.dp
        val travelW = (maxWidth - knobW).coerceAtLeast(0.dp)

        // Track
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(Color(0x59787880))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction)
                    .fillMaxHeight()
                    .background(
                        Brush.horizontalGradient(listOf(LiquidBlue, OrbSky))
                    )
            )
        }

        // Morphing Liquid Glass Capsule Thumb
        Box(
            modifier = Modifier
                .offset(x = travelW * fraction)
                .width(knobW)
                .height(26.dp)
                .graphicsLayer {
                    scaleX = knobScaleX
                    scaleY = knobScaleY
                }
                .shadow(if (isDragging) 9.dp else 4.dp, RoundedCornerShape(13.dp))
                .clip(RoundedCornerShape(13.dp))
                .background(
                    Brush.verticalGradient(
                        listOf(
                            Color.White.copy(alpha = knobFillAlpha),
                            Color(0xFFEAF2FF).copy(alpha = (knobFillAlpha * 0.85f).coerceAtLeast(0.14f))
                        )
                    )
                )
                .border(
                    width = if (isDragging) 1.8.dp else 1.1.dp,
                    brush = Brush.linearGradient(
                        listOf(
                            Color.White,
                            OrbSky.copy(alpha = if (isDragging) 0.65f else 0.22f),
                            Color.White.copy(alpha = 0.85f)
                        )
                    ),
                    shape = RoundedCornerShape(13.dp)
                )
        )
    }
}

/**
 * Floating iOS-27 Liquid Glass Bottom Navigation Bar with TRUE POLYNOMIAL METABALL (`smin`) SLIDING DROPLET!
 * When switching tabs, two spring-lagged liquid droplets (`lead` fast + `trail` elastic) stretch a glossy
 * liquid glass bridge across the bar and fuse cleanly into the newly selected tab!
 */
@Composable
fun LiquidMetaballNavBar(
    selectedIndex: Int,
    tabs: List<Pair<String, ImageVector>>,
    onSelectTab: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val lg = LocalLiquidGlass.current
    val density = LocalDensity.current
    val densityPx = density.density
    val count = tabs.size.coerceAtLeast(1)

    // Two springs with different speeds create a genuine elastic liquid stretch & metaball neck during tab switches!
    val leadIndex by animateFloatAsState(
        targetValue = selectedIndex.toFloat(),
        animationSpec = spring(dampingRatio = 0.56f, stiffness = 360f),
        label = "navLead"
    )
    val trailIndex by animateFloatAsState(
        targetValue = selectedIndex.toFloat(),
        animationSpec = spring(dampingRatio = 0.68f, stiffness = 175f),
        label = "navTrail"
    )

    val metaballShader = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching { RuntimeShader(LiquidGlassRenderer.LIQUID_METABALL_AGSL) }.getOrNull()
        } else null
    }
    val shaderPaint = remember { AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG) }
    val shaderFailed = remember { booleanArrayOf(false) } // flips to true if the GPU/AGSL path ever throws
    val ripplePhase = remember { mutableFloatStateOf(10f) }
    val capsuleShape = RoundedCornerShape(30.dp)

    val barBg = if (lg.isDark) {
        Color(0xFF141A2E).copy(alpha = (0.52f + lg.frost * 0.36f).coerceAtMost(0.92f))
    } else {
        Color.White.copy(alpha = (0.60f + lg.frost * 0.30f).coerceAtMost(0.95f))
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .shadow(18.dp, capsuleShape, ambientColor = Color(0x4A001450), spotColor = Color(0x4A001450))
            .clip(capsuleShape)
            .background(barBg)
            .border(
                width = 1.35.dp,
                brush = Brush.linearGradient(
                    listOf(
                        Color.White.copy(alpha = if (lg.isDark) 0.72f else 0.99f),
                        OrbSky.copy(alpha = 0.42f),
                        Color.White.copy(alpha = if (lg.isDark) 0.22f else 0.68f),
                        OrbViolet.copy(alpha = 0.34f),
                        Color.White.copy(alpha = if (lg.isDark) 0.58f else 0.92f)
                    )
                ),
                shape = capsuleShape
            )
            .height(64.dp)
    ) {
        // Metaball liquid glass sliding pill rendered natively underneath tab icons
        Canvas(modifier = Modifier.fillMaxSize()) {
            val padH = 8.dp.toPx()
            val innerW = (size.width - padH * 2f).coerceAtLeast(1f)
            val slotW = innerW / count.toFloat()
            val pillHalfW = (slotW * 0.45f).coerceAtLeast(16.dp.toPx())
            val pillHalfH = (size.height * 0.38f).coerceAtLeast(16.dp.toPx())
            val cy = size.height / 2f
            val leadCx = padH + (leadIndex + 0.5f) * slotW
            val trailCx = padH + (trailIndex + 0.5f) * slotW
            val separation = abs(leadCx - trailCx)
            val accentArgb = (if (lg.isDark) CyanGlow else LiquidBlue).toArgb()

            var drewShader = false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && metaballShader != null && !shaderFailed[0]) {
                try {
                    val (ar, ag, ab) = LiquidGlassRenderer.colorToRgbFloat3(accentArgb)
                    metaballShader.setFloatUniform("uBubble", leadCx, cy, pillHalfW, pillHalfH)
                    if (separation > 1.5f) {
                        val trailScale = (0.78f + 0.22f * (1f - (separation / (slotW * 1.5f)).coerceIn(0f, 1f)))
                        metaballShader.setFloatUniform("uMenu", trailCx, cy, pillHalfW * trailScale, pillHalfH * 0.88f)
                    } else {
                        metaballShader.setFloatUniform("uMenu", leadCx, cy, 0f, 0f)
                    }
                    metaballShader.setFloatUniform("uBubbleRad", pillHalfH)
                    metaballShader.setFloatUniform("uMenuRad", pillHalfH * 0.9f)
                    metaballShader.setFloatUniform("uBlendK", 36.dp.toPx())
                    metaballShader.setFloatUniform("uDark", if (lg.isDark) 1f else 0f)
                    metaballShader.setFloatUniform("uFrost", lg.frost)
                    metaballShader.setFloatUniform("uTime", leadIndex * 0.8f)
                    metaballShader.setFloatUniform("uAccent", ar, ag, ab)
                    metaballShader.setFloatUniform("uRipple", leadCx, cy, if (separation > 4f) 0.15f else ripplePhase.floatValue)
                    metaballShader.setFloatUniform("uDensity", densityPx)
                    shaderPaint.shader = metaballShader
                    drawIntoCanvas { canvas ->
                        canvas.nativeCanvas.drawRect(0f, 0f, size.width, size.height, shaderPaint)
                    }
                    drewShader = true
                } catch (t: Throwable) {
                    shaderFailed[0] = true
                    shaderPaint.shader = null
                }
            }
            if (!drewShader) {
                val rLead = AndroidRectF(leadCx - pillHalfW, cy - pillHalfH, leadCx + pillHalfW, cy + pillHalfH)
                val rTrail = if (separation > 2f) {
                    AndroidRectF(trailCx - pillHalfW * 0.82f, cy - pillHalfH * 0.86f, trailCx + pillHalfW * 0.82f, cy + pillHalfH * 0.86f)
                } else null
                drawIntoCanvas { canvas ->
                    LiquidGlassRenderer.drawMetaballFallback(
                        canvas = canvas.nativeCanvas,
                        bubbleRect = rLead,
                        menuRect = rTrail,
                        bubbleRadius = pillHalfH,
                        menuRadius = pillHalfH * 0.86f,
                        density = densityPx,
                        isDark = lg.isDark,
                        frost = lg.frost,
                        accentColor = accentArgb,
                        rippleX = leadCx,
                        rippleY = cy,
                        rippleAgeSec = -1f
                    )
                }
            }
        }

        // Foreground Tab Icons & Labels
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            tabs.forEachIndexed { index, (label, icon) ->
                val selected = selectedIndex == index
                val iconScale by animateFloatAsState(
                    targetValue = if (selected) 1.10f else 0.96f,
                    animationSpec = spring(dampingRatio = 0.48f, stiffness = Spring.StiffnessMedium),
                    label = "tabScale_$index"
                )
                val tint = if (selected) {
                    if (lg.isDark) Color.White else LiquidBlue
                } else {
                    lg.secondaryText
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { onSelectTab(index) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = label,
                        tint = tint,
                        modifier = Modifier
                            .size(22.dp)
                            .scale(iconScale)
                    )
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelMedium,
                        color = tint,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
fun AppBrandLogo(modifier: Modifier = Modifier, size: Dp = 44.dp) {
    Box(
        modifier = modifier
            .size(size)
            .shadow(12.dp, RoundedCornerShape(16.dp), ambientColor = LiquidBlue.copy(alpha = 0.45f))
            .clip(RoundedCornerShape(16.dp))
            .background(
                Brush.linearGradient(
                    colors = listOf(LiquidBlue, OrbSky, OrbViolet)
                )
            )
            .border(
                1.4.dp,
                Brush.linearGradient(listOf(Color.White.copy(alpha = 0.92f), OrbSky.copy(alpha = 0.4f), Color.White.copy(alpha = 0.6f))),
                RoundedCornerShape(16.dp)
            ),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = Icons.Rounded.AutoAwesome,
            contentDescription = "AI Screen Translator Logo",
            tint = Color.White,
            modifier = Modifier.size(size * 0.56f)
        )
    }
}

@Composable
fun StatusPill(
    label: String,
    color: Color,
    pulsing: Boolean = false,
    modifier: Modifier = Modifier
) {
    val lg = LocalLiquidGlass.current
    val transition = rememberInfiniteTransition(label = "statusPulse")
    val pulseScale by transition.animateFloat(
        initialValue = 0.85f,
        targetValue = 1.35f,
        animationSpec = infiniteRepeatable(
            animation = tween(950, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulseScale"
    )

    Row(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(color.copy(alpha = if (lg.isDark) 0.18f else 0.14f))
            .border(
                1.1.dp,
                Brush.linearGradient(
                    listOf(Color.White.copy(alpha = 0.65f), color.copy(alpha = 0.55f))
                ),
                RoundedCornerShape(999.dp)
            )
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .scale(if (pulsing) pulseScale else 1f)
                .clip(CircleShape)
                .background(color)
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = if (lg.isDark) color else color.copy(alpha = 0.95f),
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
fun SectionHeader(
    title: String,
    icon: ImageVector? = null,
    subtitle: String? = null,
    modifier: Modifier = Modifier
) {
    val lg = LocalLiquidGlass.current
    Column(modifier = modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (lg.isDark) CyanGlow else LiquidBlue,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = lg.primaryText
            )
        }
        if (!subtitle.isNullOrBlank()) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = lg.secondaryText,
                modifier = Modifier.padding(top = 2.dp)
            )
        }
    }
}
