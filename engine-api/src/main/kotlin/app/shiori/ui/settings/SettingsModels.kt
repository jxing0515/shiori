package app.shiori.ui.settings

import app.shiori.ui.model.LibraryDisplayMode
import app.shiori.ui.model.LibrarySort
import app.shiori.ui.reader.ReaderColorFilterMode
import app.shiori.ui.reader.ReaderDisplayMode
import app.shiori.ui.reader.ReaderImageScale
import app.shiori.ui.reader.ReaderPageLayout
import app.shiori.ui.reader.ReaderTheme
import app.shiori.ui.reader.ReaderWebtoonScale

/**
 * Desktop settings model (T15).
 *
 * Every field here has a *consumer* in the UI/reader/download path — the rule for this task is
 * "no dead switches". The consumer is named next to each field, and `docs/adr/ADR-0008-settings.md`
 * keeps the full table.
 */

/** Appearance: upstream `theme_mode` (`ui/theme`). Consumer: `ShioriTheme`. */
enum class ThemeMode(val key: String) {
    SYSTEM("system"),
    LIGHT("light"),
    DARK("dark"),
    ;

    companion object {
        fun fromKey(key: String?): ThemeMode = entries.firstOrNull { it.key == key } ?: SYSTEM
    }
}

/**
 * T37 — the eight themes of the 外观 page (upstream `AppTheme`, trimmed to the set that has a real
 * palette here).
 *
 * Every entry resolves to a **complete** Material 3 `ColorScheme` (background / surface / outline /
 * on-surface text included), not just an accent colour; `ShioriThemePresets` owns that mapping.
 * Consumer: `ShioriTheme` — the whole window repaints on the next frame.
 *
 *  - [DEFAULT]   Komikku's own palette with the upstream `ColorScheme.active` accent;
 *  - [DYNAMIC]   Windows system accent as the seed (falls back to [DEFAULT] when unavailable);
 *  - [CUSTOM]    a user-picked seed colour (`ShioriSettings.customThemeSeed`);
 *  - [COTTONCANDY], [MOCHA], [CATPPUCCIN], [GREEN_APPLE], [LAVENDER] — the upstream palettes,
 *    copied 1:1 from the `colorscheme` package (each `*ColorScheme.kt` file).
 */
enum class ThemePreset(val key: String) {
    DEFAULT("default"),
    DYNAMIC("dynamic"),
    CUSTOM("custom"),
    COTTONCANDY("cottoncandy"),
    MOCHA("mocha"),
    CATPPUCCIN("catppuccin"),
    GREEN_APPLE("green_apple"),
    LAVENDER("lavender"),
    ;

    companion object {
        fun fromKey(key: String?): ThemePreset = entries.firstOrNull { it.key == key } ?: DEFAULT
    }
}

/**
 * Tap behaviour in the single-page viewer (upstream `reader_tap_zones` semantics).
 * Consumer: `SinglePageViewer`.
 */
enum class TapZoneMode(val key: String) {
    /** Left/right thirds page, the middle third toggles the HUD (Komikku default). */
    THIRDS("thirds"),

    /** Left/right halves page; the HUD can still be toggled from the keyboard/HUD button. */
    HALVES("halves"),

    /** Taps no longer page; a tap only toggles the HUD (paging via keys / HUD / wheel). */
    DISABLED("disabled"),
    ;

    companion object {
        fun fromKey(key: String?): TapZoneMode = entries.firstOrNull { it.key == key } ?: THIRDS
    }
}

/** Library grid layout. Consumer: `LibraryScreen`. `0` means adaptive (auto-fit). */
const val LIBRARY_COLUMNS_ADAPTIVE = 0

/**
 * T37 — the seed the 自定义 preset starts from (upstream's custom colour starts at the app's
 * default blue). Stored as ARGB in `app_theme_custom_seed`.
 */
const val DEFAULT_CUSTOM_THEME_SEED: Long = 0xFF2196F3

/**
 * Snapshot of every persisted desktop setting.
 *
 * Reader fields are the *same* preferences the reader itself reads/writes (`ReaderDataBridge`), so
 * the settings page and the reader never fork into two sources of truth.
 */
