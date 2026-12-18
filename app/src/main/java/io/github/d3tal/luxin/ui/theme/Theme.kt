package io.github.d3tal.luxin.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.d3tal.luxin.overlay.AppThemeMode

/**
 * Luxin app palette (Stage 6A.1).
 *
 * 60/30/10: neutral base (background/surfaces) · cream or brown text · gold accent.
 * Dark theme matches the in-game overlay ([LuxinOverlayColors]); light theme is a warm "parchment".
 */
object LuxinPalette {
    // Dark — in tone with the overlay
    val DarkBackground = Color(0xFF141319)
    val DarkSurface = Color(0xFF1C1B22)
    val DarkSurfaceHigh = Color(0xFF262430)
    val DarkText = Color(0xFFECE5D8)
    val DarkGold = Color(0xFFD3BC8E)
    val DarkOnGold = Color(0xFF2A2418)

    // Light — parchment
    val LightBackground = Color(0xFFF3EBDC)
    val LightSurface = Color(0xFFFBF6EC)
    val LightSurfaceHigh = Color(0xFFEADFC9)
    val LightText = Color(0xFF3B2F22)
    val LightGold = Color(0xFF8C6A2F)
    val LightOnGold = Color(0xFFFFFBF3)

    val Success = Color(0xFF67D68B)
    val SuccessOnLight = Color(0xFF2F7A47)
    val Warning = Color(0xFFF0C65A)
    val WarningOnLight = Color(0xFF9A6B00)
    val Danger = Color(0xFFE56B6F)
    val DangerOnLight = Color(0xFFB3363B)
}

/** Semantic colours not covered by Material's scheme. */
@Immutable
data class LuxinExtraColors(
    val success: Color,
    val warning: Color,
    val goldSubtleFill: Color,
    val goldBorder: Color,
    val isDark: Boolean
)

val LocalLuxinColors = staticCompositionLocalOf {
    LuxinExtraColors(
        success = LuxinPalette.Success,
        warning = LuxinPalette.Warning,
        goldSubtleFill = LuxinPalette.DarkGold.copy(alpha = 0.08f),
        goldBorder = LuxinPalette.DarkGold.copy(alpha = 0.25f),
        isDark = true
    )
}

object LuxinColors {
    val extra: LuxinExtraColors
        @Composable @ReadOnlyComposable get() = LocalLuxinColors.current
}

/** 8-pt spacing tokens. */
object Spacing {
    val xs = 4.dp
    val s = 8.dp
    val m = 12.dp
    val l = 16.dp
    val xl = 24.dp
    val xxl = 32.dp
    /** Minimum touch target. */
    val touch = 48.dp
}

private val DarkColorScheme = darkColorScheme(
    primary = LuxinPalette.DarkGold,
    onPrimary = LuxinPalette.DarkOnGold,
    primaryContainer = Color(0xFF3A3324),
    onPrimaryContainer = LuxinPalette.DarkGold,
    secondary = Color(0xFFBFB39A),
    onSecondary = LuxinPalette.DarkOnGold,
    secondaryContainer = LuxinPalette.DarkSurfaceHigh,
    onSecondaryContainer = LuxinPalette.DarkText,
    tertiary = LuxinPalette.Success,
    onTertiary = LuxinPalette.DarkOnGold,
    error = LuxinPalette.Danger,
    onError = LuxinPalette.DarkOnGold,
    background = LuxinPalette.DarkBackground,
    onBackground = LuxinPalette.DarkText,
    surface = LuxinPalette.DarkBackground,
    onSurface = LuxinPalette.DarkText,
    surfaceVariant = LuxinPalette.DarkSurfaceHigh,
    onSurfaceVariant = LuxinPalette.DarkText.copy(alpha = 0.7f),
    surfaceContainerLowest = Color(0xFF0F0E13),
    surfaceContainerLow = Color(0xFF18171D),
    surfaceContainer = LuxinPalette.DarkSurface,
    surfaceContainerHigh = LuxinPalette.DarkSurfaceHigh,
    surfaceContainerHighest = Color(0xFF302D3A),
    outline = LuxinPalette.DarkGold.copy(alpha = 0.35f),
    outlineVariant = LuxinPalette.DarkText.copy(alpha = 0.12f)
)

