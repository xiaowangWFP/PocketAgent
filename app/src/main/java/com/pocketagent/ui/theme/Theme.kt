package com.pocketagent.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import com.pocketagent.data.prefs.AppSettingsPrefs

@Immutable
data class PocketColors(
    val isDark: Boolean,
    val bg: Color,
    val surface: Color,
    val surface2: Color,
    val userBubble: Color,
    val text: Color,
    val text2: Color,
    val text3: Color,
    val border: Color,
    val borderSoft: Color,
    val accent: Color,
    val accentStrong: Color,
    val accentSoft: Color,
    val success: Color,
    val successSoft: Color,
    val danger: Color,
    val dangerSoft: Color,
    val codeBg: Color,
    val switchOff: Color,
    val sendDisabled: Color,
    val sendDisabledFg: Color,
    val scrim: Color,
    val dsBg: Color,
    val dsFg: Color,
    val oaiBg: Color,
    val oaiFg: Color,
    val olBg: Color,
    val olFg: Color,
    val localBg: Color,
    val localFg: Color
)

val LightPocketColors = PocketColors(
    isDark = false,
    bg = Color(0xFFFAF9F5),
    surface = Color(0xFFFFFFFF),
    surface2 = Color(0xFFF0EEE6),
    userBubble = Color(0xFFEFEBE2),
    text = Color(0xFF1F1E1D),
    text2 = Color(0xFF6B6A65),
    text3 = Color(0xFF9C9A92),
    border = Color(0xFFE6E2D8),
    borderSoft = Color(0xFFEDEAE1),
    accent = Color(0xFFD97757),
    accentStrong = Color(0xFFC6613F),
    accentSoft = Color(0xFFF6E4DA),
    success = Color(0xFF4F8A5B),
    successSoft = Color(0xFFE5F0E7),
    danger = Color(0xFFC0453A),
    dangerSoft = Color(0xFFF9E5E2),
    codeBg = Color(0xFFF1EFE8),
    switchOff = Color(0xFFD9D5CA),
    sendDisabled = Color(0xFFDFDCD3),
    sendDisabledFg = Color(0xFF9C9A92),
    scrim = Color(0x5C1F1E1D),
    dsBg = Color(0xFFE4ECFA),
    dsFg = Color(0xFF2B4C8C),
    oaiBg = Color(0xFFE3F0EA),
    oaiFg = Color(0xFF236B50),
    olBg = Color(0xFFF6E4DA),
    olFg = Color(0xFFC6613F),
    localBg = Color(0xFFEDE8F7),
    localFg = Color(0xFF5B3E94)
)

val DarkPocketColors = PocketColors(
    isDark = true,
    bg = Color(0xFF262624),
    surface = Color(0xFF30302E),
    surface2 = Color(0xFF3A3935),
    userBubble = Color(0xFF1D1D1B),
    text = Color(0xFFF5F4EE),
    text2 = Color(0xFFB9B7AC),
    text3 = Color(0xFF85837B),
    border = Color(0xFF43423D),
    borderSoft = Color(0xFF363530),
    accent = Color(0xFFD97757),
    accentStrong = Color(0xFFE18466),
    accentSoft = Color(0xFF4A3329),
    success = Color(0xFF7DB38A),
    successSoft = Color(0xFF2A3C30),
    danger = Color(0xFFE07A6F),
    dangerSoft = Color(0xFF482C29),
    codeBg = Color(0xFF1E1E1C),
    switchOff = Color(0xFF4B4A44),
    sendDisabled = Color(0xFF3D3C37),
    sendDisabledFg = Color(0xFF76746C),
    scrim = Color(0x8F0C0C0B),
    dsBg = Color(0xFF263147),
    dsFg = Color(0xFF9DB8F2),
    oaiBg = Color(0xFF22382F),
    oaiFg = Color(0xFF82C9AC),
    olBg = Color(0xFF4A3329),
    olFg = Color(0xFFEB9B7E),
    localBg = Color(0xFF332B45),
    localFg = Color(0xFFBCA6E8)
)

