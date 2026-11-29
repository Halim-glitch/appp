package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

@Immutable
data class NovaExtendedColors(
    val voidBlack: Color = NovaVoidBlack,
    val glassSurface: Color = NovaGlassSurface,
    val glassBorder: Color = NovaGlassBorder,
    val glassBorderSubtle: Color = NovaGlassBorderSubtle,
    val neonCyan: Color = NovaCyan,
    val electricPurple: Color = NovaPurple,
    val electricLavender: Color = NovaElectricLavender,
    val statusOnline: Color = NovaEmerald,
    val statusWarning: Color = NovaAmber
)

val LocalNovaColors = staticCompositionLocalOf { NovaExtendedColors() }

private val NovaDarkColorScheme = darkColorScheme(
    primary = NovaCyan,
    onPrimary = NovaVoidBlack,
    primaryContainer = NovaCyanMuted,
    onPrimaryContainer = NovaCyanSoft,
    secondary = NovaPurple,
    onSecondary = NovaTextPrimary,
    secondaryContainer = NovaPurpleDeep,
    onSecondaryContainer = NovaElectricLavender,
    tertiary = NovaEmerald,
    onTertiary = NovaVoidBlack,
    background = NovaVoidBlack,
    onBackground = NovaTextPrimary,
    surface = NovaObsidian,
    onSurface = NovaTextPrimary,
    surfaceVariant = NovaGraphiteMid,
    onSurfaceVariant = NovaTextSecondary,
    surfaceContainerLowest = NovaVoidBlack,
    surfaceContainerLow = NovaObsidian,
    surfaceContainer = NovaGraphiteLow,
    surfaceContainerHigh = NovaGraphiteMid,
    surfaceContainerHighest = NovaGraphiteHigh,
    outline = NovaGlassBorder,
    outlineVariant = NovaGlassBorderSubtle,
    error = NovaCrimson,
    onError = NovaTextPrimary,
    errorContainer = NovaCrimsonContainer,
    onErrorContainer = NovaCrimson
)

val NovaShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp)
)

object NovaThemeDefaults {
    val colors: NovaExtendedColors
        @Composable
        get() = LocalNovaColors.current
}

@Composable
fun NovaTheme(
    content: @Composable () -> Unit
) {
    CompositionLocalProvider(
        LocalNovaColors provides NovaExtendedColors()
    ) {
        MaterialTheme(
            colorScheme = NovaDarkColorScheme,
            typography = NovaTypography,
            shapes = NovaShapes,
            content = content
        )
    }
}
