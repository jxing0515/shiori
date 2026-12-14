package app.shiori.ui.settings

import app.shiori.ui.model.LibraryDisplayMode
import app.shiori.ui.model.LibrarySort
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Preference keys shared by the UI settings page, the reader bridge and the desktop composition
 * root. One list so "the settings page writes what the reader reads" is a compile-time fact
 * instead of a copied string.
 */
object SettingsKeys {
    const val THEME_MODE = "app_theme_mode"

    /**
     * T37: 主题预设. The key replaces T15's `app_accent`: the accent presets were not a full theme
     * (only primary/onPrimary moved), so the eight presets now store one value each.
     */
    const val THEME_PRESET = "app_theme_preset"

    /** T37: 自定义 seed colour, ARGB as a Long. Read only while [THEME_PRESET] is `custom`. */
    const val THEME_CUSTOM_SEED = "app_theme_custom_seed"

    /** T37: 纯黑深色模式 — upstream `UiPreferences.themeDarkAmoled()` uses the same key. */
    const val THEME_AMOLED = "theme_dark_amoled"

    /**
     * T37: 全景封面 — upstream `UiPreferences.usePanoramaCoverMangaInfo()` key, read by the manga
     * detail header (and the library's comfortable grid).
     */
    const val PANORAMA_COVER = "use_panorama_cover_manga_info"

    // Reader keys are also written by the reader itself (T5), exactly as upstream does.
    /**
     * T79: the default reading mode — one of the six `ReaderDisplayMode` keys. The stored key is
     * kept from T58, so an existing `single` / `continuous` value still loads (see
     * `ReaderDisplayMode.fromKey`). The old `reader_reading_direction` preference is retired:
     * upstream encodes the direction in the mode.
     */
    const val READER_MODE = "reader_reading_mode"

    /** T79: 阅读方向 — retired, kept so the migration can read it once (see `DesktopSettingsStore`). */
    const val READER_DIRECTION = "reader_reading_direction"

    /**
     * T79: 页面布局 — upstream `ReaderPreferences.pageLayout()` key. Values are
     * `ReaderPageLayout.value` (0 单页 / 1 双页 / 2 自动).
     */
    const val READER_PAGE_LAYOUT = "page_layout"

    /** T79: 双页切分 — upstream key, splits a two-page spread scan into its two halves. */
    const val READER_DUAL_PAGE_SPLIT = "pref_dual_page_split"

    /** T79: 双页切分反向 — upstream key; only meaningful while [READER_DUAL_PAGE_SPLIT] is on. */
    const val READER_DUAL_PAGE_INVERT = "pref_dual_page_invert"

    /**
     * T80: 图像缩放 — upstream `ReaderPreferences.imageScaleType()` key. Values are
     * `ReaderImageScale.value` (1 适应屏幕 / 2 拉伸 / 3 适应宽度 / 4 适应高度 / 5 原始尺寸).
     */
    const val READER_IMAGE_SCALE = "pref_image_scale_type_key"

    /** T81: 阅读器主题 — upstream `ReaderPreferences.readerTheme()` key (0 白 / 1 黑 / 2 灰 / 3 自动). */
    const val READER_THEME = "pref_reader_theme_key"

    /** T81: 显示页码 — upstream `ReaderPreferences.showPageNumber()` key. */
    const val READER_SHOW_PAGE_NUMBER = "pref_show_page_number_key"

    /** T82: 裁剪白边 — upstream `ReaderPreferences.cropBorders()` 的键。 */
    const val READER_CROP_BORDERS = "crop_borders"

    /** T83: 灰度 — upstream `ReaderPreferences.grayscale()` 的键。 */
    const val READER_GRAYSCALE = "pref_grayscale"

    /** T83: 反色 — upstream `ReaderPreferences.invertedColors()` 的键。 */
    const val READER_INVERTED_COLORS = "pref_inverted_colors"

