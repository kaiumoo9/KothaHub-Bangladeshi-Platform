package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

enum class AppThemeMode {
    SYSTEM,
    LIGHT,
    DARK
}

private val LightColorScheme = lightColorScheme(
    primary = SocialBlue,
    onPrimary = Color.White,
    primaryContainer = SocialBlueTint,
    onPrimaryContainer = SocialBlueInk,
    secondary = SocialBlueDeep,
    onSecondary = Color.White,
    secondaryContainer = LightPillSurface,
    onSecondaryContainer = LightTextPrimary,
    tertiary = OnlineGreen,
    onTertiary = Color.White,
    error = AlertRed,
    onError = Color.White,
    background = LightFeedBackground,
    onBackground = LightTextPrimary,
    surface = LightCardSurface,
    onSurface = LightTextPrimary,
    surfaceVariant = LightPillSurface,
    onSurfaceVariant = LightTextSecondary,
    outline = LightBorder,
    outlineVariant = LightPillSurface
)

private val DarkColorScheme = darkColorScheme(
    primary = SocialBlueDark,
    onPrimary = Color(0xFF002D6D),
    primaryContainer = SocialBlueDarkContainer,
    onPrimaryContainer = SocialBlueDarkOnContainer,
    secondary = SocialBlue,
    onSecondary = Color.White,
    secondaryContainer = DarkPillSurface,
    onSecondaryContainer = DarkTextPrimary,
    tertiary = OnlineGreen,
    onTertiary = Color.White,
    error = AlertRed,
    onError = Color.White,
    background = DarkFeedBackground,
    onBackground = DarkTextPrimary,
    surface = DarkCardSurface,
    onSurface = DarkTextPrimary,
    surfaceVariant = DarkPillSurface,
    onSurfaceVariant = DarkTextSecondary,
    outline = DarkBorder,
    outlineVariant = DarkPillSurface
)

@Composable
fun KothaHubTheme(
    themeMode: AppThemeMode = AppThemeMode.SYSTEM,
    content: @Composable () -> Unit
) {
    val useDarkTheme = when (themeMode) {
        AppThemeMode.SYSTEM -> isSystemInDarkTheme()
        AppThemeMode.LIGHT -> false
        AppThemeMode.DARK -> true
    }

    MaterialTheme(
        colorScheme = if (useDarkTheme) DarkColorScheme else LightColorScheme,
        typography = KothaHubTypography,
        content = content
    )
}
