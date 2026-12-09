package com.trustdrop.app.ui.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.View
import android.view.Window
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.trustdrop.app.R

enum class ThemeMode(val label: String) {
    SYSTEM("System"),
    DARK("Dark"),
    LIGHT("Light"),
}

/**
 * Disciplined, Bitcord-aligned palette:
 * - Single Ocean Blue brand accent (zero purple)
 * - Neutral slate avatars (no rainbow circus)
 * - Minimal semantic status indicators only
 */
object TrustDropColors {
    val Accent = Color(0xFF485982)
    val AccentDark = Color(0xFF334061)
    val AccentSoft = Color(0xFF7B90C2)

    val NeutralAvatarDark = Color(0xFF24262D)
    val NeutralAvatarLight = Color(0xFFCBD5E1)

    val Online = Color(0xFF22C55E)
    val Offline = Color(0xFF8E8E93)
    val Warning = Color(0xFFF59E0B)
    val Error = Color(0xFFEF4444)
    val TransferSuccess = Color(0xFF16A34A)
}

private val DarkColors = darkColorScheme(
    primary = Color.White,
    onPrimary = Color.Black,
    primaryContainer = TrustDropColors.Accent,
    onPrimaryContainer = Color.White,
    secondary = TrustDropColors.AccentSoft,
    onSecondary = Color.Black,
    background = Color.Black,
    onBackground = Color.White,
    surface = Color(0xFF101114),
    onSurface = Color.White,
    surfaceVariant = Color(0xFF18191E),
    onSurfaceVariant = Color(0xFF98989F),
    surfaceContainerHigh = Color(0xFF24262D),
    outline = Color(0xFF2C2D35),
    error = TrustDropColors.Error,
)

private val LightColors = lightColorScheme(
    primary = Color.Black,
    onPrimary = Color.White,
    primaryContainer = TrustDropColors.Accent,
    onPrimaryContainer = Color.White,
    secondary = TrustDropColors.Accent,
    onSecondary = Color.White,
    background = Color(0xFFF6F7FB),
    onBackground = Color(0xFF0F172A),
    surface = Color.White,
    onSurface = Color(0xFF0F172A),
    surfaceVariant = Color.White,
    onSurfaceVariant = Color(0xFF64748B),
    surfaceContainerHigh = Color(0xFFECEDF3),
    outline = Color(0xFFE2E8F0),
    error = TrustDropColors.Error,
)

val SFProDisplay = FontFamily(
    Font(R.font.sf_pro_display_regular, FontWeight.W400),
    Font(R.font.sf_pro_display_regular, FontWeight.W500),
    Font(R.font.sf_pro_display_medium, FontWeight.W600),
    Font(R.font.sf_pro_display_semibold, FontWeight.W700),
    Font(R.font.sf_pro_display_bold, FontWeight.W800),
)

private fun Typography.withFamily(family: FontFamily) = Typography(
    displayLarge = displayLarge.copy(fontFamily = family),
    displayMedium = displayMedium.copy(fontFamily = family),
    displaySmall = displaySmall.copy(fontFamily = family),
    headlineLarge = headlineLarge.copy(fontFamily = family),
    headlineMedium = headlineMedium.copy(fontFamily = family),
    headlineSmall = headlineSmall.copy(fontFamily = family),
    titleLarge = titleLarge.copy(fontFamily = family),
    titleMedium = titleMedium.copy(fontFamily = family),
    titleSmall = titleSmall.copy(fontFamily = family),
    bodyLarge = bodyLarge.copy(fontFamily = family),
    bodyMedium = bodyMedium.copy(fontFamily = family),
    bodySmall = bodySmall.copy(fontFamily = family),
    labelLarge = labelLarge.copy(fontFamily = family),
    labelMedium = labelMedium.copy(fontFamily = family),
    labelSmall = labelSmall.copy(fontFamily = family),
)