data class ShioriSettings(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    /**
     * T37: 主题预设 (the eight cards on the 外观 page). Consumer: `ShioriTheme`, which resolves the
     * preset into a full `ColorScheme`; the whole window repaints on the next frame and the value
     * is persisted, so the selection survives a restart.
     */
    val themePreset: ThemePreset = ThemePreset.DEFAULT,
    /** T37: 自定义 theme seed (ARGB). Consumer: `ShioriTheme` while [themePreset] is CUSTOM. */
    val customThemeSeed: Long = DEFAULT_CUSTOM_THEME_SEED,
    /**
     * T37: 纯黑深色模式 (upstream `theme_dark_amoled`). Consumer: `ShioriTheme` — in dark mode the
     * background/surface go to pure `#000000`. Ignored in light mode (the switch is disabled there).
     */
    val amoledDark: Boolean = false,
    /**
     * T37: 全景封面 (upstream `use_panorama_cover_manga_info`). Consumer: `MangaHeader` — the detail
     * page's cover switches from the 2:3 book crop to a full-width 3:2 panorama band; the library's
     * comfortable grid uses the panorama ratio too.
     */
    val panoramaCovers: Boolean = false,
    /**
     * T79: default reading mode for works that never picked one (upstream
     * `ReaderPreferences.defaultReadingMode()`, six values). Consumers: the reader (`DEFAULT` in
     * `mangas.viewer` resolves to this) and 设置 → 阅读 → 默认阅读模式.
     *
     * The direction is no longer a separate preference: upstream encodes it in the mode itself
     * (`LEFT_TO_RIGHT` / `RIGHT_TO_LEFT`), which is also what `mangas.viewer` stores.
     */
    val readerMode: ReaderDisplayMode = ReaderDisplayMode.RIGHT_TO_LEFT,
    /**
     * T79: 页面布局 (upstream `page_layout`): one page, two pages, or automatic by viewport shape.
     * Consumer: the reader's paged stage.
     */
    val readerPageLayout: ReaderPageLayout = ReaderPageLayout.SINGLE_PAGE,
    /**
     * T79: 双页切分 (upstream `pref_dual_page_split`). A wide page (a two-page spread scanned as
     * one image) is shown as its left/right half instead of scaled down into the screen.
     */
    val readerDualPageSplit: Boolean = false,
    /**
     * T79: 双页切分反向 (upstream `pref_dual_page_invert`) — swap which half comes first, for
     * left-to-right scans read as manga.
     */
    val readerDualPageInvert: Boolean = false,
    /**
     * T80: 图像缩放 (upstream `pref_image_scale_type_key`, five usable values). Consumer: the
     * reader's paged stage — 适应屏幕 / 拉伸 / 适应宽度 / 适应高度 / 原始尺寸.
     */
    val readerImageScale: ReaderImageScale = ReaderImageScale.FIT_SCREEN,
    /**
     * T81: 阅读器主题（上游 `pref_reader_theme_key`）—— 白 / 黑 / 灰 / 自动。Consumer: the reader
     * canvas; independent of the app theme, as upstream does it.
     */
    val readerTheme: ReaderTheme = ReaderTheme.BLACK,
    /** T81: 显示页码（上游 `pref_show_page_number_key`）—— 阅读区右下角的「第 N / M 页」。 */
    val readerShowPageNumber: Boolean = true,
    /**
     * T82: 裁剪白边（上游 `ReaderPreferences.cropBorders()`，键 `crop_borders`，默认关）。
     * Consumer: the reader's paged stage — trims uniform light borders before fitting the page.
     */
    val readerCropBorders: Boolean = false,
    /**
     * T83: 灰度（上游 `ReaderPreferences.grayscale()`，键 `pref_grayscale`）。
     * Consumer: the reader's page images (`filter: grayscale(1)`).
     */
    val readerGrayscale: Boolean = false,
    /**
     * T83: 反色（上游 `ReaderPreferences.invertedColors()`，键 `pref_inverted_colors`）。
     * Consumer: the reader's page images (`filter: invert(1)`), combinable with [readerGrayscale].
     */
    val readerInvertedColors: Boolean = false,
    /**
     * T84: 自定义颜色滤镜（上游 `pref_color_filter_key`）—— 给每页叠一层带混合模式的纯色。
     * [readerColorFilterValue] 是 ARGB（上游 `color_filter_value`，默认 0 = 全透明，即看不出效果）。
     */
    val readerColorFilter: Boolean = false,
    val readerColorFilterValue: Long = 0L,
    val readerColorFilterMode: ReaderColorFilterMode = ReaderColorFilterMode.DEFAULT,
    /**
     * T86: 长条模式的图像缩放（上游 `pref_webtoon_scale_type_key`）—— FIT 不缩放，
     * 其余几档按目标宽高比定页面宽度。
     */
    val readerWebtoonScale: ReaderWebtoonScale = ReaderWebtoonScale.FIT,
    val readerMaxZoom: Float = 4f,
    val tapZoneMode: TapZoneMode = TapZoneMode.THIRDS,
    val libraryColumns: Int = LIBRARY_COLUMNS_ADAPTIVE,
    /**
     * T33: 书架显示模式 (upstream `pref_display_mode_library`). Consumer: `LibraryScreen` —
     * it selects the real item layout, not just a stored value.
     */
    val libraryDisplayMode: LibraryDisplayMode = LibraryDisplayMode.default,
    /**
     * T33: 书架排序 (upstream `library_sorting_mode`). Consumer: `LibraryScreen` —
     * `LibrarySort.apply` reorders the shelf; the value survives a restart.
     */
    val librarySort: LibrarySort = LibrarySort.default,
    /**
     * T34 — shelf card markers, in upstream `LibraryPreferences` order and defaults
     * (`downloadBadge=false`, `unreadBadge=true`, `localBadge=true`, `languageBadge=true`,
     * `useLangIcon=true`, `sourceBadge=true`, `showContinueReadingButton=false`).
     * Every one of them has a consumer in `LibraryItems.kt`; none is a dead switch.
     */
    val libraryDownloadBadge: Boolean = false,
    val libraryLocalBadge: Boolean = true,
    val libraryLanguageBadge: Boolean = true,
    /** Upstream key `display_language_text`: language shown as an icon instead of its code. */
    val libraryLanguageIcon: Boolean = true,
    val librarySourceBadge: Boolean = true,
    val libraryContinueReadingButton: Boolean = false,
    /**
     * T34: 显示分类标签 — category names on the card. Upstream has no dedicated per-card key
     * (`display_category_tabs` controls the category *tab row*), so this is a Shiori key.
     */
    val libraryCategoryLabels: Boolean = true,
    val showUnreadBadges: Boolean = true,
    /** T21: category new shelf entries join automatically; `null` = none. Consumer: `SqlLibraryStore.add`. */
    val defaultCategoryId: Long? = null,
    /**
     * T35: 仅限已下载内容 (upstream `BasePreferences.downloadedOnly()`, More tab switch).
     *
     * Consumer: `LibraryStore.setDownloadedOnly` — the filter is applied by the store, not by the
     * screen, so every reader of `entries` sees the same shelf. Persisted, so it survives a restart.
     */
    val libraryDownloadedOnly: Boolean = false,
    /**
     * T35: 无痕模式 (upstream `BasePreferences.incognitoMode()`, More tab switch).
     *
     * Consumer: `ReaderDataBridge.saveProgress` — while it is on, the reader writes none of the
     * three reading records (chapter `read`, `lastPageRead`, history row).
     */
    val incognitoMode: Boolean = false,
    /**
     * T36: 全局搜索并发数 (浏览 → 全局搜索). Consumer: `SearchScreen` — the per-source searches run
     * under a semaphore of this size. Persisted, so the chosen limit survives a restart.
     */
    val searchConcurrency: Int = 3,
    val downloadConcurrency: Int = 3,
    /** `null` = the default under the data directory. Changing it applies on the next start. */
    val downloadDirectory: String? = null,
    /**
     * T26: the first-run guide was finished or skipped. Consumer: `ShioriApp` (renders
     * `OnboardingScreen` while false). 设置 → 高级 can set it back to `false` to show it again.
     */
    val onboardingDone: Boolean = false,
)