    /** T84: 自定义颜色滤镜 — 上游三个键（开关 / ARGB 颜色 / 混合模式下标）。 */
    const val READER_COLOR_FILTER = "pref_color_filter_key"
    const val READER_COLOR_FILTER_VALUE = "color_filter_value"
    const val READER_COLOR_FILTER_MODE = "color_filter_mode"

    /** T86: 长条图像缩放 — upstream `ReaderPreferences.webtoonScaleType()` 的键。 */
    const val READER_WEBTOON_SCALE = "pref_webtoon_scale_type_key"

    const val READER_ZOOM = "reader_zoom"
    const val READER_MAX_ZOOM = "reader_max_zoom"
    const val READER_TAP_ZONE = "reader_tap_zone"

    const val LIBRARY_COLUMNS = "library_grid_columns"
    const val LIBRARY_UNREAD_BADGES = "library_show_unread_badges"

    /**
     * T33: the same keys upstream `LibraryPreferences` uses, so the library panel and a future
     * domain adapter read one value instead of two.
     */
    const val LIBRARY_DISPLAY_MODE = "pref_display_mode_library"
    const val LIBRARY_SORT_MODE = "library_sorting_mode"

    // T34: shelf card markers. The keys are upstream `LibraryPreferences` keys, so a future
    // domain adapter reads the same values instead of forking them.
    const val LIBRARY_DOWNLOAD_BADGE = "display_download_badge"
    const val LIBRARY_LOCAL_BADGE = "display_local_badge"
    const val LIBRARY_LANGUAGE_BADGE = "display_language_badge"
    const val LIBRARY_LANGUAGE_ICON = "display_language_text"
    const val LIBRARY_SOURCE_BADGE = "display_source_badge"
    const val LIBRARY_CONTINUE_READING = "display_continue_reading_button"

    /** T34: no upstream per-card category label key exists; this one is Shiori's. */
    const val LIBRARY_CATEGORY_LABELS = "display_category_labels"

    /** T33: upstream's "每行数目" slider goes 0 (auto) .. 10. */
    const val MIN_LIBRARY_COLUMNS = 0
    const val MAX_LIBRARY_COLUMNS = 10

    /**
     * T21: same key as upstream `LibraryPreferences.DEFAULT_CATEGORY_PREF_KEY`
     * (`tachiyomi.domain.library.service.LibraryPreferences`), so the desktop setting and the
     * add-to-library path read one value. Stored as Int: `-1` = no default category.
     */
    const val DEFAULT_CATEGORY = "default_category"

    const val DEFAULT_CATEGORY_NONE: Int = -1

    const val DOWNLOAD_CONCURRENCY = "downloads_concurrency"
    const val DOWNLOAD_DIRECTORY = "downloads_directory"

    /**
     * T26: onboarding completed. Written when the first-run guide is finished *or* skipped, so
     * "跳过" is as persistent as "开始使用" and the screen appears exactly once. The same flag is
     * flipped back by 设置 → 高级 → 重新显示引导.
     */
    const val ONBOARDING_DONE = "onboarding_completed"

    /**
     * T35: 仅限已下载内容. Upstream reads `Preference.appStateKey("pref_downloaded_only")` in
     * `BasePreferences.downloadedOnly()`; the desktop preference file stores plain keys, so the
     * readable upstream name is used as-is.
     */
    const val LIBRARY_DOWNLOADED_ONLY = "pref_downloaded_only"

    /** T35: 无痕模式 — upstream `BasePreferences.incognitoMode()` (`incognito_mode`). */
    const val INCOGNITO_MODE = "incognito_mode"

    /**
     * T36: 全局搜索同时查询的源数量 (浏览 → 全局搜索).
     *
     * Consumer: `SearchScreen` — every host search runs under a semaphore of this size, so the
     * number of in-flight per-source searches never exceeds it. Shiori-only key: upstream has no
     * counterpart (it fans out to every source at once).
     */
    const val SEARCH_CONCURRENCY = "search_concurrency"

    const val DEFAULT_SEARCH_CONCURRENCY = 3
    const val MIN_SEARCH_CONCURRENCY = 1
    const val MAX_SEARCH_CONCURRENCY = 8

