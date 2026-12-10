package com.trustdrop.app.ui.components

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

val LocalLiquidGlassEnabled = staticCompositionLocalOf { true }
val LocalReduceBlur = staticCompositionLocalOf { false }

fun isGlassSupported(sdkInt: Int = Build.VERSION.SDK_INT): Boolean = sdkInt >= Build.VERSION_CODES.S

internal val GLASS_EDGE_WIDTH = 0.8.dp

@Composable
internal fun glassEdgeColor(): Color =
    if (MaterialTheme.colorScheme.surface.luminance() > 0.5f) {
        Color.Black.copy(alpha = 0.08f)
    } else {
        Color.White.copy(alpha = 0.14f)
    }

@Composable
fun glassContentColor(): Color =
    if (MaterialTheme.colorScheme.surface.luminance() > 0.5f) Color.Black else Color.White

@Composable
fun glassIndicatorColor(): Color =
    if (MaterialTheme.colorScheme.surface.luminance() > 0.5f) {
        Color.Black.copy(alpha = 0.09f)
    } else {
        Color.White.copy(alpha = 0.16f)
    }

/**
 * Floating Liquid Glass chrome (bottom nav pill, top action pills, floating banners):
 * layered translucent fill, soft depth shadow, inner specular highlight sheen, and
 * angled glass rim border.
 */
@Composable
fun Modifier.liquidGlass(
    shape: CornerBasedShape,
    surfaceTint: Color? = null,
    elevation: Dp = 12.dp,
): Modifier {
    val light = MaterialTheme.colorScheme.surface.luminance() > 0.5f
    val useGlass = LocalLiquidGlassEnabled.current && !LocalReduceBlur.current
    val edge = glassEdgeColor()

    if (!useGlass) {
        return shadow(elevation = 4.dp, shape = shape, clip = false)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.96f), shape)
            .border(0.5.dp, edge, shape)
    }

    val fillBrush = if (surfaceTint != null) {
        Brush.verticalGradient(listOf(surfaceTint.copy(alpha = 0.9f), surfaceTint.copy(alpha = 0.78f)))
    } else if (light) {
        Brush.verticalGradient(
            listOf(
                Color.White.copy(alpha = 0.88f),
                Color(0xFFF2F4FA).copy(alpha = 0.80f),
            ),
        )
    } else {
        Brush.verticalGradient(
            listOf(
                Color(0xFF24242D).copy(alpha = 0.84f),
                Color(0xFF141418).copy(alpha = 0.86f),
            ),
        )
    }

    val specularRim = if (light) {
        Brush.linearGradient(
            colors = listOf(
                Color.White.copy(alpha = 0.95f),
                Color.Black.copy(alpha = 0.08f),
                Color.White.copy(alpha = 0.75f),
            ),
        )
    } else {
        Brush.linearGradient(
            colors = listOf(
                Color.White.copy(alpha = 0.34f),
                Color.White.copy(alpha = 0.06f),
                Color.White.copy(alpha = 0.20f),
            ),
        )
    }

    return shadow(elevation = elevation, shape = shape, clip = false)
        .clip(shape)
        .background(brush = fillBrush, shape = shape)
        .border(width = GLASS_EDGE_WIDTH, brush = specularRim, shape = shape)
}

/**
 * Glass-styled card surface for content panels, hero cards, online contact tiles,
 * search pills, and transfer cards.
 */
@Composable
fun Modifier.frostedGlassCard(
    shape: CornerBasedShape,
    accentGlow: Color? = null,
): Modifier {
    val light = MaterialTheme.colorScheme.surface.luminance() > 0.5f
    val useGlass = LocalLiquidGlassEnabled.current && !LocalReduceBlur.current

    if (!useGlass) {
        return clip(shape)
            .background(MaterialTheme.colorScheme.surfaceVariant, shape)
            .border(0.5.dp, MaterialTheme.colorScheme.outline, shape)
    }

    val topGlow = if (light) {
        accentGlow?.copy(alpha = 0.08f)?.compositeOver(Color.White) ?: Color(0xFFFFFFFF)
    } else {
        accentGlow?.copy(alpha = 0.18f) ?: Color(0xFF22222B).copy(alpha = 0.76f)
    }
    val bottomTint = if (light) {
        Color(0xFFF4F6FB)
    } else {
        Color(0xFF141419).copy(alpha = 0.88f)
    }

    val rim = if (light) {
        Brush.linearGradient(
            listOf(
                Color.White.copy(alpha = 0.92f),
                Color.Black.copy(alpha = 0.07f),
                Color.White.copy(alpha = 0.65f),
            ),
        )
    } else {
        Brush.linearGradient(
            listOf(
                Color.White.copy(alpha = 0.22f),
                Color.White.copy(alpha = 0.05f),
                Color.White.copy(alpha = 0.13f),
            ),
        )
    }

    return shadow(elevation = if (light) 4.dp else 0.dp, shape = shape, clip = false)
        .clip(shape)
        .background(Brush.verticalGradient(listOf(topGlow, bottomTint)), shape)
        .border(width = 0.7.dp, brush = rim, shape = shape)
}