private val LightColorScheme = lightColorScheme(
    primary = LuxinPalette.LightGold,
    onPrimary = LuxinPalette.LightOnGold,
    primaryContainer = Color(0xFFEBD9B4),
    onPrimaryContainer = Color(0xFF4A3712),
    secondary = Color(0xFF6E5B3E),
    onSecondary = LuxinPalette.LightOnGold,
    secondaryContainer = LuxinPalette.LightSurfaceHigh,
    onSecondaryContainer = LuxinPalette.LightText,
    tertiary = LuxinPalette.SuccessOnLight,
    onTertiary = LuxinPalette.LightOnGold,
    error = LuxinPalette.DangerOnLight,
    onError = LuxinPalette.LightOnGold,
    background = LuxinPalette.LightBackground,
    onBackground = LuxinPalette.LightText,
    surface = LuxinPalette.LightBackground,
    onSurface = LuxinPalette.LightText,
    surfaceVariant = LuxinPalette.LightSurfaceHigh,
    onSurfaceVariant = LuxinPalette.LightText.copy(alpha = 0.7f),
    surfaceContainerLowest = Color(0xFFFFFCF6),
    surfaceContainerLow = Color(0xFFF8F1E4),
    surfaceContainer = LuxinPalette.LightSurface,
    surfaceContainerHigh = Color(0xFFF1E7D4),
    surfaceContainerHighest = LuxinPalette.LightSurfaceHigh,
    outline = LuxinPalette.LightGold.copy(alpha = 0.45f),
    outlineVariant = LuxinPalette.LightText.copy(alpha = 0.12f)
)

/*
 * Typography: one family, 4 sizes (28 / 20 / 16 / 13 sp), 2 weights (Normal / SemiBold).
 * 28 — hero numbers; 20 — screen/section titles; 16 — titles of rows and body; 13 — captions/labels.
 */
private fun style(size: Int, line: Int, weight: FontWeight) = TextStyle(
    fontFamily = FontFamily.SansSerif,
    fontWeight = weight,
    fontSize = size.sp,
    lineHeight = line.sp
)

private val Hero = style(28, 34, FontWeight.SemiBold)
private val Title = style(20, 26, FontWeight.SemiBold)
private val BodyStrong = style(16, 22, FontWeight.SemiBold)
private val Body = style(16, 22, FontWeight.Normal)
private val CaptionStrong = style(13, 18, FontWeight.SemiBold)
private val Caption = style(13, 18, FontWeight.Normal)

private val LuxinTypography = Typography(
    displayLarge = Hero,
    displayMedium = Hero,
    displaySmall = Hero,
    headlineLarge = Hero,
    headlineMedium = Hero,
    headlineSmall = Title,
    titleLarge = Title,
    titleMedium = BodyStrong,
    titleSmall = CaptionStrong,
    bodyLarge = Body,
    bodyMedium = Body,
    bodySmall = Caption,
    labelLarge = CaptionStrong,
    labelMedium = CaptionStrong,
    labelSmall = Caption
)

@Composable
fun resolveDarkTheme(mode: AppThemeMode): Boolean = when (mode) {
    AppThemeMode.SYSTEM -> isSystemInDarkTheme()
    AppThemeMode.DARK -> true
    AppThemeMode.LIGHT -> false
}

@Composable
fun LuxinTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme
    val extra = if (darkTheme) {
        LuxinExtraColors(
            success = LuxinPalette.Success,
            warning = LuxinPalette.Warning,
            goldSubtleFill = LuxinPalette.DarkGold.copy(alpha = 0.08f),
            goldBorder = LuxinPalette.DarkGold.copy(alpha = 0.25f),
            isDark = true
        )
    } else {
        LuxinExtraColors(
            success = LuxinPalette.SuccessOnLight,
            warning = LuxinPalette.WarningOnLight,
            goldSubtleFill = LuxinPalette.LightGold.copy(alpha = 0.08f),
            goldBorder = LuxinPalette.LightGold.copy(alpha = 0.30f),
            isDark = false
        )
    }
    androidx.compose.runtime.CompositionLocalProvider(LocalLuxinColors provides extra) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = LuxinTypography,
            content = content
        )
    }
}
