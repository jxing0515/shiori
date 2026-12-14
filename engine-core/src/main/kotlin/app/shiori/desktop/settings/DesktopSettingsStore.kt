package app.shiori.desktop.settings

import app.shiori.ui.model.LibraryDisplayMode
import app.shiori.ui.model.LibrarySort
import app.shiori.ui.reader.ReaderColorFilterMode
import app.shiori.ui.reader.ReaderDisplayMode
import app.shiori.ui.reader.ReaderImageScale
import app.shiori.ui.reader.ReaderPageLayout
import app.shiori.ui.reader.ReaderTheme
import app.shiori.ui.reader.ReaderWebtoonScale
import app.shiori.ui.settings.DEFAULT_CUSTOM_THEME_SEED
import app.shiori.ui.settings.ThemePreset
import app.shiori.ui.settings.SettingsKeys
import app.shiori.ui.settings.SettingsStore
import app.shiori.ui.settings.ShioriSettings
import app.shiori.ui.settings.TapZoneMode
import app.shiori.ui.settings.ThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import tachiyomi.core.common.preference.JvmPreferenceStore
import tachiyomi.data.download.DownloadEngine

/**
 * Preference-backed settings store (T15) — the production implementation of the UI seam.
 *
 * Every setter writes `preferences.json` through [JvmPreferenceStore] **and** pushes the change:
 *  - theme mode / theme preset / custom seed / pure black / panorama cover / reader / library /
 *    tap-zone values are read by the UI through the settings snapshot (theme, library and the
 *    detail header react on the next frame; the reader reads its defaults when a chapter opens);
 *  - download concurrency additionally calls [DownloadEngine.setConcurrency] immediately;
 *  - download directory is persisted only and read by `ShioriEngine` on the next start (stated in
 *    the UI).
 *
 * T13: it also implements [ScheduledUpdateSettingsController] for the 定时更新 controls. It owns a
 * [ScheduledUpdateSettings] over the same preferences store as the scheduler; that class shares its
 * state flow per store, so the switch/interval written here wake the scheduler immediately and the
 * scheduler's persisted `nextRunAt` shows up on the settings page without polling.
 *
 * T43: the controller interface is the engine-side one in this package (see its KDoc). `:desktop`
 * maps it to `app.shiori.ui.screens.settings.ScheduledUpdateSettingsController` in
 * `ShioriWindow.kt`; the UI values and setters are the same.
 */
