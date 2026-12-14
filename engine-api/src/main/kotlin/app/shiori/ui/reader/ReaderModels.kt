package app.shiori.ui.reader

/**
 * Reader vocabulary for the Shiori desktop reader (T5).
 *
 * Upstream Komikku renders pages with `SubsamplingScaleImageView` + `ViewPager` / `RecyclerView`
 * (Android View system, `eu.kanade.tachiyomi.ui.reader.viewer.*`). The desktop reader keeps the
 * *semantics* of `ReadingMode` but implements them on Compose primitives:
 *
 *  - [ReadingMode.SINGLE_PAGE]  ~ upstream `LEFT_TO_RIGHT` / `RIGHT_TO_LEFT` (Pager viewer)
 *  - [ReadingMode.CONTINUOUS]   ~ upstream `WEBTOON` / `CONTINUOUS_VERTICAL` (Webtoon viewer)
 *
 * Zoom / pan used to be SSIV state; here it is [ReaderZoomState].
 */

/**
 * T79 — the six upstream reading modes (`ReadingMode` in
 * `komikku/app/.../ui/reader/setting/ReadingMode.kt`), including the two that only differ in the
 * strip's page gap.
 *
 * Why this exists next to [ReadingMode]: [ReadingMode] is the **viewer selector of the legacy
 * Compose reader** (two viewers), while this enum is the **stored preference vocabulary** that the
 * desktop reader and the wire share. Upstream stores the same six values in `mangas.viewer`
 * (`flagValue`) and in `pref_default_reading_mode_key`, so a Komikku backup imported here and a
 * Shiori database opened there agree on the number.
 *
 *  - [DEFAULT]           inherit the global default (`ShioriSettings.readerMode`);
 *  - [LEFT_TO_RIGHT]     pager, left-to-right (comic);
 *  - [RIGHT_TO_LEFT]     pager, right-to-left (manga) — upsteam's own default;
 *  - [VERTICAL]          pager, one page per screen, paged vertically;
 *  - [WEBTOON]           continuous strip, pages butted together (no gap);
 *  - [CONTINUOUS_VERTICAL] continuous strip, 15dp between pages (upstream `isContinuous = false`).
 */
enum class ReaderDisplayMode(val key: String, val flagValue: Int) {
    DEFAULT("default", 0x00000000),
    LEFT_TO_RIGHT("ltr", 0x00000001),
    RIGHT_TO_LEFT("rtl", 0x00000002),
    VERTICAL("vertical", 0x00000003),
    WEBTOON("webtoon", 0x00000004),
    CONTINUOUS_VERTICAL("continuous_vertical", 0x00000005),
    ;

    /** Webtoon-style viewers: one scrolling strip instead of a pager. */
    val isStrip: Boolean get() = this == WEBTOON || this == CONTINUOUS_VERTICAL

    /** Pager-style viewers (everything that is not a strip). */
    val isPaged: Boolean get() = !isStrip

    /**
     * Reading direction of a pager mode. Strip and vertical modes read top-to-bottom, where the
     * left/right hint has no meaning, so they report upstream's default.
     */
    val direction: ReadingDirection
        get() = if (this == RIGHT_TO_LEFT) ReadingDirection.RIGHT_TO_LEFT else ReadingDirection.LEFT_TO_RIGHT

    /**
     * Gap between pages in the strip, in CSS pixels: upstream adds a 15dp bottom margin only when
     * the webtoon viewer runs with `isContinuous = false` (CONTINUOUS_VERTICAL).
     */
    val stripPageGap: Int get() = if (this == CONTINUOUS_VERTICAL) 15 else 0

    /** The legacy Compose reader only knows "pager" and "strip". */
    fun toLegacyReadingMode(): ReadingMode = if (isStrip) ReadingMode.CONTINUOUS else ReadingMode.SINGLE_PAGE

    companion object {
        /**
         * Bits of `mangas.viewer` that hold the mode (upstream `ReadingMode.MASK`). The rest of the
         * column can carry `ReaderOrientation` bits, which this reader does not own.
         */
        const val VIEWER_MASK: Int = 0x00000007

        /**
         * Accepts the T58-era keys as well (`single` / `continuous`), so an existing
         * `reader_reading_mode` preference keeps working after the upgrade.
         */
        fun fromKey(key: String?): ReaderDisplayMode = when (key) {
            "single" -> LEFT_TO_RIGHT
            "continuous" -> WEBTOON
            else -> entries.firstOrNull { it.key == key } ?: DEFAULT
        }

        /** Inverse of [flagValue] for `mangas.viewer`; an unknown number falls back to [DEFAULT]. */
        fun fromFlagValue(value: Int?): ReaderDisplayMode =
            entries.firstOrNull { it.flagValue == value } ?: DEFAULT
    }
}

