package io.nanokernel.sample.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// Ink on cool paper with one burnt-orange action colour; every on* pair and the outline are at least 4.5:1.
// Every role a component here reads is set (sheet, menu, snackbar, progress track), so none falls back to the
// Material baseline lavender.
private val Light = lightColorScheme(
    primary = Color(0xFF9A3F00),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFFFDBC9),
    onPrimaryContainer = Color(0xFF331100),
    inversePrimary = Color(0xFFFFB68E),
    secondary = Color(0xFF4F5B66),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFDDE3E9),
    onSecondaryContainer = Color(0xFF151B24),
    surface = Color(0xFFF6F8F9),
    onSurface = Color(0xFF151B24),
    surfaceVariant = Color(0xFFE3E8EC),
    onSurfaceVariant = Color(0xFF424C57),
    surfaceContainerLowest = Color(0xFFF6F8F9),
    surfaceContainerLow = Color(0xFFF1F4F6),
    surfaceContainer = Color(0xFFEEF1F3),
    surfaceContainerHigh = Color(0xFFE8ECEF),
    surfaceContainerHighest = Color(0xFFE3E8EC),
    inverseSurface = Color(0xFF2A3038),
    inverseOnSurface = Color(0xFFEEF1F3),
    outline = Color(0xFF5F6974),
    outlineVariant = Color(0xFFC9D0D6),
    background = Color(0xFFF6F8F9),
    onBackground = Color(0xFF151B24),
    error = Color(0xFFB3261E),
    onError = Color(0xFFFFFFFF)
)

private val Dark = darkColorScheme(
    primary = Color(0xFFFFB68E),
    onPrimary = Color(0xFF552000),
    primaryContainer = Color(0xFF7A3000),
    onPrimaryContainer = Color(0xFFFFDBC9),
    inversePrimary = Color(0xFF9A3F00),
    secondary = Color(0xFFB9C3CD),
    onSecondary = Color(0xFF232D37),
    secondaryContainer = Color(0xFF39434D),
    onSecondaryContainer = Color(0xFFDDE3E9),
    surface = Color(0xFF11151B),
    onSurface = Color(0xFFE1E5EA),
    surfaceVariant = Color(0xFF2B323A),
    onSurfaceVariant = Color(0xFFC0C8D0),
    surfaceContainerLowest = Color(0xFF0C1015),
    surfaceContainerLow = Color(0xFF161A20),
    surfaceContainer = Color(0xFF1A1F26),
    surfaceContainerHigh = Color(0xFF242A31),
    surfaceContainerHighest = Color(0xFF2B323A),
    inverseSurface = Color(0xFFE1E5EA),
    inverseOnSurface = Color(0xFF2A3038),
    outline = Color(0xFF8A939C),
    outlineVariant = Color(0xFF3F4750),
    background = Color(0xFF11151B),
    onBackground = Color(0xFFE1E5EA),
    error = Color(0xFFF2B8B5),
    onError = Color(0xFF601410)
)

@Composable
fun NanoKernelTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light, content = content)
}