val LocalPocketColors = staticCompositionLocalOf { LightPocketColors }

object PocketTheme {
    val colors: PocketColors
        @Composable
        get() = LocalPocketColors.current
}

private val LightColorScheme = lightColorScheme(
    primary = LightPocketColors.accent,
    onPrimary = Color.White,
    primaryContainer = LightPocketColors.accentSoft,
    onPrimaryContainer = LightPocketColors.accentStrong,
    secondary = LightPocketColors.text2,
    onSecondary = Color.White,
    secondaryContainer = LightPocketColors.surface2,
    onSecondaryContainer = LightPocketColors.text,
    tertiary = LightPocketColors.success,
    onTertiary = Color.White,
    tertiaryContainer = LightPocketColors.successSoft,
    onTertiaryContainer = LightPocketColors.success,
    error = LightPocketColors.danger,
    onError = Color.White,
    errorContainer = LightPocketColors.dangerSoft,
    onErrorContainer = LightPocketColors.danger,
    background = LightPocketColors.bg,
    onBackground = LightPocketColors.text,
    surface = LightPocketColors.surface,
    onSurface = LightPocketColors.text,
    surfaceVariant = LightPocketColors.surface2,
    onSurfaceVariant = LightPocketColors.text2,
    outline = LightPocketColors.border,
    outlineVariant = LightPocketColors.borderSoft
)

private val DarkColorScheme = darkColorScheme(
    primary = DarkPocketColors.accent,
    onPrimary = Color.White,
    primaryContainer = DarkPocketColors.accentSoft,
    onPrimaryContainer = DarkPocketColors.accentStrong,
    secondary = DarkPocketColors.text2,
    onSecondary = DarkPocketColors.bg,
    secondaryContainer = DarkPocketColors.surface2,
    onSecondaryContainer = DarkPocketColors.text,
    tertiary = DarkPocketColors.success,
    onTertiary = Color(0xFF142419),
    tertiaryContainer = DarkPocketColors.successSoft,
    onTertiaryContainer = DarkPocketColors.success,
    error = DarkPocketColors.danger,
    onError = Color(0xFF281210),
    errorContainer = DarkPocketColors.dangerSoft,
    onErrorContainer = DarkPocketColors.danger,
    background = DarkPocketColors.bg,
    onBackground = DarkPocketColors.text,
    surface = DarkPocketColors.surface,
    onSurface = DarkPocketColors.text,
    surfaceVariant = DarkPocketColors.surface2,
    onSurfaceVariant = DarkPocketColors.text2,
    outline = DarkPocketColors.border,
    outlineVariant = DarkPocketColors.borderSoft
)

@Composable
fun resolvePocketDarkTheme(themeMode: String): Boolean = when (themeMode) {
    AppSettingsPrefs.THEME_LIGHT -> false
    AppSettingsPrefs.THEME_DARK -> true
    else -> isSystemInDarkTheme()
}

@Composable
fun PocketAgentTheme(
    themeMode: String = AppSettingsPrefs.THEME_SYSTEM,
    content: @Composable () -> Unit
) {
    val darkTheme = resolvePocketDarkTheme(themeMode)
    PocketAgentTheme(darkTheme = darkTheme, content = content)
}

@Composable
fun PocketAgentTheme(
    darkTheme: Boolean,
    content: @Composable () -> Unit
) {
    val pocketColors = if (darkTheme) DarkPocketColors else LightPocketColors
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme
    val selectionColors = TextSelectionColors(
        handleColor = pocketColors.accent,
        backgroundColor = pocketColors.accent.copy(alpha = 0.28f)
    )
    CompositionLocalProvider(LocalPocketColors provides pocketColors) {
        MaterialTheme(
            colorScheme = colorScheme
        ) {
            CompositionLocalProvider(
                LocalTextSelectionColors provides selectionColors,
                content = content
            )
        }
    }
}
