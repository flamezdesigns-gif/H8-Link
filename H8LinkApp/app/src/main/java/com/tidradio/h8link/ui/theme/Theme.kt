package com.tidradio.h8link.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object H8Colors {
    val BgObsidian = Color(0xFF0A0E13)
    val SurfaceCard = Color(0xFF121A23)
    val SurfaceElevated = Color(0xFF1A2532)
    val BorderSubtle = Color(0xFF263547)
    val LcdBackground = Color(0xFF07131B)
    val LcdActiveGlow = Color(0xFF0D2332)

    val AmberPrimary = Color(0xFFFFB300)
    val AmberDim = Color(0xFF5C4204)
    val CyanTelemetry = Color(0xFF00E5FF)
    val CyanDim = Color(0xFF083945)
    val RxGreen = Color(0xFF00E676)
    val RxGreenDim = Color(0xFF0A3A24)
    val TxRed = Color(0xFFFF3B30)
    val TxRedDim = Color(0xFF4B1211)
    val PurpleAccent = Color(0xFFB388FF)

    val TextPrimary = Color(0xFFEAF1F8)
    val TextSecondary = Color(0xFF8FA3B8)
    val TextMuted = Color(0xFF5C7085)
}

private val TacticalDarkScheme = darkColorScheme(
    primary = H8Colors.AmberPrimary,
    onPrimary = Color(0xFF140D00),
    primaryContainer = H8Colors.AmberDim,
    onPrimaryContainer = Color(0xFFFFE082),
    secondary = H8Colors.CyanTelemetry,
    onSecondary = Color(0xFF001F24),
    secondaryContainer = H8Colors.CyanDim,
    onSecondaryContainer = Color(0xFFA7F3FF),
    tertiary = H8Colors.RxGreen,
    onTertiary = Color(0xFF00210E),
    background = H8Colors.BgObsidian,
    onBackground = H8Colors.TextPrimary,
    surface = H8Colors.SurfaceCard,
    onSurface = H8Colors.TextPrimary,
    surfaceVariant = H8Colors.SurfaceElevated,
    onSurfaceVariant = H8Colors.TextSecondary,
    outline = H8Colors.BorderSubtle,
    error = H8Colors.TxRed,
    onError = Color.White
)

private val H8Typography = Typography(
    headlineMedium = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 22.sp,
        letterSpacing = 0.2.sp,
        color = H8Colors.TextPrimary
    ),
    titleMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        letterSpacing = 0.15.sp,
        color = H8Colors.TextPrimary
    ),
    labelLarge = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        letterSpacing = 0.5.sp
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        color = H8Colors.TextPrimary
    ),
    bodySmall = TextStyle(
        fontSize = 12.sp,
        color = H8Colors.TextSecondary
    )
)

val MonoFrequencyStyle = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontWeight = FontWeight.Bold,
    letterSpacing = 1.0.sp
)

@Composable
fun H8LinkTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = TacticalDarkScheme,
        typography = H8Typography,
        content = content
    )
}