    const val DEFAULT_CONCURRENCY = 3
    const val MIN_CONCURRENCY = 1
    const val MAX_CONCURRENCY = 8

    const val DEFAULT_MAX_ZOOM = 4f
    const val MIN_MAX_ZOOM = 2f
    const val MAX_MAX_ZOOM = 6f
}

/**
 * Read/write seam for desktop settings (T15).
 *
 * The desktop implementation persists every setter through `JvmPreferenceStore` and pushes the
 * change into its consumers (theme/UI via [settings]; download concurrency via the engine).
 * The in-memory implementation exists for previews and UI tests only — production wiring injects
 * the preference-backed one.
 */
interface SettingsStore {
    val settings: StateFlow<ShioriSettings>

    fun setThemeMode(mode: ThemeMode)

    /**
     * T37: 主题预设. Persisted and applied on the next frame by `ShioriTheme` (the whole window's
     * colour scheme, not just an accent).
     */
    fun setThemePreset(preset: ThemePreset)

    /** T37: the 自定义 preset's seed colour (ARGB); applies immediately while CUSTOM is selected. */
    fun setCustomThemeSeed(colorArgb: Long)

    /** T37: 纯黑深色模式. Applies on the next frame in dark mode; persisted across restarts. */
    fun setAmoledDark(enabled: Boolean)

    /** T37: 全景封面. The manga detail header and the library grid re-crop on the next frame. */
    fun setPanoramaCovers(enabled: Boolean)

    /**
     * T79: the default reading mode (six upstream values). Applies to every work that has no
     * per-work mode of its own (`mangas.viewer == 0`).
     */
    fun setReaderMode(mode: app.shiori.ui.reader.ReaderDisplayMode)

    /** T79: 页面布局 (单页 / 双页 / 自动). Persisted; the reader re-lays out on the next frame. */
    fun setReaderPageLayout(layout: app.shiori.ui.reader.ReaderPageLayout)

    /** T79: 双页切分 — a two-page spread scan is shown one half at a time. */
    fun setReaderDualPageSplit(enabled: Boolean)

    /** T79: 双页切分反向 — swaps the halves; only meaningful while split is on. */
    fun setReaderDualPageInvert(enabled: Boolean)

    /** T80: 图像缩放 — 适应屏幕 / 拉伸 / 适应宽度 / 适应高度 / 原始尺寸 (upstream key). */
    fun setReaderImageScale(scale: app.shiori.ui.reader.ReaderImageScale)

    /** T81: 阅读器主题 — 白 / 黑 / 灰 / 自动背景 (upstream `pref_reader_theme_key`). */
    fun setReaderTheme(theme: app.shiori.ui.reader.ReaderTheme)

    /** T81: 显示页码 — 阅读区右下角的页数叠层 (upstream `pref_show_page_number_key`). */
    fun setReaderShowPageNumber(show: Boolean)

    /** T82: 裁剪白边 — 翻页模式下先裁掉统一的浅色边框再适配 (upstream `crop_borders`). */
    fun setReaderCropBorders(enabled: Boolean)

    /** T83: 灰度 — 阅读页图去色 (upstream `pref_grayscale`). */
    fun setReaderGrayscale(enabled: Boolean)

    /** T83: 反色 — 阅读页图反色, 可与灰度叠加 (upstream `pref_inverted_colors`). */
    fun setReaderInvertedColors(enabled: Boolean)

    /** T84: 自定义颜色滤镜 — 开关、ARGB 颜色、混合模式 (upstream `pref_color_filter_key` 等). */
    fun setReaderColorFilter(enabled: Boolean)

    fun setReaderColorFilterValue(argb: Long)

    fun setReaderColorFilterMode(mode: app.shiori.ui.reader.ReaderColorFilterMode)

    /** T86: 长条模式的图像缩放 — FIT / 4:3 / 3:2 / 16:9 / 20:9 (upstream `pref_webtoon_scale_type_key`). */
    fun setReaderWebtoonScale(scale: app.shiori.ui.reader.ReaderWebtoonScale)

