package com.music.nightingale.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.luminance
import com.music.nightingale.ui.player.rememberArtworkColors
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Refined, Apple Music-inspired ambient aurora backdrop for the main app shell
 * (Home, Explore, Library, Search, Settings).
 *
 * - Smoothly crossfades colors (1.4s) and drifts the silk aurora orbs (2.2s) whenever the
 *   playing track or theme changes, then settles completely so idle scrolling and Backdrop/Haze
 *   glass rendering incur ZERO continuous GPU redraws or frame drops.
 * - Reads all animated states strictly inside the Canvas draw lambda (zero recompositions).
 */
@Composable
fun AmbientAuroraBackdrop(
    artworkUrl: String?,
    animate: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val palette = rememberArtworkColors(artworkUrl)

    val rawColors = remember(palette, artworkUrl) {
        if (artworkUrl.isNullOrBlank() || palette.colors.isEmpty()) {
            IdleAuroraPalette
        } else {
            List(4) { i -> palette.colors[i % palette.colors.size] }
        }
    }

    val tuned = remember(rawColors, isDark) {
        rawColors.map { tuneAuroraColor(it, isDark) }
    }

    // Hold as State<Color> (never `by`) so color crossfades invalidate Draw only, not Composition.
    val c0State = animateColorAsState(tuned[0], tween(1400), label = "aurora0")
    val c1State = animateColorAsState(tuned[1], tween(1400), label = "aurora1")
    val c2State = animateColorAsState(tuned[2], tween(1400), label = "aurora2")
    val c3State = animateColorAsState(tuned[3], tween(1400), label = "aurora3")

    // Gently drift orbs along their Lissajous path on each track/palette transition, then rest.
    // Leaving an infinite loop running inside `layerBackdrop` + `hazeSource` forces a full-screen
    // GPU blur re-pass every tick and causes periodic frame drops while scrolling.
    val phaseAnim = remember { Animatable(0f) }
    LaunchedEffect(artworkUrl, isDark, animate) {
        if (!animate) return@LaunchedEffect
        val target = (phaseAnim.value + 1.35f) % (2f * PI.toFloat() * 100f)
        if (target < phaseAnim.value) phaseAnim.snapTo(0f)
        phaseAnim.animateTo(
            targetValue = if (target < phaseAnim.value) 1.35f else target,
            animationSpec = tween(durationMillis = 2200, easing = FastOutSlowInEasing),
        )
    }

    val floorColor = if (isDark) Color(0xFF090A0F) else Color(0xFFF5F6FA)
    val baseAlpha = if (isDark) 0.29f else 0.21f
    val accentAlpha = if (isDark) 0.24f else 0.17f
    val softAlpha = if (isDark) 0.19f else 0.14f

    Canvas(modifier = modifier.fillMaxSize()) {
        drawRect(floorColor)

        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas
        val span = max(w, h)
        val t = phaseAnim.value

        val p0 = Offset(
            x = w * (0.20f + 0.14f * cos(t * 0.83f)),
            y = h * (0.14f + 0.09f * sin(t * 0.61f)),
        )
        drawAuroraOrb(c0State.value.copy(alpha = baseAlpha), p0, span * 0.78f)

        val p1 = Offset(
            x = w * (0.82f + 0.13f * sin(t * 0.71f + 1.2f)),
            y = h * (0.24f + 0.11f * cos(t * 0.53f + 0.7f)),
        )
        drawAuroraOrb(c1State.value.copy(alpha = accentAlpha), p1, span * 0.72f)

        val p2 = Offset(
            x = w * (0.34f + 0.18f * sin(t * 0.57f + 2.4f)),
            y = h * (0.82f + 0.10f * cos(t * 0.67f + 1.9f)),
        )
        drawAuroraOrb(c2State.value.copy(alpha = softAlpha), p2, span * 0.76f)

        val p3 = Offset(
            x = w * (0.78f + 0.12f * cos(t * 0.49f + 3.5f)),
            y = h * (0.74f + 0.12f * sin(t * 0.79f + 0.4f)),
        )
        drawAuroraOrb(c3State.value.copy(alpha = softAlpha), p3, span * 0.68f)
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawAuroraOrb(
    color: Color,
    center: Offset,
    radius: Float,
) {
    val r = radius.coerceAtLeast(1f)
    val brush = Brush.radialGradient(
        0.00f to color,
        0.22f to color.copy(alpha = color.alpha * 0.82f),
        0.46f to color.copy(alpha = color.alpha * 0.48f),
        0.70f to color.copy(alpha = color.alpha * 0.18f),
        0.88f to color.copy(alpha = color.alpha * 0.04f),
        1.00f to Color.Transparent,
        center = Offset.Zero,
        radius = r,
        tileMode = TileMode.Clamp,
    )
    translate(left = center.x, top = center.y) {
        drawCircle(brush = brush, radius = r, center = Offset.Zero)
    }
}

private val IdleAuroraPalette = listOf(
    Color(0xFFD93654), // Apple Music rose crimson
    Color(0xFF3E4C9B), // Deep twilight indigo
    Color(0xFF6B3F9E), // Soft royal amethyst
    Color(0xFF1F6E8C), // Calm midnight teal
)

/**
 * Keeps aurora washes refined and legible: rich velvet tones in dark mode, airy pastel watercolor
 * tones in light mode, never clipped to harsh neon or muddy grey.
 */
private fun tuneAuroraColor(color: Color, isDark: Boolean): Color {
    val r = color.red.coerceIn(0f, 1f)
    val g = color.green.coerceIn(0f, 1f)
    val b = color.blue.coerceIn(0f, 1f)
    val maxC = max(r, max(g, b))
    val minC = min(r, min(g, b))
    val d = maxC - minC
    val l = (maxC + minC) / 2f
    val denom = (1f - kotlin.math.abs(2f * l - 1f)).coerceAtLeast(1e-4f)
    val s = if (d < 1e-4f) 0f else (d / denom).coerceIn(0f, 1f)
    val rawH = when {
        d < 1e-4f -> 230f // calm blue-indigo hue for monochrome covers
        maxC == r -> 60f * (((g - b) / d) % 6f)
        maxC == g -> 60f * (((b - r) / d) + 2f)
        else -> 60f * (((r - g) / d) + 4f)
    }
    val h = ((rawH % 360f) + 360f) % 360f

    val targetS = if (isDark) s.coerceIn(0.38f, 0.72f) else s.coerceIn(0.32f, 0.62f)
    val targetL = if (isDark) l.coerceIn(0.34f, 0.50f) else l.coerceIn(0.66f, 0.80f)
    return hslToColor(h, targetS, targetL)
}

private fun hslToColor(h: Float, s: Float, l: Float): Color {
    val c = (1f - kotlin.math.abs(2f * l - 1f)) * s
    val x = c * (1f - kotlin.math.abs((h / 60f) % 2f - 1f))
    val m = l - c / 2f
    val (r1, g1, b1) = when {
        h < 60f -> Triple(c, x, 0f)
        h < 120f -> Triple(x, c, 0f)
        h < 180f -> Triple(0f, c, x)
        h < 240f -> Triple(0f, x, c)
        h < 300f -> Triple(x, 0f, c)
        else -> Triple(c, 0f, x)
    }
    return Color(
        red = (r1 + m).coerceIn(0f, 1f),
        green = (g1 + m).coerceIn(0f, 1f),
        blue = (b1 + m).coerceIn(0f, 1f),
        alpha = 1f,
    )
}
