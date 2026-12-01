package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val DarkColorScheme = darkColorScheme(
    primary = BioluminescentTeal,
    onPrimary = ObsidianVoid,
    primaryContainer = Color(0xFF113838),
    onPrimaryContainer = TealGlow,
    secondary = AmberSignal,
    onSecondary = ObsidianVoid,
    secondaryContainer = Color(0xFF332611),
    onSecondaryContainer = Color(0xFFFCD34D),
    tertiary = EmeraldShield,
    onTertiary = ObsidianVoid,
    background = ObsidianVoid,
    onBackground = IceWhite,
    surface = MidnightSlate,
    onSurface = IceWhite,
    surfaceVariant = ElevatedCharcoal,
    onSurfaceVariant = MutedSlate,
    outline = SubtleBorderDark,
    error = CoralAlert,
    onError = ObsidianVoid
)

private val LightColorScheme = lightColorScheme(
    primary = LightModeTeal,
    onPrimary = Color.White,
    primaryContainer = LightModeTealContainer,
    onPrimaryContainer = Color(0xFF042F2E),
    secondary = Color(0xFFD97706),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFFEF3C7),
    onSecondaryContainer = Color(0xFF451A03),
    tertiary = Color(0xFF059669),
    onTertiary = Color.White,
    background = AlabasterCanvas,
    onBackground = InkCharcoal,
    surface = CrispSurface,
    onSurface = InkCharcoal,
    surfaceVariant = SoftSlateSurface,
    onSurfaceVariant = SecondaryInk,
    outline = SubtleBorderLight,
    error = Color(0xFFDC2626),
    onError = Color.White
)

private val EchoVaultShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp)
)

@Composable
fun EchoVaultTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme
    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        shapes = EchoVaultShapes,
        content = content
    )
}