    fun setReaderMaxZoom(zoom: Float)

    fun setTapZoneMode(mode: TapZoneMode)

    fun setLibraryColumns(columns: Int)

    /** T33: 显示模式 from the library panel; applies to the next frame and is persisted. */
    fun setLibraryDisplayMode(mode: LibraryDisplayMode)

    /** T33: sort dimension + direction from the library panel; persisted. */
    fun setLibrarySort(sort: LibrarySort)

    /** T34: 已下载的章节数 badge on shelf cards (upstream `display_download_badge`). */
    fun setLibraryDownloadBadge(show: Boolean)

    /** T34: 本地源 marker (`display_local_badge`). */
    fun setLibraryLocalBadge(show: Boolean)

    /** T34: 语言 code marker (`display_language_badge`). */
    fun setLibraryLanguageBadge(show: Boolean)

    /** T34: 使用语言图标 (`display_language_text`); false = show the language code. */
    fun setLibraryLanguageIcon(useIcon: Boolean)

    /** T34: 源图标 marker (`display_source_badge`). */
    fun setLibrarySourceBadge(show: Boolean)

    /** T34: 继续阅读按钮 (`display_continue_reading_button`). */
    fun setLibraryContinueReading(show: Boolean)

    /** T34: 显示分类标签 (Shiori key `display_category_labels`). */
    fun setLibraryCategoryLabels(show: Boolean)

    fun setShowUnreadBadges(show: Boolean)

    /** T21: category new shelf entries go into; `null` = no automatic categorisation. */
    fun setDefaultCategory(categoryId: Long?)

    /**
     * T35: 仅限已下载内容 (More tab). Persisted under the upstream key; the shelf re-filters on the
     * next frame because the app shell forwards the value to `LibraryStore.setDownloadedOnly`.
     */
    fun setLibraryDownloadedOnly(enabled: Boolean)

    /** T35: 无痕模式 (More tab). The reader reads the same preference before every write. */
    fun setIncognitoMode(enabled: Boolean)

    /**
     * T36: 全局搜索并发数 (浏览 → 全局搜索). The search screen reads the value from the settings
     * snapshot, so a change applies to the next search without a restart.
     */
    fun setSearchConcurrency(concurrency: Int)

    /** Persists and applies immediately (download engine `setConcurrency`). */
    fun setDownloadConcurrency(concurrency: Int)

    /** Persists the directory; the download engine is rebuilt with it on the next start. */
    fun setDownloadDirectory(path: String)

    /** T26: marks the first-run guide as completed (or shows it again when set to `false`). */
    fun setOnboardingDone(done: Boolean)
}

/**
 * Side effects the Advanced page needs (clear history/cache) plus the real paths to open.
 * Implemented in `:desktop` over the repositories and the cache directory.
 */
interface SettingsActions {
    val dataDirectory: String
    val logDirectory: String
    val downloadDirectory: String

    /** Deletes every history row (reading positions on chapters are kept). */
    suspend fun clearHistory(): Boolean

    /** Deletes cached files (cover/page cache). Returns bytes freed. */
    suspend fun clearCache(): Long
}

object NoOpSettingsActions : SettingsActions {
    override val dataDirectory: String = ""
    override val logDirectory: String = ""
    override val downloadDirectory: String = ""
    override suspend fun clearHistory(): Boolean = false
    override suspend fun clearCache(): Long = 0L
}

/**
 * Preview/test store: no disk, no side effects. Production uses the preference-backed store.
 *
 * T26: previews/tests default to `onboardingDone = true`; otherwise every existing UI test would
 * land on the first-run guide. The production store reads the real preference (absent = `false`),
 * and the onboarding test passes `ShioriSettings(onboardingDone = false)` explicitly.
 */
