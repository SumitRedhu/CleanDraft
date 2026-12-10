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

private val LightColorScheme = lightColorScheme(
    primary = VermilionSeal,
    onPrimary = Color.White,
    primaryContainer = VermilionContainer,
    onPrimaryContainer = OnVermilionContainer,
    secondary = CobaltInk,
    onSecondary = Color.White,
    secondaryContainer = CobaltContainer,
    onSecondaryContainer = OnCobaltContainer,
    tertiary = EmeraldVerified,
    onTertiary = Color.White,
    tertiaryContainer = EmeraldContainer,
    onTertiaryContainer = OnEmeraldContainer,
    background = IvoryPaper,
    onBackground = InkObsidian,
    surface = CrispSheet,
    onSurface = InkObsidian,
    surfaceVariant = WarmSand,
    onSurfaceVariant = InkMuted,
    surfaceContainerLow = IvoryPaper,
    surfaceContainer = WarmSand,
    surfaceContainerHigh = Color(0xFFE9E3D7),
    outline = HairlineBorder,
    outlineVariant = Color(0xFFEBE6DB),
    error = Color(0xFFB3261E),
    onError = Color.White
)

private val DarkColorScheme = darkColorScheme(
    primary = CoralSeal,
    onPrimary = Color(0xFF2B0905),
    primaryContainer = CoralContainer,
    onPrimaryContainer = Color(0xFFFFDAD4),
    secondary = IceCobalt,
    onSecondary = Color(0xFF0A1D3D),
    secondaryContainer = IceCobaltContainer,
    onSecondaryContainer = Color(0xFFD6E4FF),
    tertiary = MintVerified,
    onTertiary = Color(0xFF04291A),
    tertiaryContainer = MintContainer,
    onTertiaryContainer = Color(0xFFC2F7DF),
    background = SlateObsidian,
    onBackground = ParchmentLight,
    surface = SlateSurface,
    onSurface = ParchmentLight,
    surfaceVariant = SlateSurfaceHigh,
    onSurfaceVariant = ParchmentMuted,
    surfaceContainerLow = SlateObsidian,
    surfaceContainer = SlateSurface,
    surfaceContainerHigh = SlateSurfaceHigh,
    outline = SlateBorder,
    outlineVariant = Color(0xFF272D38),
    error = Color(0xFFF2B8B5),
    onError = Color(0xFF601410)
)

private val CleanDraftShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun CleanDraftTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme

    MaterialTheme(
        colorScheme = colorScheme,
        typography = CleanDraftTypography,
        shapes = CleanDraftShapes,
        content = content
    )
}
