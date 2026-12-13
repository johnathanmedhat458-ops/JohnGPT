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
import com.example.data.model.ThemePreference

private val LightColorScheme = lightColorScheme(
    primary = TerracottaPrimary,
    onPrimary = Color.White,
    primaryContainer = TerracottaContainer,
    onPrimaryContainer = TerracottaOnContainer,
    secondary = SageSecondary,
    onSecondary = Color.White,
    secondaryContainer = SageContainer,
    onSecondaryContainer = SageOnContainer,
    background = WarmPaperBg,
    onBackground = WarmCharcoalInk,
    surface = WarmPaperSurface,
    onSurface = WarmCharcoalInk,
    surfaceVariant = WarmPaperSurfaceVariant,
    onSurfaceVariant = WarmSlateMuted,
    surfaceContainerLow = WarmPaperSurfaceVariant,
    surfaceContainer = WarmPaperSurfaceVariant,
    surfaceContainerHigh = WarmPaperSurfaceHigh,
    outline = WarmOutline,
    outlineVariant = WarmOutline,
    error = ErrorLight,
    onError = Color.White,
    errorContainer = ErrorContainerLight,
    onErrorContainer = OnErrorContainerLight
)

private val DarkColorScheme = darkColorScheme(
    primary = TerracottaDarkPrimary,
    onPrimary = Color(0xFF1F1612),
    primaryContainer = TerracottaDarkContainer,
    onPrimaryContainer = TerracottaDarkOnContainer,
    secondary = SageDarkSecondary,
    onSecondary = Color(0xFF14211A),
    secondaryContainer = SageDarkContainer,
    onSecondaryContainer = SageDarkOnContainer,
    background = CharcoalInkBg,
    onBackground = WarmIvoryInk,
    surface = CharcoalInkSurface,
    onSurface = WarmIvoryInk,
    surfaceVariant = CharcoalSurfaceVariant,
    onSurfaceVariant = WarmAshMuted,
    surfaceContainerLow = CharcoalInkSurface,
    surfaceContainer = CharcoalSurfaceVariant,
    surfaceContainerHigh = CharcoalSurfaceHigh,
    outline = CharcoalOutline,
    outlineVariant = CharcoalOutline,
    error = ErrorDark,
    onError = Color(0xFF601410),
    errorContainer = ErrorContainerDark,
    onErrorContainer = OnErrorContainerDark
)

private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun JohnGptTheme(
    themePreference: ThemePreference = ThemePreference.LIGHT,
    content: @Composable () -> Unit
) {
    val isDark = when (themePreference) {
        ThemePreference.LIGHT -> false
        ThemePreference.DARK -> true
        ThemePreference.SYSTEM -> isSystemInDarkTheme()
    }
    MaterialTheme(
        colorScheme = if (isDark) DarkColorScheme else LightColorScheme,
        typography = AppTypography,
        shapes = AppShapes,
        content = content
    )
}