class InMemorySettingsStore(
    initial: ShioriSettings = ShioriSettings(onboardingDone = true),
) : SettingsStore {

    private val state = MutableStateFlow(initial)

    override val settings: StateFlow<ShioriSettings> = state.asStateFlow()

    /** Every concurrency change requested through this store (test observability). */
    val concurrencyChanges: MutableList<Int> = mutableListOf()

    /** T26: every onboarding flag write (test observability). */
    val onboardingChanges: MutableList<Boolean> = mutableListOf()

    /** T33: every display-mode write (test observability). */
    val libraryDisplayModeChanges: MutableList<LibraryDisplayMode> = mutableListOf()

    /** T33: every sort write (test observability). */
    val librarySortChanges: MutableList<LibrarySort> = mutableListOf()

    override fun setThemeMode(mode: ThemeMode) {
        state.value = state.value.copy(themeMode = mode)
    }

    /** T37: every preset write (test observability). */
    val themePresetChanges: MutableList<ThemePreset> = mutableListOf()

    /** T37: every pure-black write (test observability). */
    val amoledChanges: MutableList<Boolean> = mutableListOf()

    /** T37: every panorama-cover write (test observability). */
    val panoramaCoverChanges: MutableList<Boolean> = mutableListOf()

    override fun setThemePreset(preset: ThemePreset) {
        themePresetChanges += preset
        state.value = state.value.copy(themePreset = preset)
    }

    override fun setCustomThemeSeed(colorArgb: Long) {
        state.value = state.value.copy(customThemeSeed = colorArgb or 0xFF000000L)
    }

    override fun setAmoledDark(enabled: Boolean) {
        amoledChanges += enabled
        state.value = state.value.copy(amoledDark = enabled)
    }

    override fun setPanoramaCovers(enabled: Boolean) {
        panoramaCoverChanges += enabled
        state.value = state.value.copy(panoramaCovers = enabled)
    }

    override fun setReaderMode(mode: app.shiori.ui.reader.ReaderDisplayMode) {
        state.value = state.value.copy(readerMode = mode)
    }

    override fun setReaderPageLayout(layout: app.shiori.ui.reader.ReaderPageLayout) {
        state.value = state.value.copy(readerPageLayout = layout)
    }

    override fun setReaderDualPageSplit(enabled: Boolean) {
        state.value = state.value.copy(readerDualPageSplit = enabled)
    }

    override fun setReaderDualPageInvert(enabled: Boolean) {
        state.value = state.value.copy(readerDualPageInvert = enabled)
    }

    override fun setReaderImageScale(scale: app.shiori.ui.reader.ReaderImageScale) {
        state.value = state.value.copy(readerImageScale = scale)
    }

    override fun setReaderTheme(theme: app.shiori.ui.reader.ReaderTheme) {
        state.value = state.value.copy(readerTheme = theme)
    }

    override fun setReaderShowPageNumber(show: Boolean) {
        state.value = state.value.copy(readerShowPageNumber = show)
    }

    override fun setReaderCropBorders(enabled: Boolean) {
        state.value = state.value.copy(readerCropBorders = enabled)
    }

    override fun setReaderGrayscale(enabled: Boolean) {
        state.value = state.value.copy(readerGrayscale = enabled)
    }

    override fun setReaderInvertedColors(enabled: Boolean) {
        state.value = state.value.copy(readerInvertedColors = enabled)
    }

    override fun setReaderColorFilter(enabled: Boolean) {
        state.value = state.value.copy(readerColorFilter = enabled)
    }

    override fun setReaderColorFilterValue(argb: Long) {
        state.value = state.value.copy(readerColorFilterValue = argb and 0xFFFFFFFFL)
    }

    override fun setReaderColorFilterMode(mode: app.shiori.ui.reader.ReaderColorFilterMode) {
        state.value = state.value.copy(readerColorFilterMode = mode)
    }

    override fun setReaderWebtoonScale(scale: app.shiori.ui.reader.ReaderWebtoonScale) {
        state.value = state.value.copy(readerWebtoonScale = scale)
    }

    override fun setReaderMaxZoom(zoom: Float) {
        state.value = state.value.copy(
            readerMaxZoom = zoom.coerceIn(SettingsKeys.MIN_MAX_ZOOM, SettingsKeys.MAX_MAX_ZOOM),
        )
    }

    override fun setTapZoneMode(mode: TapZoneMode) {
        state.value = state.value.copy(tapZoneMode = mode)
    }

    override fun setLibraryColumns(columns: Int) {
        state.value = state.value.copy(
            libraryColumns = columns.coerceIn(
                SettingsKeys.MIN_LIBRARY_COLUMNS,
                SettingsKeys.MAX_LIBRARY_COLUMNS,
            ),
        )
    }

    override fun setLibraryDisplayMode(mode: LibraryDisplayMode) {
        libraryDisplayModeChanges += mode
        state.value = state.value.copy(libraryDisplayMode = mode)
    }

    override fun setLibrarySort(sort: LibrarySort) {
        librarySortChanges += sort
        state.value = state.value.copy(librarySort = sort)
    }

    override fun setLibraryDownloadBadge(show: Boolean) {
        state.value = state.value.copy(libraryDownloadBadge = show)
    }

    override fun setLibraryLocalBadge(show: Boolean) {
        state.value = state.value.copy(libraryLocalBadge = show)
    }

    override fun setLibraryLanguageBadge(show: Boolean) {
        state.value = state.value.copy(libraryLanguageBadge = show)
    }

    override fun setLibraryLanguageIcon(useIcon: Boolean) {
        state.value = state.value.copy(libraryLanguageIcon = useIcon)
    }

    override fun setLibrarySourceBadge(show: Boolean) {
        state.value = state.value.copy(librarySourceBadge = show)
    }

    override fun setLibraryContinueReading(show: Boolean) {
        state.value = state.value.copy(libraryContinueReadingButton = show)
    }

    override fun setLibraryCategoryLabels(show: Boolean) {
        state.value = state.value.copy(libraryCategoryLabels = show)
    }

    override fun setShowUnreadBadges(show: Boolean) {
        state.value = state.value.copy(showUnreadBadges = show)
    }

    override fun setDefaultCategory(categoryId: Long?) {
        state.value = state.value.copy(defaultCategoryId = categoryId)
    }

    /** T35: every 仅限已下载 write (test observability). */
    val downloadedOnlyChanges: MutableList<Boolean> = mutableListOf()

    /** T35: every 无痕模式 write (test observability). */
    val incognitoChanges: MutableList<Boolean> = mutableListOf()

    override fun setLibraryDownloadedOnly(enabled: Boolean) {
        downloadedOnlyChanges += enabled
        state.value = state.value.copy(libraryDownloadedOnly = enabled)
    }

    override fun setIncognitoMode(enabled: Boolean) {
        incognitoChanges += enabled
        state.value = state.value.copy(incognitoMode = enabled)
    }

    /** T36: every search-concurrency write (test observability). */
    val searchConcurrencyChanges: MutableList<Int> = mutableListOf()

    override fun setSearchConcurrency(concurrency: Int) {
        val clamped = concurrency.coerceIn(
            SettingsKeys.MIN_SEARCH_CONCURRENCY,
            SettingsKeys.MAX_SEARCH_CONCURRENCY,
        )
        state.value = state.value.copy(searchConcurrency = clamped)
        searchConcurrencyChanges += clamped
    }

    override fun setDownloadConcurrency(concurrency: Int) {
        val clamped = concurrency.coerceIn(SettingsKeys.MIN_CONCURRENCY, SettingsKeys.MAX_CONCURRENCY)
        state.value = state.value.copy(downloadConcurrency = clamped)
        concurrencyChanges += clamped
    }

    override fun setDownloadDirectory(path: String) {
        state.value = state.value.copy(downloadDirectory = path)
    }

    override fun setOnboardingDone(done: Boolean) {
        onboardingChanges += done
        state.value = state.value.copy(onboardingDone = done)
    }
}

// T42: the three `staticCompositionLocalOf` values that used to end this file
// (LocalShioriSettings / LocalShioriSettingsStore / LocalShioriSettingsActions) are Compose
// types, so they stayed in :ui-shiori as `app/shiori/ui/settings/SettingsLocals.kt`.
