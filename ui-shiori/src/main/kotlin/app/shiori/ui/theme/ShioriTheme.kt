package app.shiori.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import app.shiori.ui.settings.DEFAULT_CUSTOM_THEME_SEED
import app.shiori.ui.settings.ThemeMode
import app.shiori.ui.settings.ThemePreset
import tachiyomi.presentation.core.theme.active

/**
 * Shiori desktop theme.
 *
 * T15 wired theme mode + accent through settings; T37 replaces the accent-only model with eight
 * **theme presets**, each resolving to a complete `ColorScheme` (background / surface / outline /
 * text change together — see [ShioriThemePresets]). The page that changes them is
 * `AppearanceSettingsScreen`; `ShioriApp` passes the current settings snapshot here, so a preset
 * tap repaints the whole window on the next frame.
 *
 * Modes:
 *  - [ThemeMode.SYSTEM] follows the OS dark setting (`isSystemInDarkTheme`);
 *  - [amoledDark] (深色 + 纯黑深色模式) pushes background/surface to pure black for OLED panels;
 *    it is ignored in light mode — the settings page disables the switch there as well.
 *
 * T28: `typography` is explicit now. Passing no typography made every `Text` use the platform
 * fallback family, which on Windows renders CJK with a synthetic face (发虚). [shioriTypography]
 * pins a real CJK family per platform while keeping M3's metrics (see `ShioriTypographyTest`).
 * The object is created once per process; the family lookup is not repeated per frame.
 */
@Composable
fun ShioriTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    preset: ThemePreset = ThemePreset.DEFAULT,
    /** T37: the 自定义 preset's seed colour (ARGB). */
    customSeedArgb: Long = DEFAULT_CUSTOM_THEME_SEED,
    /** T37: the OS accent for the 动态 preset; `null` falls back to the DEFAULT palette. */
    dynamicSeedArgb: Long? = null,
    /** T37: 纯黑深色模式. */
    amoledDark: Boolean = false,
    content: @Composable () -> Unit,
) {
    val darkTheme = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    // Upstream `ColorScheme.active` (yellow on dark, amber on light) is a @Composable getter, so it
    // is read here rather than inside the remember block. It is what the DEFAULT preset accents.
    val komikkuAccent = komikkuActiveAccent(darkTheme)
    val colorScheme: ColorScheme = remember(
        preset,
        darkTheme,
        amoledDark,
        customSeedArgb,
        dynamicSeedArgb,
        komikkuAccent,
    ) {
        ShioriThemePresets.scheme(
            preset = preset,
            dark = darkTheme,
            amoled = amoledDark,
            customSeedArgb = customSeedArgb,
            dynamicSeedArg = dynamicSeedArgb,
            komikkuAccent = komikkuAccent,
        )
    }
    MaterialTheme(
        colorScheme = colorScheme,
        typography = ShioriThemeTypography,
        content = content,
    )
}

/** Reads upstream's `ColorScheme.active` off a throwaway scheme (it only depends on dark mode). */
@Composable
private fun komikkuActiveAccent(dark: Boolean): Color =
    (if (dark) darkColorScheme() else lightColorScheme()).active

/** Built once: resolving the installed font family touches the OS font manager. */
private val ShioriThemeTypography = shioriTypography()
