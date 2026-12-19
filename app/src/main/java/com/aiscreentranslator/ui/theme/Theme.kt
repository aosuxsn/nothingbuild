package com.aiscreentranslator.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Color
import com.aiscreentranslator.domain.model.AppThemeMode

data class LiquidGlassStyleState(
    val isDark: Boolean = true,
    val frost: Float = 0.25f, // 0f = crystal clear liquid glass, 1f = frosted glass
    val primaryText: Color = Color(0xFFF8FAFC),
    val secondaryText: Color = Color(0xFFB4C2DA),
    val rimLight: Color = Color.White
)

val LocalLiquidGlass = compositionLocalOf { LiquidGlassStyleState() }

private val LiquidDarkColorScheme = darkColorScheme(
    primary = LiquidBlue,
    onPrimary = Color.White,
    primaryContainer = Color(0xFF172C54),
    onPrimaryContainer = Color(0xFFD8E9FF),
    secondary = CyanGlow,
    onSecondary = LiquidDarkBase,
    secondaryContainer = Color(0xFF102A3E),
    onSecondaryContainer = Color(0xFFCFF4FF),
    tertiary = OrbViolet,
    onTertiary = Color.White,
    background = LiquidDarkBase,
    onBackground = Color(0xFFF8FAFC),
    surface = Color(0xFF161B2E),
    onSurface = Color(0xFFF8FAFC),
    surfaceVariant = Color(0xFF212842),
    onSurfaceVariant = Color(0xFFB4C2DA),
    outline = Color(0x55FFFFFF),
    error = StatusError,
    onError = Color.White
)

private val LiquidLightColorScheme = lightColorScheme(
    primary = LiquidBlue,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDCEBFF),
    onPrimaryContainer = LiquidLightInk,
    secondary = Color(0xFF0284C7),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE0F2FE),
    onSecondaryContainer = LiquidLightInk,
    tertiary = Color(0xFF7C3AED),
    onTertiary = Color.White,
    background = LiquidLightBase,
    onBackground = LiquidLightInk,
    surface = Color(0xE8FFFFFF),
    onSurface = LiquidLightInk,
    surfaceVariant = Color(0xCCE8EEF8),
    onSurfaceVariant = Color(0xFF475569),
    outline = Color(0x99FFFFFF),
    error = Color(0xFFDC2626),
    onError = Color.White
)

@Composable
fun AiScreenTranslatorTheme(
    themeMode: AppThemeMode = AppThemeMode.LIQUID_GLASS_DARK,
    glassFrost: Float = 0.25f,
    content: @Composable () -> Unit
) {
    val isDark = when (themeMode) {
        AppThemeMode.LIQUID_GLASS_DARK -> true
        AppThemeMode.LIQUID_GLASS_LIGHT -> false
        AppThemeMode.SYSTEM -> isSystemInDarkTheme()
    }

    val styleState = LiquidGlassStyleState(
        isDark = isDark,
        frost = glassFrost.coerceIn(0f, 1f),
        primaryText = if (isDark) Color(0xFFF8FAFC) else LiquidLightInk,
        secondaryText = if (isDark) Color(0xFFB5C3DB) else Color(0xFF3E4F6B),
        rimLight = Color.White
    )

    CompositionLocalProvider(LocalLiquidGlass provides styleState) {
        MaterialTheme(
            colorScheme = if (isDark) LiquidDarkColorScheme else LiquidLightColorScheme,
            typography = AppTypography,
            content = content
        )
    }
}
