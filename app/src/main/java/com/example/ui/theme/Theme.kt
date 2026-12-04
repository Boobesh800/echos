package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val RoyalGoldRedColorScheme = darkColorScheme(
    primary = CrimsonRedPrimary,
    onPrimary = PureBlack,
    primaryContainer = CoralRedContainer,
    onPrimaryContainer = PureBlack,
    secondary = BurnishedGoldSecondary,
    onSecondary = PureBlack,
    secondaryContainer = SoftGoldContainer,
    onSecondaryContainer = PureBlack,
    tertiary = RichAmberTertiary,
    onTertiary = PureBlack,
    background = RoyalGoldCanvas,
    onBackground = PureBlack,
    surface = LuminousGoldSurface,
    onSurface = PureBlack,
    surfaceVariant = CoralRedContainer,
    onSurfaceVariant = SoftBlackInk,
    outline = CrimsonOutline,
    error = ScarletError,
    onError = PureBlack,
    errorContainer = CoralRedContainer,
    onErrorContainer = PureBlack
)

private val ChampagneGoldRedColorScheme = lightColorScheme(
    primary = SoftCrimsonPrimary,
    onPrimary = PureBlack,
    primaryContainer = PaleCoralContainer,
    onPrimaryContainer = PureBlack,
    secondary = BurnishedGoldSecondary,
    onSecondary = PureBlack,
    secondaryContainer = SoftGoldContainer,
    onSecondaryContainer = PureBlack,
    tertiary = RichAmberTertiary,
    onTertiary = PureBlack,
    background = ChampagneGoldCanvas,
    onBackground = PureBlack,
    surface = BrightGoldSurface,
    onSurface = PureBlack,
    surfaceVariant = RoseGoldVariant,
    onSurfaceVariant = SoftBlackInk,
    outline = WarmGoldOutline,
    error = ScarletError,
    onError = PureBlack,
    errorContainer = RoseGoldVariant,
    onErrorContainer = PureBlack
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
    val colorScheme = if (darkTheme) RoyalGoldRedColorScheme else ChampagneGoldRedColorScheme
    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        shapes = EchoVaultShapes,
        content = content
    )
}
