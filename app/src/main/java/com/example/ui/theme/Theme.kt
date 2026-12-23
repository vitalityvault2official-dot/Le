package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val CinderDarkColorScheme = darkColorScheme(
    primary = CyberMint,
    onPrimary = VoidBlack,
    primaryContainer = CyberMintDim,
    onPrimaryContainer = CyberMintBright,
    secondary = IceCyan,
    onSecondary = VoidBlack,
    secondaryContainer = IceCyanDim,
    onSecondaryContainer = IceCyan,
    tertiary = EmberCoral,
    onTertiary = VoidBlack,
    tertiaryContainer = EmberCoralDim,
    onTertiaryContainer = EmberCoral,
    background = VoidBlack,
    onBackground = TextPrimary,
    surface = ObsidianSurface,
    onSurface = TextPrimary,
    surfaceVariant = SlateContainer,
    onSurfaceVariant = TextSecondary,
    surfaceContainerLowest = VoidBlack,
    surfaceContainerLow = ObsidianSurface,
    surfaceContainer = SlateContainer,
    surfaceContainerHigh = SlateContainerHigh,
    surfaceContainerHighest = SlateContainerHighest,
    outline = HairlineBorder,
    outlineVariant = SubtleBorder,
    error = EmberCoral,
    onError = VoidBlack,
)

val CinderShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun CinderTheme(
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = CinderDarkColorScheme,
        typography = CinderTypography,
        shapes = CinderShapes,
        content = content,
    )
}
