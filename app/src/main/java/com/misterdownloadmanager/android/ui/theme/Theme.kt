package com.misterdownloadmanager.android.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

data class VdmExtendedColors(
    val go: Color,
    val onGo: Color,
    val success: Color,
    val warning: Color,
)

val LocalVdmColors = staticCompositionLocalOf {
    VdmExtendedColors(
        go = VdmLightGo,
        onGo = VdmLightOnGo,
        success = VdmLightSuccess,
        warning = VdmLightWarning,
    )
}

private val LightColorScheme = lightColorScheme(
    primary = VdmLightPrimary,
    onPrimary = VdmLightOnPrimary,
    primaryContainer = VdmLightPrimaryContainer,
    onPrimaryContainer = VdmLightOnPrimaryContainer,
    secondary = VdmLightPrimary,
    onSecondary = VdmLightOnPrimary,
    secondaryContainer = VdmLightSecondaryContainer,
    onSecondaryContainer = VdmLightOnSecondaryContainer,
    background = VdmLightSurface,
    onBackground = VdmLightOnSurface,
    surface = VdmLightSurface,
    onSurface = VdmLightOnSurface,
    surfaceVariant = VdmLightContainer,
    onSurfaceVariant = VdmLightOnSurfaceVariant,
    surfaceContainerLowest = VdmLightSurface,
    surfaceContainerLow = VdmLightContainerLow,
    surfaceContainer = VdmLightContainer,
    surfaceContainerHigh = VdmLightContainerHigh,
    surfaceContainerHighest = VdmLightContainerHighest,
    outline = VdmLightOutline,
    outlineVariant = VdmLightOutlineVariant,
    error = VdmLightError,
    onError = VdmLightOnError,
    errorContainer = VdmLightErrorContainer,
    onErrorContainer = VdmLightOnErrorContainer,
)

private val DarkColorScheme = darkColorScheme(
    primary = VdmDarkPrimary,
    onPrimary = VdmDarkOnPrimary,
    primaryContainer = VdmDarkPrimaryContainer,
    onPrimaryContainer = VdmDarkOnPrimaryContainer,
    secondary = VdmDarkPrimary,
    onSecondary = VdmDarkOnPrimary,
    secondaryContainer = VdmDarkSecondaryContainer,
    onSecondaryContainer = VdmDarkOnSecondaryContainer,
    background = VdmDarkSurface,
    onBackground = VdmDarkOnSurface,
    surface = VdmDarkSurface,
    onSurface = VdmDarkOnSurface,
    surfaceVariant = VdmDarkContainer,
    onSurfaceVariant = VdmDarkOnSurfaceVariant,
    surfaceContainerLowest = VdmDarkSurface,
    surfaceContainerLow = VdmDarkContainerLow,
    surfaceContainer = VdmDarkContainer,
    surfaceContainerHigh = VdmDarkContainerHigh,
    surfaceContainerHighest = VdmDarkContainerHighest,
    outline = VdmDarkOutline,
    outlineVariant = VdmDarkOutlineVariant,
    error = VdmDarkError,
    onError = VdmDarkOnError,
    errorContainer = VdmDarkErrorContainer,
    onErrorContainer = VdmDarkOnErrorContainer,
)

private val VdmShapes = Shapes(
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun VdmTheme(
    themeMode: String = "system",
    content: @Composable () -> Unit,
) {
    val darkTheme = when (themeMode) {
        "dark" -> true
        "light" -> false
        else -> isSystemInDarkTheme()
    }
    val colors = if (darkTheme) DarkColorScheme else LightColorScheme
    val ext = if (darkTheme) {
        VdmExtendedColors(
            go = VdmDarkGo,
            onGo = VdmDarkOnGo,
            success = VdmDarkSuccess,
            warning = VdmDarkWarning,
        )
    } else {
        VdmExtendedColors(
            go = VdmLightGo,
            onGo = VdmLightOnGo,
            success = VdmLightSuccess,
            warning = VdmLightWarning,
        )
    }

    CompositionLocalProvider(LocalVdmColors provides ext) {
        MaterialTheme(
            colorScheme = colors,
            typography = VdmTypography,
            shapes = VdmShapes,
            content = content,
        )
    }
}
