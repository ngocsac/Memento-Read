package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val MementoLightColorScheme = lightColorScheme(
    primary = DeepMoss,
    onPrimary = PurePaperWhite,
    primaryContainer = MossContainer,
    onPrimaryContainer = OnMossContainer,
    secondary = DeepSlate,
    onSecondary = PurePaperWhite,
    secondaryContainer = SlateContainer,
    onSecondaryContainer = OnSlateContainer,
    tertiary = WarmOchre,
    onTertiary = PurePaperWhite,
    tertiaryContainer = OchreContainer,
    onTertiaryContainer = OnOchreContainer,
    background = IvoryPaper,
    onBackground = DeepInk,
    surface = IvoryPaper,
    onSurface = DeepInk,
    surfaceVariant = WarmLinen,
    onSurfaceVariant = MutedInk,
    surfaceContainerLowest = PurePaperWhite,
    surfaceContainerLow = SoftParchment,
    surfaceContainer = WarmLinen,
    surfaceContainerHigh = SandDivider,
    surfaceContainerHighest = StoneOutline,
    outline = StoneOutline,
    outlineVariant = SandDivider,
    error = CrimsonError,
    onError = PurePaperWhite,
    errorContainer = CrimsonContainer,
    onErrorContainer = OnCrimsonContainer
)

private val MementoDarkColorScheme = darkColorScheme(
    primary = SoftSage,
    onPrimary = OnSoftSage,
    primaryContainer = SoftSageContainer,
    onPrimaryContainer = OnSoftSageContainer,
    secondary = SoftSlate,
    onSecondary = OnSoftSlate,
    secondaryContainer = SoftSlateContainer,
    onSecondaryContainer = OnSoftSlateContainer,
    tertiary = SoftOchre,
    onTertiary = OnSoftOchre,
    tertiaryContainer = SoftOchreContainer,
    onTertiaryContainer = OnSoftOchreContainer,
    background = NightMossGround,
    onBackground = NightParchmentInk,
    surface = NightMossGround,
    onSurface = NightParchmentInk,
    surfaceVariant = NightCard,
    onSurfaceVariant = NightMutedInk,
    surfaceContainerLowest = NightMossGround,
    surfaceContainerLow = NightCardLow,
    surfaceContainer = NightCard,
    surfaceContainerHigh = NightCardHigh,
    surfaceContainerHighest = NightOutline,
    outline = NightOutline,
    outlineVariant = NightDivider,
    error = SoftCrimson,
    onError = OnSoftCrimson,
    errorContainer = SoftCrimsonContainer,
    onErrorContainer = OnSoftCrimsonContainer
)

val MementoShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(24.dp)
)

@Composable
fun MementoReadTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) MementoDarkColorScheme else MementoLightColorScheme

    MaterialTheme(
        colorScheme = colorScheme,
        typography = MementoTypography,
        shapes = MementoShapes,
        content = content
    )
}