class DesktopSettingsStore(
    private val preferences: JvmPreferenceStore,
    private val downloadEngine: DownloadEngine?,
    private val scope: CoroutineScope,
) : SettingsStore, ScheduledUpdateSettingsController {

    /** T13: same keys/state as the scheduler's instance (shared per preferences store). */
    private val scheduledUpdates = ScheduledUpdateSettings(preferences)

    override val scheduledUpdateState: StateFlow<ScheduledUpdateSettingsState> =
        scheduledUpdates.state
            .map { schedule ->
                ScheduledUpdateSettingsState(
                    enabled = schedule.enabled,
                    intervalHours = schedule.intervalHours,
                    nextRunAt = schedule.nextRunAt.takeIf { it > 0L },
                )
            }
            .stateIn(scope, SharingStarted.Eagerly, scheduledUpdates.snapshot().toState())

    override val intervalHoursOptions: List<Int> = ScheduledUpdateSettings.INTERVAL_HOURS_OPTIONS

    private val themeModePreference =
        preferences.getString(SettingsKeys.THEME_MODE, ThemeMode.SYSTEM.key)
    /** T37: 主题预设 + 自定义 seed + 纯黑 + 全景封面 (all read by `ShioriTheme` / the detail header). */
    private val themePresetPreference =
        preferences.getString(SettingsKeys.THEME_PRESET, ThemePreset.DEFAULT.key)
    private val customThemeSeedPreference =
        preferences.getLong(SettingsKeys.THEME_CUSTOM_SEED, DEFAULT_CUSTOM_THEME_SEED)
    private val amoledPreference =
        preferences.getBoolean(SettingsKeys.THEME_AMOLED, false)
    private val panoramaCoverPreference =
        preferences.getBoolean(SettingsKeys.PANORAMA_COVER, false)
    /**
     * T79: 默认阅读模式 — six upstream values.
     *
     * The key is the T58 one (`reader_reading_mode`), so an upgrade keeps the value; the two T58
     * vocabulary entries (`single` / `continuous`) are migrated here, and the retired
     * `reader_reading_direction` preference is folded into the mode once:
     * `single` + `rtl` becomes `RIGHT_TO_LEFT`, `single` + `ltr` becomes `LEFT_TO_RIGHT`.
     */
    private val readerModePreference =
        preferences.getString(SettingsKeys.READER_MODE, ReaderDisplayMode.RIGHT_TO_LEFT.key)
    private val legacyDirectionPreference =
        preferences.getString(SettingsKeys.READER_DIRECTION, "")
    private val readerPageLayoutPreference =
        preferences.getInt(SettingsKeys.READER_PAGE_LAYOUT, ReaderPageLayout.SINGLE_PAGE.value)
    private val readerDualPageSplitPreference =
        preferences.getBoolean(SettingsKeys.READER_DUAL_PAGE_SPLIT, false)
    private val readerDualPageInvertPreference =
        preferences.getBoolean(SettingsKeys.READER_DUAL_PAGE_INVERT, false)
    /** T80: 图像缩放 — 上游同名键，存的是 `ReaderImageScale.value`（1..5）。 */
    private val readerImageScalePreference =
        preferences.getInt(SettingsKeys.READER_IMAGE_SCALE, ReaderImageScale.FIT_SCREEN.value)
    /** T81: 阅读器主题（0 白 / 1 黑 / 2 灰 / 3 自动）与显示页码。 */
    private val readerThemePreference =
        preferences.getInt(SettingsKeys.READER_THEME, ReaderTheme.BLACK.value)
    private val readerShowPageNumberPreference =
        preferences.getBoolean(SettingsKeys.READER_SHOW_PAGE_NUMBER, true)
    /** T82: 裁剪白边（上游键 `crop_borders`）。 */
    private val readerCropBordersPreference =
        preferences.getBoolean(SettingsKeys.READER_CROP_BORDERS, false)
    /** T83: 灰度 / 反色（上游键 `pref_grayscale` / `pref_inverted_colors`）。 */
    private val readerGrayscalePreference =
        preferences.getBoolean(SettingsKeys.READER_GRAYSCALE, false)
    private val readerInvertedColorsPreference =
        preferences.getBoolean(SettingsKeys.READER_INVERTED_COLORS, false)
    /** T84: 自定义颜色滤镜（开关 / ARGB / 混合模式下标）。 */
    private val readerColorFilterPreference =
        preferences.getBoolean(SettingsKeys.READER_COLOR_FILTER, false)
    private val readerColorFilterValuePreference =
        preferences.getLong(SettingsKeys.READER_COLOR_FILTER_VALUE, 0L)
    private val readerColorFilterModePreference =
        preferences.getInt(SettingsKeys.READER_COLOR_FILTER_MODE, ReaderColorFilterMode.DEFAULT.value)
    /** T86: 长条图像缩放（上游 `pref_webtoon_scale_type_key`）。 */
    private val readerWebtoonScalePreference =
        preferences.getInt(SettingsKeys.READER_WEBTOON_SCALE, ReaderWebtoonScale.FIT.value)
    private val readerMaxZoomPreference =
        preferences.getFloat(SettingsKeys.READER_MAX_ZOOM, SettingsKeys.DEFAULT_MAX_ZOOM)
    private val tapZonePreference =
        preferences.getString(SettingsKeys.READER_TAP_ZONE, TapZoneMode.THIRDS.key)
    private val libraryColumnsPreference =
        preferences.getInt(SettingsKeys.LIBRARY_COLUMNS, 0)
    /** T33: upstream keys/values (`pref_display_mode_library`, `library_sorting_mode`). */
    private val libraryDisplayModePreference =
        preferences.getString(SettingsKeys.LIBRARY_DISPLAY_MODE, LibraryDisplayMode.default.key)
    private val librarySortPreference =
        preferences.getString(SettingsKeys.LIBRARY_SORT_MODE, LibrarySort.default.key)
    private val libraryUnreadBadgesPreference =
        preferences.getBoolean(SettingsKeys.LIBRARY_UNREAD_BADGES, true)

    // T34: shelf card markers — upstream keys and upstream defaults.
    private val libraryDownloadBadgePreference =
        preferences.getBoolean(SettingsKeys.LIBRARY_DOWNLOAD_BADGE, false)
    private val libraryLocalBadgePreference =
        preferences.getBoolean(SettingsKeys.LIBRARY_LOCAL_BADGE, true)
    private val libraryLanguageBadgePreference =
        preferences.getBoolean(SettingsKeys.LIBRARY_LANGUAGE_BADGE, true)
    private val libraryLanguageIconPreference =
        preferences.getBoolean(SettingsKeys.LIBRARY_LANGUAGE_ICON, true)
    private val librarySourceBadgePreference =
        preferences.getBoolean(SettingsKeys.LIBRARY_SOURCE_BADGE, true)
    private val libraryContinueReadingPreference =
        preferences.getBoolean(SettingsKeys.LIBRARY_CONTINUE_READING, false)
    private val libraryCategoryLabelsPreference =
        preferences.getBoolean(SettingsKeys.LIBRARY_CATEGORY_LABELS, true)
    /** T21: the same Int key upstream `LibraryPreferences.defaultCategory()` reads. */
    private val defaultCategoryPreference =
        preferences.getInt(SettingsKeys.DEFAULT_CATEGORY, SettingsKeys.DEFAULT_CATEGORY_NONE)
    private val downloadConcurrencyPreference =
        preferences.getInt(SettingsKeys.DOWNLOAD_CONCURRENCY, SettingsKeys.DEFAULT_CONCURRENCY)
    private val downloadDirectoryPreference =
        preferences.getString(SettingsKeys.DOWNLOAD_DIRECTORY, "")
    /** T26: first-run guide completed/skipped. */
    private val onboardingDonePreference =
        preferences.getBoolean(SettingsKeys.ONBOARDING_DONE, false)

    /** T35: 仅限已下载内容 — upstream key, read by the shelf filter and this settings snapshot. */
    private val libraryDownloadedOnlyPreference =
        preferences.getBoolean(SettingsKeys.LIBRARY_DOWNLOADED_ONLY, false)

    /**
     * T35: 无痕模式 — the same preference `ReaderDataBridge` checks before every reading write, so
     * flipping the switch affects the next page turn without restarting anything.
     */
    private val incognitoModePreference =
        preferences.getBoolean(SettingsKeys.INCOGNITO_MODE, false)

    /** T36: 全局搜索并发数 — read by `SearchScreen` through the settings snapshot. */
    private val searchConcurrencyPreference =
        preferences.getInt(
            SettingsKeys.SEARCH_CONCURRENCY,
            SettingsKeys.DEFAULT_SEARCH_CONCURRENCY,
        )

    private val state = MutableStateFlow(readAll())

    override val settings: StateFlow<ShioriSettings> = state.asStateFlow()

    private fun readAll(): ShioriSettings = ShioriSettings(
        themeMode = ThemeMode.fromKey(themeModePreference.get()),
        themePreset = ThemePreset.fromKey(themePresetPreference.get()),
        customThemeSeed = customThemeSeedPreference.get() or 0xFF000000L,
        amoledDark = amoledPreference.get(),
        panoramaCovers = panoramaCoverPreference.get(),
        readerMode = readReaderMode(),
        readerPageLayout = ReaderPageLayout.fromValue(readerPageLayoutPreference.get()),
        readerDualPageSplit = readerDualPageSplitPreference.get(),
        readerDualPageInvert = readerDualPageInvertPreference.get(),
        readerImageScale = ReaderImageScale.fromValue(readerImageScalePreference.get()),
        readerTheme = ReaderTheme.fromValue(readerThemePreference.get()),
        readerShowPageNumber = readerShowPageNumberPreference.get(),
        readerCropBorders = readerCropBordersPreference.get(),
        readerGrayscale = readerGrayscalePreference.get(),
        readerInvertedColors = readerInvertedColorsPreference.get(),
        readerColorFilter = readerColorFilterPreference.get(),
        readerColorFilterValue = readerColorFilterValuePreference.get() and 0xFFFFFFFFL,
        readerColorFilterMode = ReaderColorFilterMode.fromValue(readerColorFilterModePreference.get()),
        readerWebtoonScale = ReaderWebtoonScale.fromValue(readerWebtoonScalePreference.get()),
        readerMaxZoom = readerMaxZoomPreference.get()
            .coerceIn(SettingsKeys.MIN_MAX_ZOOM, SettingsKeys.MAX_MAX_ZOOM),
        tapZoneMode = TapZoneMode.fromKey(tapZonePreference.get()),
        libraryColumns = libraryColumnsPreference.get().coerceIn(
            SettingsKeys.MIN_LIBRARY_COLUMNS,
            SettingsKeys.MAX_LIBRARY_COLUMNS,
        ),
        libraryDisplayMode = LibraryDisplayMode.fromKey(libraryDisplayModePreference.get()),
        librarySort = LibrarySort.fromKey(librarySortPreference.get()),
        libraryDownloadBadge = libraryDownloadBadgePreference.get(),
        libraryLocalBadge = libraryLocalBadgePreference.get(),
        libraryLanguageBadge = libraryLanguageBadgePreference.get(),
        libraryLanguageIcon = libraryLanguageIconPreference.get(),
        librarySourceBadge = librarySourceBadgePreference.get(),
        libraryContinueReadingButton = libraryContinueReadingPreference.get(),
        libraryCategoryLabels = libraryCategoryLabelsPreference.get(),
        showUnreadBadges = libraryUnreadBadgesPreference.get(),
        defaultCategoryId = defaultCategoryPreference.get()
            .takeIf { it != SettingsKeys.DEFAULT_CATEGORY_NONE }
            ?.toLong(),
        downloadConcurrency = downloadConcurrencyPreference.get()
            .coerceIn(SettingsKeys.MIN_CONCURRENCY, SettingsKeys.MAX_CONCURRENCY),
        downloadDirectory = downloadDirectoryPreference.get().takeIf { it.isNotBlank() },
        onboardingDone = onboardingDonePreference.get(),
        libraryDownloadedOnly = libraryDownloadedOnlyPreference.get(),
        incognitoMode = incognitoModePreference.get(),
        searchConcurrency = searchConcurrencyPreference.get().coerceIn(
            SettingsKeys.MIN_SEARCH_CONCURRENCY,
            SettingsKeys.MAX_SEARCH_CONCURRENCY,
        ),
    )

    /**
     * Reads the T79 mode, folding the two T58-era values into the new vocabulary once:
     * `single` + `rtl` → `RIGHT_TO_LEFT`, `single` (+ ltr) → `LEFT_TO_RIGHT`,
     * `continuous` → `WEBTOON`. A value the new enum already knows is returned as-is.
     */
    private fun readReaderMode(): ReaderDisplayMode {
        val stored = readerModePreference.get()
        return when (stored) {
            "single" -> if (legacyDirectionPreference.get() == "rtl") {
                ReaderDisplayMode.RIGHT_TO_LEFT
            } else {
                ReaderDisplayMode.LEFT_TO_RIGHT
            }
            else -> ReaderDisplayMode.fromKey(stored)
        }
    }

    private fun commit(transform: (ShioriSettings) -> ShioriSettings) {
        state.value = transform(state.value)
    }

    override fun setThemeMode(mode: ThemeMode) {
        themeModePreference.set(mode.key)
        commit { it.copy(themeMode = mode) }
    }

    override fun setThemePreset(preset: ThemePreset) {
        themePresetPreference.set(preset.key)
        commit { it.copy(themePreset = preset) }
    }

    override fun setCustomThemeSeed(colorArgb: Long) {
        val opaque = colorArgb or 0xFF000000L
        customThemeSeedPreference.set(opaque)
        commit { it.copy(customThemeSeed = opaque) }
    }

    override fun setAmoledDark(enabled: Boolean) {
        amoledPreference.set(enabled)
        commit { it.copy(amoledDark = enabled) }
    }

    override fun setPanoramaCovers(enabled: Boolean) {
        panoramaCoverPreference.set(enabled)
        commit { it.copy(panoramaCovers = enabled) }
    }

    override fun setReaderMode(mode: ReaderDisplayMode) {
        readerModePreference.set(mode.key)
        commit { it.copy(readerMode = mode) }
    }

    override fun setReaderPageLayout(layout: ReaderPageLayout) {
        readerPageLayoutPreference.set(layout.value)
        commit { it.copy(readerPageLayout = layout) }
    }

    override fun setReaderDualPageSplit(enabled: Boolean) {
        readerDualPageSplitPreference.set(enabled)
        commit { it.copy(readerDualPageSplit = enabled) }
    }

    override fun setReaderDualPageInvert(enabled: Boolean) {
        readerDualPageInvertPreference.set(enabled)
        commit { it.copy(readerDualPageInvert = enabled) }
    }

    override fun setReaderImageScale(scale: ReaderImageScale) {
        readerImageScalePreference.set(scale.value)
        commit { it.copy(readerImageScale = scale) }
    }

    override fun setReaderTheme(theme: ReaderTheme) {
        readerThemePreference.set(theme.value)
        commit { it.copy(readerTheme = theme) }
    }

    override fun setReaderShowPageNumber(show: Boolean) {
        readerShowPageNumberPreference.set(show)
        commit { it.copy(readerShowPageNumber = show) }
    }

    override fun setReaderCropBorders(enabled: Boolean) {
        readerCropBordersPreference.set(enabled)
        commit { it.copy(readerCropBorders = enabled) }
    }

    override fun setReaderGrayscale(enabled: Boolean) {
        readerGrayscalePreference.set(enabled)
        commit { it.copy(readerGrayscale = enabled) }
    }

    override fun setReaderInvertedColors(enabled: Boolean) {
        readerInvertedColorsPreference.set(enabled)
        commit { it.copy(readerInvertedColors = enabled) }
    }

    override fun setReaderColorFilter(enabled: Boolean) {
        readerColorFilterPreference.set(enabled)
        commit { it.copy(readerColorFilter = enabled) }
    }

    override fun setReaderColorFilterValue(argb: Long) {
        val normalized = argb and 0xFFFFFFFFL
        readerColorFilterValuePreference.set(normalized)
        commit { it.copy(readerColorFilterValue = normalized) }
    }

    override fun setReaderColorFilterMode(mode: ReaderColorFilterMode) {
        readerColorFilterModePreference.set(mode.value)
        commit { it.copy(readerColorFilterMode = mode) }
    }

    override fun setReaderWebtoonScale(scale: ReaderWebtoonScale) {
        readerWebtoonScalePreference.set(scale.value)
        commit { it.copy(readerWebtoonScale = scale) }
    }

    override fun setReaderMaxZoom(zoom: Float) {
        val clamped = zoom.coerceIn(SettingsKeys.MIN_MAX_ZOOM, SettingsKeys.MAX_MAX_ZOOM)
        readerMaxZoomPreference.set(clamped)
        commit { it.copy(readerMaxZoom = clamped) }
    }

    override fun setTapZoneMode(mode: TapZoneMode) {
        tapZonePreference.set(mode.key)
        commit { it.copy(tapZoneMode = mode) }
    }

    override fun setLibraryColumns(columns: Int) {
        val clamped = columns.coerceIn(
            SettingsKeys.MIN_LIBRARY_COLUMNS,
            SettingsKeys.MAX_LIBRARY_COLUMNS,
        )
        libraryColumnsPreference.set(clamped)
        commit { it.copy(libraryColumns = clamped) }
    }

    override fun setLibraryDisplayMode(mode: LibraryDisplayMode) {
        libraryDisplayModePreference.set(mode.key)
        commit { it.copy(libraryDisplayMode = mode) }
    }

    override fun setLibrarySort(sort: LibrarySort) {
        librarySortPreference.set(sort.key)
        commit { it.copy(librarySort = sort) }
    }

    override fun setLibraryDownloadBadge(show: Boolean) {
        libraryDownloadBadgePreference.set(show)
        commit { it.copy(libraryDownloadBadge = show) }
    }

    override fun setLibraryLocalBadge(show: Boolean) {
        libraryLocalBadgePreference.set(show)
        commit { it.copy(libraryLocalBadge = show) }
    }

    override fun setLibraryLanguageBadge(show: Boolean) {
        libraryLanguageBadgePreference.set(show)
        commit { it.copy(libraryLanguageBadge = show) }
    }

    override fun setLibraryLanguageIcon(useIcon: Boolean) {
        libraryLanguageIconPreference.set(useIcon)
        commit { it.copy(libraryLanguageIcon = useIcon) }
    }

    override fun setLibrarySourceBadge(show: Boolean) {
        librarySourceBadgePreference.set(show)
        commit { it.copy(librarySourceBadge = show) }
    }

    override fun setLibraryContinueReading(show: Boolean) {
        libraryContinueReadingPreference.set(show)
        commit { it.copy(libraryContinueReadingButton = show) }
    }

    override fun setLibraryCategoryLabels(show: Boolean) {
        libraryCategoryLabelsPreference.set(show)
        commit { it.copy(libraryCategoryLabels = show) }
    }

    override fun setShowUnreadBadges(show: Boolean) {
        libraryUnreadBadgesPreference.set(show)
        commit { it.copy(showUnreadBadges = show) }
    }

    override fun setDefaultCategory(categoryId: Long?) {
        defaultCategoryPreference.set(categoryId?.toInt() ?: SettingsKeys.DEFAULT_CATEGORY_NONE)
        commit { it.copy(defaultCategoryId = categoryId) }
    }

    override fun setDownloadConcurrency(concurrency: Int) {
        val clamped = concurrency.coerceIn(SettingsKeys.MIN_CONCURRENCY, SettingsKeys.MAX_CONCURRENCY)
        downloadConcurrencyPreference.set(clamped)
        commit { it.copy(downloadConcurrency = clamped) }
        // Real consumer: the download engine applies it to chapters started from now on.
        scope.launch { downloadEngine?.setConcurrency(clamped) }
    }

    override fun setDownloadDirectory(path: String) {
        downloadDirectoryPreference.set(path)
        commit { it.copy(downloadDirectory = path) }
    }

    override fun setOnboardingDone(done: Boolean) {
        onboardingDonePreference.set(done)
        commit { it.copy(onboardingDone = done) }
    }

    override fun setLibraryDownloadedOnly(enabled: Boolean) {
        libraryDownloadedOnlyPreference.set(enabled)
        commit { it.copy(libraryDownloadedOnly = enabled) }
    }

    override fun setIncognitoMode(enabled: Boolean) {
        incognitoModePreference.set(enabled)
        commit { it.copy(incognitoMode = enabled) }
    }

    override fun setSearchConcurrency(concurrency: Int) {
        val clamped = concurrency.coerceIn(
            SettingsKeys.MIN_SEARCH_CONCURRENCY,
            SettingsKeys.MAX_SEARCH_CONCURRENCY,
        )
        searchConcurrencyPreference.set(clamped)
        commit { it.copy(searchConcurrency = clamped) }
    }

    // --- T13: 定时更新检查 ---------------------------------------------------------------------

    override fun setEnabled(enabled: Boolean) {
        // Delegates to the persisted schedule; the scheduler reacts through the shared state flow.
        scheduledUpdates.setEnabled(enabled)
    }

    override fun setIntervalHours(hours: Int) {
        scheduledUpdates.setIntervalHours(hours)
    }

    /** T43: the persisted schedule (`nextRunAt` = 0 means "not scheduled yet") as a UI-ready state. */
    private fun ScheduledUpdateSettings.Schedule.toState() = ScheduledUpdateSettingsState(
        enabled = enabled,
        intervalHours = intervalHours,
        nextRunAt = nextRunAt.takeIf { it > 0L },
    )
}

