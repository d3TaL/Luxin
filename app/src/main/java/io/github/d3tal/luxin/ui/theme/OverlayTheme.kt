package io.github.d3tal.luxin.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * Genshin-inspired dark translucent palette for the in-game overlay.
 *
 * Follows 60/30/10 hierarchy:
 * - 60% dark translucent surfaces ([PanelSurface], [CardSurface])
 * - 30% warm cream text & neutral chrome ([CreamText], [CreamSecondary], [CreamMuted])
 * - 10% warm gold accent ([GoldAccent], [GoldBorder])
 */
object LuxinOverlayColors {
    val PanelSurface = Color(0xE01C1B22)
    val PanelSurfaceSolid = Color(0xFF1C1B22)
    val CardSurface = Color(0xCC262430)
    val HandleSurface = Color(0xD61C1B22)

    val CreamText = Color(0xFFECE5D8)
    val CreamSecondary = Color(0xCCECE5D8) // 80%
    val CreamMuted = Color(0x99ECE5D8) // 60%

    val GoldAccent = Color(0xFFD3BC8E)
    val GoldSubtleFill = Color(0x14D3BC8E) // ~8%
    val GoldBorder = Color(0x40D3BC8E) // 25%
    val GoldBorderSoft = Color(0x26D3BC8E) // 15%

    val StatusTracking = Color(0xFF67D68B)
    val StatusUncertain = Color(0xFFF0C65A)
    val StatusOff = Color(0xFF8E8A99)
    val StatusError = Color(0xFFE56B6F)
    val DangerFill = Color(0x24E56B6F)
    val DangerBorder = Color(0x55E56B6F)

    val Divider = Color(0x1FECE5D8)
}

/**
 * Constrained typography scale (4 sizes, 2 weights) for quick in-game scanning.
 */
object LuxinOverlayTypography {
    val Header = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp,
        color = LuxinOverlayColors.CreamText
    )
    val Title = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 19.sp,
        color = LuxinOverlayColors.CreamText
    )
    val Body = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        color = LuxinOverlayColors.CreamSecondary
    )
    val Caption = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 11.sp,
        lineHeight = 15.sp,
        color = LuxinOverlayColors.CreamMuted
    )
    val Mono = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Normal,
        fontSize = 11.sp,
        lineHeight = 15.sp,
        color = LuxinOverlayColors.CreamSecondary
    )
}

private val OverlayDarkColorScheme = darkColorScheme(
    primary = LuxinOverlayColors.GoldAccent,
    onPrimary = Color(0xFF1C1B22),
    secondary = LuxinOverlayColors.StatusTracking,
    onSecondary = Color(0xFF1C1B22),
    tertiary = LuxinOverlayColors.StatusUncertain,
    error = LuxinOverlayColors.StatusError,
    onError = Color(0xFF1C1B22),
    background = LuxinOverlayColors.PanelSurfaceSolid,
    onBackground = LuxinOverlayColors.CreamText,
    surface = LuxinOverlayColors.CardSurface,
    onSurface = LuxinOverlayColors.CreamText,
    outline = LuxinOverlayColors.GoldBorder
)

private val OverlayMaterialTypography = Typography(
    titleMedium = LuxinOverlayTypography.Header,
    titleSmall = LuxinOverlayTypography.Title,
    bodyMedium = LuxinOverlayTypography.Body,
    bodySmall = LuxinOverlayTypography.Caption,
    labelMedium = LuxinOverlayTypography.Title,
    labelSmall = LuxinOverlayTypography.Caption
)

@Composable
fun LuxinOverlayTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = OverlayDarkColorScheme,
        typography = OverlayMaterialTypography,
        content = content
    )
}