private val TrustDropTypography = Typography(
    displayLarge = TextStyle(fontWeight = FontWeight.W800, fontSize = 34.sp, letterSpacing = (-0.5).sp),
    headlineLarge = TextStyle(fontWeight = FontWeight.W800, fontSize = 30.sp, letterSpacing = (-0.4).sp),
    headlineMedium = TextStyle(fontWeight = FontWeight.W700, fontSize = 22.sp, letterSpacing = (-0.25).sp),
    titleLarge = TextStyle(fontWeight = FontWeight.W700, fontSize = 20.sp, letterSpacing = (-0.2).sp),
    titleMedium = TextStyle(fontWeight = FontWeight.W600, fontSize = 16.sp, letterSpacing = 0.05.sp),
    bodyLarge = TextStyle(fontWeight = FontWeight.W400, fontSize = 16.sp, letterSpacing = 0.2.sp),
    bodyMedium = TextStyle(fontWeight = FontWeight.W400, fontSize = 14.sp, letterSpacing = 0.3.sp),
    labelMedium = TextStyle(fontWeight = FontWeight.W600, fontSize = 12.sp, letterSpacing = 0.25.sp),
    labelSmall = TextStyle(fontWeight = FontWeight.W600, fontSize = 11.sp, letterSpacing = 0.3.sp),
).withFamily(SFProDisplay)

val LocalIsDarkTheme = staticCompositionLocalOf { true }

@Composable
fun TrustDropTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    content: @Composable () -> Unit,
) {
    val systemDark = isSystemInDarkTheme()
    val darkTheme = when (themeMode) {
        ThemeMode.SYSTEM -> systemDark
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
    }
    val target = if (darkTheme) DarkColors else LightColors
    val animatedScheme = animatedColorScheme(target)

    CompositionLocalProvider(
        LocalIsDarkTheme provides darkTheme,
        LocalContentColor provides animatedScheme.onBackground,
    ) {
        MaterialTheme(
            colorScheme = animatedScheme,
            typography = TrustDropTypography,
            content = content,
        )
    }
}

@Composable
private fun animatedColorScheme(target: ColorScheme): ColorScheme {
    val spec = tween<Color>(durationMillis = 280)
    val primary by animateColorAsState(target.primary, spec, label = "cPrimary")
    val onPrimary by animateColorAsState(target.onPrimary, spec, label = "cOnPrimary")
    val background by animateColorAsState(target.background, spec, label = "cBg")
    val onBackground by animateColorAsState(target.onBackground, spec, label = "cOnBg")
    val surface by animateColorAsState(target.surface, spec, label = "cSurface")
    val onSurface by animateColorAsState(target.onSurface, spec, label = "cOnSurface")
    val surfaceVariant by animateColorAsState(target.surfaceVariant, spec, label = "cSurfVar")
    val onSurfaceVariant by animateColorAsState(target.onSurfaceVariant, spec, label = "cOnSurfVar")
    val surfaceContainerHigh by animateColorAsState(target.surfaceContainerHigh, spec, label = "cHigh")
    val outline by animateColorAsState(target.outline, spec, label = "cOutline")
    return target.copy(
        primary = primary,
        onPrimary = onPrimary,
        background = background,
        onBackground = onBackground,
        surface = surface,
        onSurface = onSurface,
        surfaceVariant = surfaceVariant,
        onSurfaceVariant = onSurfaceVariant,
        surfaceContainerHigh = surfaceContainerHigh,
        outline = outline,
    )
}

@Composable
fun SystemBarIcons(dark: Boolean) {
    val view = LocalView.current
    if (view.isInEditMode) return
    val window = findWindow(view) ?: return
    SideEffect {
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = dark
            isAppearanceLightNavigationBars = dark
        }
    }
}

private fun findWindow(view: View): Window? {
    var context: Context? = view.context
    while (context is ContextWrapper) {
        if (context is Activity) return context.window
        context = context.baseContext
    }
    return null
}