/**
 * T81 — the reader's own background colour (upstream `ReaderPreferences.readerTheme()`,
 * preference key `pref_reader_theme_key`, default [BLACK]).
 *
 * Deliberately independent of the app theme, exactly like upstream: a light app can read on a
 * black canvas. [AUTOMATIC] picks black or white per page from the page's own brightness, which is
 * what `ImageUtil.chooseBackground` does upstream.
 */
enum class ReaderTheme(val key: String, val value: Int) {
    WHITE("white", 0),
    BLACK("black", 1),
    /** Upstream's `0x202125`. */
    GRAY("gray", 2),
    AUTOMATIC("automatic", 3),
    ;

    companion object {
        fun fromKey(key: String?): ReaderTheme = entries.firstOrNull { it.key == key } ?: BLACK

        fun fromValue(value: Int?): ReaderTheme = entries.firstOrNull { it.value == value } ?: BLACK
    }
}

/**
 * T86 — 长条模式的图像缩放（上游 `ReaderPreferences.WebtoonScaleType`，键
 * `pref_webtoon_scale_type_key`，默认 [FIT]）。
 *
 * 语义与上游一致：`FIT` 不缩放（今天的按宽度铺）；其余几档把长条的页面宽度定成
 * 「视口高度 × 比例」，也就是让一屏看起来是 4:3 / 3:2 / 16:9 / 20:9。
 */
enum class ReaderWebtoonScale(val key: String, val value: Int, val ratio: Float) {
    FIT("fit", 0, 0f),
    R4_3("4_3", 1, 3f / 4f),
    R3_2("3_2", 2, 2f / 3f),
    R16_9("16_9", 3, 9f / 16f),
    R20_9("20_9", 4, 9f / 20f),
    ;

    companion object {
        fun fromKey(key: String?): ReaderWebtoonScale = entries.firstOrNull { it.key == key } ?: FIT

        fun fromValue(value: Int?): ReaderWebtoonScale = entries.firstOrNull { it.value == value } ?: FIT
    }
}

/**
 * T84 — 自定义颜色滤镜的混合模式（上游 `ReaderPreferences.ColorFilterMode`，键
 * `color_filter_mode`，值是列表下标）。上游用的是 Android `BlendMode`；这里用 CSS
 * `mix-blend-mode` 的同名模式，语义一一对应。
 */
enum class ReaderColorFilterMode(val key: String, val value: Int) {
    /** 标准：颜色直接叠在页图上（`SrcOver` == CSS `normal` + 半透明前景）。 */
    DEFAULT("default", 0),
    MULTIPLY("multiply", 1),
    SCREEN("screen", 2),
    OVERLAY("overlay", 3),
    LIGHTEN("lighten", 4),
    DARKEN("darken", 5),
    ;

    companion object {
        fun fromKey(key: String?): ReaderColorFilterMode =
            entries.firstOrNull { it.key == key } ?: DEFAULT

        fun fromValue(value: Int?): ReaderColorFilterMode =
            entries.firstOrNull { it.value == value } ?: DEFAULT
    }
}

/**
 * T83 — 灰度 / 反色的偏好由引擎保存（`pref_grayscale` / `pref_inverted_colors`），
 * 渲染在阅读器里用 CSS filter 完成。
 */

/**
 * T80 — how a page image is fitted into the reading area (upstream `ReaderPreferences.imageScaleType()`,
 * preference key `pref_image_scale_type_key`, default [FIT_SCREEN]).
 *
 * The stored value is upstream's 1-based index, so a Komikku preference file keeps meaning the
 * same thing here. Komikku's sixth entry (`smart_fit`) is deliberately absent: it is a fork-only
 * extra whose per-image rule is not documented in the source we can read, and shipping a guess
 * would be worse than not offering it.
 */
enum class ReaderImageScale(val key: String, val value: Int) {
    /** The whole page fits inside the viewport (both dimensions). Upstream default. */
    FIT_SCREEN("fit_screen", 1),

    /** Fill the viewport and distort the aspect ratio (upstream `stretch`). */
    STRETCH("stretch", 2),

    /** Width fills the viewport; a taller page scrolls vertically. */
    FIT_WIDTH("fit_width", 3),

    /** Height fills the viewport; a wider page scrolls horizontally. */
    FIT_HEIGHT("fit_height", 4),

