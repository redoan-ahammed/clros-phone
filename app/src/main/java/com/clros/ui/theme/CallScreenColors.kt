package com.clros.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp

/**
 * Soft charcoal canvas used by the full-screen call UI (incoming, ringing and active calls).
 * It intentionally avoids a white flash in light app themes while staying lighter than pure black.
 */
val CallScreenSoftDarkBackground = Color(0xFF202523)

/**
 * Resolves the palette used by the isolated call screens.
 *
 * The call UI is always presented on a soft dark canvas so the caller's name, avatar, swipe
 * actions and quick-reply controls stay readable and comfortable in both day and night use.
 * Existing dark palettes are kept untouched; light palettes are converted to a dark, low-glare
 * neutral palette while preserving the active accent color family.
 */
fun resolveCallScreenColors(base: AppColorPalette): AppColorPalette {
    if (base.isDark) return base

    val surface = Color(0xFF282E2B)
    val surfaceMuted = Color(0xFF303733)
    val surfaceRaised = Color(0xFF39423D)
    val outline = Color(0xFF434C47)
    val accent = base.mint

    return base.copy(
        isDark = true,
        background = CallScreenSoftDarkBackground,
        surface = surface,
        surfaceMuted = surfaceMuted,
        surfaceRaised = surfaceRaised,
        outline = outline,
        inkPrimary = Color(0xFFF0F4F2),
        inkSecondary = Color(0xFFB8C2BD),
        inkTertiary = Color(0xFF8D9993),
        onAccent = Color(0xFFF7FAF8),
        mintSoft = lerp(CallScreenSoftDarkBackground, accent, 0.22f),
        mintOnSoft = lerp(accent, Color.White, 0.45f),
        destructive = lerp(base.destructive, Color.White, 0.10f),
        destructiveSoft = Color(0xFF3B1E1B),
        warning = lerp(base.warning, Color.White, 0.22f),
        warningSoft = Color(0xFF3A2C16),
        partialGreenSoft = Color(0xFF283217),
        partialGreenOnSoft = Color(0xFFBEF264),
        scrubberTrack = surfaceMuted,
        scrubberFill = accent,
        scrubberThumbFill = surface,
        scrubberThumbBorder = Color(0xFFECEEEB),
        bannerBg = surfaceMuted,
        bannerText = Color(0xFFECEEEB)
    )
}

/**
 * Applies [resolveCallScreenColors] to every composable inside [content], including sheets and
 * dialogs opened from the call screen.
 */
@Composable
fun CallScreenSoftDarkPalette(content: @Composable () -> Unit) {
    val baseColors = LocalAppColors.current
    val callColors = remember(baseColors) { resolveCallScreenColors(baseColors) }
    CompositionLocalProvider(LocalAppColors provides callColors, content = content)
}
