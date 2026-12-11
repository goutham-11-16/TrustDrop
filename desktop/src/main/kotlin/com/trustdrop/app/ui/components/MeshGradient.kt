package com.trustdrop.app.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

@Immutable
data class MeshPalette(val colors: List<Color>)

val TrustDropOnboardingPalettes = listOf(
    MeshPalette(listOf(Color(0xFF1A2236), Color(0xFF485982), Color(0xFF0B0F19), Color(0xFF7B90C2))),
    MeshPalette(listOf(Color(0xFF141B2B), Color(0xFF3A496D), Color(0xFF0D111A), Color(0xFF6579A8))),
    MeshPalette(listOf(Color(0xFF1D263B), Color(0xFF485982), Color(0xFF080C14), Color(0xFF8EA1CF))),
    MeshPalette(listOf(Color(0xFF161E30), Color(0xFF334061), Color(0xFF0A0E17), Color(0xFF7B90C2))),
)

@Composable
fun cyclingMeshPalette(
    palettes: List<MeshPalette>,
    holdMillis: Long = 5_000L,
): MeshPalette {
    var index by remember(palettes) { mutableIntStateOf(0) }
    LaunchedEffect(palettes, holdMillis) {
        if (palettes.size <= 1) return@LaunchedEffect
        while (isActive) {
            delay(holdMillis)
            index = (index + 1) % palettes.size
        }
    }
    return palettes[index]
}

@Composable
fun MeshGradientBackground(
    palette: MeshPalette,
    modifier: Modifier = Modifier,
    blurRadius: Dp = 64.dp,
    driftMillis: Int = 7_000,
    colorFadeMillis: Int = 4_500,
    animate: Boolean = true,
) {
    val colors = (palette.colors + TrustDropOnboardingPalettes.first().colors).take(4)
    val animatedColors = if (animate) {
        colors.mapIndexed { index, color ->
            animateColorAsState(color, tween(colorFadeMillis), label = "mesh$index").value
        }
    } else {
        colors
    }
    val targetBase = colors.first().copy(
        red = colors.first().red * 0.25f,
        green = colors.first().green * 0.25f,
        blue = colors.first().blue * 0.25f,
    )
    val baseColor = if (animate) {
        animateColorAsState(targetBase, tween(colorFadeMillis), label = "meshBase").value
    } else {
        targetBase
    }

    val phase = remember { Animatable(0f) }
    LaunchedEffect(animate) {
        if (!animate) return@LaunchedEffect
        while (isActive) {
            phase.animateTo(
                targetValue = phase.value + (2 * PI).toFloat(),
                animationSpec = tween(driftMillis * 4, easing = LinearEasing),
            )
        }
    }

    val canvasModifier = modifier
        .fillMaxSize()
        .clipToBounds()
        .background(baseColor)
        .let { if (blurRadius > 0.dp) it.blur(blurRadius) else it }

    Canvas(
        modifier = canvasModifier,
    ) {
        val w = size.width
        val h = size.height
        val radius = min(w, h) * 0.78f
        val p = phase.value
        val anchors = listOf(
            Offset(w * (0.24f + 0.14f * cos(p)), h * (0.22f + 0.12f * sin(p * 0.8f))),
            Offset(w * (0.78f + 0.14f * sin(p * 1.1f)), h * (0.30f + 0.14f * cos(p * 0.7f))),
            Offset(w * (0.30f + 0.16f * sin(p * 0.9f)), h * (0.74f + 0.12f * cos(p * 1.2f))),
            Offset(w * (0.74f + 0.14f * cos(p * 1.3f)), h * (0.80f + 0.10f * sin(p))),
        )
        anchors.forEachIndexed { idx, center ->
            val c = animatedColors[idx]
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(c.copy(alpha = 0.85f), c.copy(alpha = 0.2f), Color.Transparent),
                    center = center,
                    radius = radius,
                ),
                radius = radius,
                center = center,
            )
        }
    }
}
