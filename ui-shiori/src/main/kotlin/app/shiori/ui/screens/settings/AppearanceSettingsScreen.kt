package app.shiori.ui.screens.settings

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import app.shiori.ui.ShioriTestTags
import app.shiori.ui.platform.LocalShioriStrings
import app.shiori.ui.platform.LocalShioriSystemAccent
import app.shiori.ui.settings.LocalShioriSettingsStore
import app.shiori.ui.settings.ThemeMode
import app.shiori.ui.settings.ThemePreset

/**
 * 外观 — T37: the richest settings page, rebuilt to match upstream's `SettingsAppearanceScreen`.
 *
 * Structure (top to bottom, same order as the reference `_archive/_ref/tablet-04-settings.png`):
 *
 *  1. **主题** — a segmented control (跟随系统 / 浅色 / 深色), not three expanded radio rows;
 *  2. **主题预设** — the eight preview cards; tapping one really repaints the whole window
 *     (`ShioriTheme` resolves the preset into a complete `ColorScheme`);
 *  3. **自定义主色** — three sliders, shown only while the 自定义 preset is selected;
 *  4. **纯黑深色模式** — a real switch, disabled in light mode (nothing to darken);
 *  5. **漫画信息** — 全景封面 is a real switch (the detail header and the library grid re-crop);
 *     基于封面的主题 / 样式 are **stated limitations**, not switches: extracting a dominant colour
 *     from a cover and re-theming the app around it needs a cover → theme pipeline this milestone
 *     does not have. A switch that does nothing would be worse than the explanation.
 *  6. 界面语言 stays a stated limitation (ADR-0001 R1).
 *
 * Consumers: `ShioriTheme` reads theme mode / preset / custom seed / pure black from
 * `LocalShioriSettings` (wired in `ShioriApp`); `MangaHeader` and the library grid read
 * `panoramaCovers`. All of them repaint on the next frame.
 */
@Composable
fun AppearanceSettingsScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalShioriStrings.current
    SettingsScaffold(
        title = strings.settingsAppearance,
        onBack = onBack,
        modifier = modifier,
        screenTag = ShioriTestTags.SETTINGS_APPEARANCE_SCREEN,
    ) {
        AppearanceSettingsContent()
    }
}

/** T36: the page body, embeddable in the two-pane right pane. */
@Composable
fun ColumnScope.AppearanceSettingsContent() {
    val strings = LocalShioriStrings.current
    val store = LocalShioriSettingsStore.current
    val settings by store.settings.collectAsState()
    // The same dark/light decision `ShioriTheme` makes, so the preview cards show the palettes the
    // app would actually use right now (upstream passes the current mode into every card).
    val dark = when (settings.themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val systemAccent = LocalShioriSystemAccent.current
    val amoledEnabled = settings.themeMode != ThemeMode.LIGHT

    SettingsSection(title = strings.themeMode)
    SettingsSegmentedRow(
        options = listOf(
            ThemeMode.SYSTEM to strings.themeModeSystem,
            ThemeMode.LIGHT to strings.themeModeLight,
            ThemeMode.DARK to strings.themeModeDark,
        ),
        selected = settings.themeMode,
        onSelect = store::setThemeMode,
        testPrefix = "theme",
        optionKey = ThemeMode::key,
    )

    SettingsSection(title = strings.themePresetSection)
    if (settings.themePreset == ThemePreset.DYNAMIC) {
        SettingsNote(
            text = if (systemAccent == null) {
                strings.themePresetDynamicFallback
            } else {
                strings.themePresetDynamicHint
            },
        )
    }
    ThemePresetRow(
        selected = settings.themePreset,
        dark = dark,
        amoled = settings.amoledDark,
        customSeedArgb = settings.customThemeSeed,
        dynamicSeedArgb = systemAccent,
        onSelect = store::setThemePreset,
    )
    if (settings.themePreset == ThemePreset.CUSTOM) {
        CustomThemeSeedPicker(
            seedArgb = settings.customThemeSeed,
            onChange = store::setCustomThemeSeed,
        )
    }

    SettingsSwitchRow(
        title = strings.amoledDark,
        summary = if (amoledEnabled) strings.amoledDarkSummary else strings.amoledDarkDisabled,
        checked = settings.amoledDark,
        onCheckedChange = store::setAmoledDark,
        enabled = amoledEnabled,
        switchTag = ShioriTestTags.SETTINGS_AMOLED_SWITCH,
    )

    SettingsSection(title = strings.mangaInfoSection)
    // Upstream switches; not shipped here because the cover -> theme pipeline does not exist yet.
    // They are rows (no click, no toggle), exactly like the app-lock row in 隐私.
    SettingsRow(
        title = strings.coverBasedTheme,
        value = strings.notProvided,
        summary = strings.coverBasedThemeUnavailable,
        modifier = Modifier.testTag(ShioriTestTags.SETTINGS_COVER_BASED_THEME_ROW),
    )
    SettingsRow(
        title = strings.coverBasedThemeStyle,
        value = strings.notProvided,
        summary = strings.coverBasedThemeStyleUnavailable,
        modifier = Modifier.testTag(ShioriTestTags.SETTINGS_COVER_BASED_STYLE_ROW),
    )
    SettingsSwitchRow(
        title = strings.panoramaCover,
        summary = strings.panoramaCoverSummary,
        checked = settings.panoramaCovers,
        onCheckedChange = store::setPanoramaCovers,
        switchTag = ShioriTestTags.SETTINGS_PANORAMA_SWITCH,
    )

    SettingsRow(
        title = strings.language,
        value = strings.languageValue,
        summary = strings.languageUnavailable,
        modifier = Modifier.testTag(ShioriTestTags.SETTINGS_LANGUAGE_ROW),
    )
}
