package dev.finevolume.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import dev.finevolume.app.data.AppThemeStyle

object NordicAuroraPalette {
    // Dark Mode OLED & Matte Nordic
    val DarkBackground = Color(0xFF0A0E10)
    val DarkSurface = Color(0xFF121C20)
    val DarkSurfaceVariant = Color(0xFF17242A)
    val DarkOverlaySurface = Color(0xF0121C20)
    val DarkCaptionSurface = Color(0xEE121C20)
    val DarkBorder = Color(0x662A4A46)
    val DarkTrackInactive = Color(0xFF1C2A30)
    val DarkTextPrimary = Color(0xFFE6F4F1)
    val DarkTextSecondary = Color(0xFF94B0AC)
    val DarkDotInactive = Color(0xFF3B5450)

    // Light Mode Clean Nordic
    val LightBackground = Color(0xFFF2F7F6)
    val LightSurface = Color(0xFFF7FBFA)
    val LightSurfaceVariant = Color(0xFFE6F0EE)
    val LightOverlaySurface = Color(0xF2F2F7F6)
    val LightCaptionSurface = Color(0xF0F2F7F6)
    val LightBorder = Color(0x3310756F)
    val LightTrackInactive = Color(0xFFDCE7E5)
    val LightTextPrimary = Color(0xFF0F1F1D)
    val LightTextSecondary = Color(0xFF4A6561)
    val LightDotInactive = Color(0xFFA7C4BE)

    // Aurora Teal-Emerald Accents (anchored to #10756F)
    val EmeraldPrimary = Color(0xFF10756F)
    val EmeraldLuminous = Color(0xFF22A69E)
    val EmeraldMist = Color(0xFF7AD8D1)
    val EmeraldDarkContainer = Color(0xFF0B2B29)
    val EmeraldLightContainer = Color(0xFFCFF0ED)

    // Harmonic Category Accents
    // Glacier Blue -> Live Caption (CC)
    val GlacierBgDark = Color(0xFF142A3E)
    val GlacierFgDark = Color(0xFFA5DAF8)
    val GlacierBgLight = Color(0xFFE0F2FE)
    val GlacierFgLight = Color(0xFF0369A1)

    // Dusk Violet -> Appearance / Theme & Overlay
    val VioletBgDark = Color(0xFF241E3A)
    val VioletFgDark = Color(0xFFC4B5FD)
    val VioletBgLight = Color(0xFFEDE9FE)
    val VioletFgLight = Color(0xFF6D28D9)

    // Warm Obsidian Gold -> Shizuku / System & Audio Routing
    val GoldBgDark = Color(0xFF1E2226)
    val GoldFgDark = Color(0xFFDABA80)
    val GoldBgLight = Color(0xFFFEF3C7)
    val GoldFgLight = Color(0xFF92400E)
}

private val DefaultMagicOsDarkColorScheme = darkColorScheme()

private val NordicAuroraDarkColorScheme = darkColorScheme(
    primary = NordicAuroraPalette.EmeraldPrimary,
    onPrimary = Color(0xFFE6F4F1),
    primaryContainer = NordicAuroraPalette.EmeraldDarkContainer,
    onPrimaryContainer = NordicAuroraPalette.EmeraldMist,
    secondary = NordicAuroraPalette.EmeraldLuminous,
    onSecondary = Color(0xFF0A0E10),
    secondaryContainer = NordicAuroraPalette.DarkSurfaceVariant,
    onSecondaryContainer = NordicAuroraPalette.DarkTextPrimary,
    background = NordicAuroraPalette.DarkBackground,
    onBackground = NordicAuroraPalette.DarkTextPrimary,
    surface = NordicAuroraPalette.DarkSurface,
    onSurface = NordicAuroraPalette.DarkTextPrimary,
    surfaceVariant = NordicAuroraPalette.DarkSurfaceVariant,
    onSurfaceVariant = NordicAuroraPalette.DarkTextSecondary,
    outline = Color(0xFF2A4A46),
    outlineVariant = NordicAuroraPalette.DarkBorder
)

private val NordicAuroraLightColorScheme = lightColorScheme(
    primary = NordicAuroraPalette.EmeraldPrimary,
    onPrimary = Color.White,
    primaryContainer = NordicAuroraPalette.EmeraldLightContainer,
    onPrimaryContainer = NordicAuroraPalette.LightTextPrimary,
    secondary = NordicAuroraPalette.EmeraldPrimary,
    onSecondary = Color.White,
    secondaryContainer = NordicAuroraPalette.LightSurfaceVariant,
    onSecondaryContainer = NordicAuroraPalette.LightTextPrimary,
    background = NordicAuroraPalette.LightBackground,
    onBackground = NordicAuroraPalette.LightTextPrimary,
    surface = NordicAuroraPalette.LightSurface,
    onSurface = NordicAuroraPalette.LightTextPrimary,
    surfaceVariant = NordicAuroraPalette.LightSurfaceVariant,
    onSurfaceVariant = NordicAuroraPalette.LightTextSecondary,
    outline = Color(0xFF6B9E94),
    outlineVariant = NordicAuroraPalette.LightBorder
)

@Composable
fun FineVolumeTheme(
    themeStyle: AppThemeStyle = AppThemeStyle.MAGIC_OS,
    content: @Composable () -> Unit
) {
    val isDark = isSystemInDarkTheme()
    val colorScheme = when (themeStyle) {
        AppThemeStyle.MAGIC_OS -> DefaultMagicOsDarkColorScheme
        AppThemeStyle.NORDIC_AURORA -> if (isDark) NordicAuroraDarkColorScheme else NordicAuroraLightColorScheme
    }
    MaterialTheme(
        colorScheme = colorScheme,
        content = content
    )
}