    /** Natural pixel size (no scaling); scrolls in both directions when it does not fit. */
    ORIGINAL_SIZE("original_size", 5),
    ;

    companion object {
        fun fromKey(key: String?): ReaderImageScale = entries.firstOrNull { it.key == key } ?: FIT_SCREEN

        fun fromValue(value: Int?): ReaderImageScale = entries.firstOrNull { it.value == value } ?: FIT_SCREEN
    }
}

/**
 * T79 — how many pages are on screen at once in a pager mode (upstream `PagerConfig.PageLayout`,
 * preference key `page_layout`, default [AUTOMATIC]).
 */
enum class ReaderPageLayout(val key: String, val value: Int) {
    /** One page per screen. */
    SINGLE_PAGE("single", 0),

    /** Two pages side by side. A wide page (two-page spread) still gets the whole screen. */
    DOUBLE_PAGES("double", 1),

    /**
     * Upstream "automatic orientation": pages go side by side when the viewport is wider than it
     * is tall, one per screen otherwise.
     */
    AUTOMATIC("automatic", 2),
    ;

    companion object {
        fun fromKey(key: String?): ReaderPageLayout = entries.firstOrNull { it.key == key } ?: SINGLE_PAGE

        fun fromValue(value: Int?): ReaderPageLayout = entries.firstOrNull { it.value == value } ?: SINGLE_PAGE
    }
}

/** How pages are laid out while reading. Mirrors the two upstream `ViewerType`s. */
enum class ReadingMode(val key: String) {
    /** One page per screen, tap / arrow-key paging. */
    SINGLE_PAGE("single"),

    /** Vertically scrolling strip (webtoon). */
    CONTINUOUS("continuous"),
    ;

    val next: ReadingMode get() = if (this == SINGLE_PAGE) CONTINUOUS else SINGLE_PAGE

    companion object {
        fun fromKey(key: String?): ReadingMode = entries.firstOrNull { it.key == key } ?: SINGLE_PAGE
    }
}

/**
 * Paging direction in [ReadingMode.SINGLE_PAGE].
 *
 * Upstream flips the tap regions for `RIGHT_TO_LEFT` (manga) instead of changing the page order,
 * so the meaning of the left/right screen halves changes while the page index still increases.
 */
enum class ReadingDirection(val key: String) {
    LEFT_TO_RIGHT("ltr"),
    RIGHT_TO_LEFT("rtl"),
    ;

    companion object {
        fun fromKey(key: String?): ReadingDirection =
            entries.firstOrNull { it.key == key } ?: LEFT_TO_RIGHT
    }
}

/**
 * One loadable page.
 *
 * @param index 0-based page index inside the chapter (what progress is stored as).
 * @param number 1-based number shown to the user ("第 N 页").
 * @param url Coil model. `file:/...` for the local fixtures shipped with M1, `https://...` once
 *   the extension host (T2/T6) supplies real page URLs.
 * @param aspectRatio width / height hint, known before the image is decoded so the continuous
 *   viewer can reserve the right height (no layout jump). 2:3-ish for a manga page.
 */
data class ReaderPage(
    val index: Int,
    val number: Int,
    val url: String,
    val aspectRatio: Float = 0.72f,
)

/** Reader preferences that survive a restart (upstream: `ReaderPreferences`). */
data class ReaderSettings(
    val mode: ReadingMode = ReadingMode.SINGLE_PAGE,
    val direction: ReadingDirection = ReadingDirection.LEFT_TO_RIGHT,
    /** Last zoom level (current page scale). */
    val zoom: Float = 1f,
    /** T15: upper bound for [zoom] (settings page). */
    val maxZoom: Float = 4f,
    /** T15: single-page tap behaviour (settings page). */
    val tapZone: app.shiori.ui.settings.TapZoneMode = app.shiori.ui.settings.TapZoneMode.THIRDS,
)

/** Saved position inside one chapter (upstream: `Chapter.lastPageRead` + history row). */
data class ReaderProgress(
    val sourceId: String,
    val mangaUrl: String,
    val chapterUrl: String,
    val pageIndex: Int,
    val pageCount: Int,
    val updatedAt: Long = System.currentTimeMillis(),
) {
    /** 1-based position shown in the HUD. */
    val pageNumber: Int get() = (pageIndex + 1).coerceAtLeast(1)

    val fraction: Float
        get() = if (pageCount <= 0) 0f else (pageIndex + 1).toFloat() / pageCount.toFloat()
}
