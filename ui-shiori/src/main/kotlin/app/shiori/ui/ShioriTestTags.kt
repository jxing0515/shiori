package app.shiori.ui

/**
 * Stable semantics tags used by the Compose UI tests (`desktop/src/test`).
 *
 * Keeping them in the main source set means a test asserts against the same constants the
 * screens set, so renaming a tag breaks compilation instead of silently breaking the suite.
 */
object ShioriTestTags {
    const val NAV_RAIL = "shiori-nav-rail"

    /**
     * T41: the title content of [app.shiori.ui.components.ShioriTopBar] — its left edge is what the
     * content-column tests assert (the bar is full width, the title lines up with the rows below).
     */
    const val TOP_BAR_TITLE = "top-bar-title"
    const val LIBRARY_SCREEN = "library-screen"
    const val LIBRARY_EMPTY = "library-empty"
    const val LIBRARY_GRID = "library-grid"
    const val LIBRARY_LIST = "library-list"

    // --- T33: library toolbar + filter/sort/display panel --------------------------------
    const val LIBRARY_FILTER_SORT = "library-filter-sort"
    const val LIBRARY_MORE = "library-more"
    const val LIBRARY_MORE_SELECT_ALL = "library-more-select-all"
    const val LIBRARY_MORE_REFRESH = "library-more-refresh"
    const val LIBRARY_PANEL = "library-panel"
    const val LIBRARY_PANEL_CLOSE = "library-panel-close"
    const val LIBRARY_TAB_FILTER = "library-tab-filter"
    const val LIBRARY_TAB_SORT = "library-tab-sort"
    const val LIBRARY_TAB_DISPLAY = "library-tab-display"
    const val LIBRARY_TAB_GROUP = "library-tab-group"
    const val LIBRARY_COLUMNS_SLIDER = "library-columns-slider"
    const val LIBRARY_SORT_INDICATOR = "library-sort-indicator"

    fun librarySortOption(typeKey: String): String = "library-sort-option-$typeKey"

    fun libraryDisplayModeOption(modeKey: String): String = "library-display-option-$modeKey"

    /** Container of the currently rendered mode, e.g. `library-mode-COMFORTABLE_GRID`. */
    fun libraryMode(modeKey: String): String = "library-mode-$modeKey"

    /** Title text of a cover item (grid modes overlay it, comfortable modes put it below). */
    fun libraryItemTitle(url: String): String = "library-title-$url"

    // --- T34: shelf card markers (each has a switch in the 显示 tab) --------------------
    fun libraryDownloadBadge(url: String): String = "library-download-$url"

    fun libraryLocalBadge(url: String): String = "library-local-$url"

    fun libraryLanguageIcon(url: String): String = "library-language-icon-$url"

    fun libraryLanguageText(url: String): String = "library-language-text-$url"

    fun libraryContinueReading(url: String): String = "library-continue-$url"

    fun libraryCategory(url: String): String = "library-category-$url"

    /** One checkbox row in the 显示 tab's 标记和按钮 / 标签 groups. */
    fun libraryBadgeToggle(key: String): String = "library-badge-toggle-$key"
    const val BROWSE_SCREEN = "browse-screen"
    const val BROWSE_SOURCES = "browse-sources"
    const val SEARCH_SCREEN = "search-screen"
    const val SEARCH_FIELD = "search-field"
    const val SEARCH_RESULTS = "search-results"
    const val MANGA_SCREEN = "manga-screen"
    const val MANGA_CONTENT = "manga-content"
    const val CHAPTER_LIST = "chapter-list"
    const val CHAPTER_HEADER = "chapter-header"
    const val BOOKMARK_TOGGLE = "bookmark-toggle"
    const val ABOUT_SCREEN = "about-screen"
    const val ERROR_STATE = "error-state"
    /** T30: the browse screen's one-line source status (counts only). */
    const val SOURCE_STATUS_SUMMARY = "source-status-summary"

    /** T30: "查看详情" inside the summary line — opens 设置 → 高级 → 扩展诊断. */
    const val SOURCE_STATUS_DETAILS = "source-status-details"

    /** T6/T30: source status lines for catalogues without diagnostics (demo / test only). */
    const val SOURCE_NOTICES = "source-notices"

    // --- T30: extension diagnostics (设置 → 高级 → 扩展诊断) ---------------------------------
    const val EXTENSION_DIAGNOSTICS_SCREEN = "extension-diagnostics-screen"
    const val EXTENSION_DIAGNOSTICS_LOADING = "extension-diagnostics-loading"
    const val EXTENSION_DIAGNOSTICS_EMPTY = "extension-diagnostics-empty"
    const val EXTENSION_DIAGNOSTICS_CONTENT = "extension-diagnostics-content"
    const val EXTENSION_DIAGNOSTICS_FAILURES = "extension-diagnostics-failures"
    const val EXTENSION_DIAGNOSTICS_DUPLICATES = "extension-diagnostics-duplicates"
    const val EXTENSION_DIAGNOSTICS_FILTER_FAILURES = "extension-diagnostics-filter-failures"
    const val EXTENSION_DIAGNOSTICS_DIRECTORY = "extension-diagnostics-directory"

    // --- T5 reader ----------------------------------------------------------------
    const val READER_SCREEN = "reader-screen"
    const val READER_SURFACE = "reader-surface"
    const val READER_HUD = "reader-hud"
    const val READER_BACK = "reader-back"
    const val READER_PAGE_LOADING = "reader-page-loading"
    const val READER_PAGE_ERROR = "reader-page-error"
    const val READER_PAGE_INDICATOR = "reader-page-indicator"
    const val READER_PREV_PAGE = "reader-prev-page"
    const val READER_NEXT_PAGE = "reader-next-page"
    const val READER_PREV_CHAPTER = "reader-prev-chapter"
    const val READER_NEXT_CHAPTER = "reader-next-chapter"
    const val READER_MODE_TOGGLE = "reader-mode-toggle"
    const val READER_DIRECTION_TOGGLE = "reader-direction-toggle"
    const val READER_ZOOM_IN = "reader-zoom-in"
    const val READER_ZOOM_OUT = "reader-zoom-out"
    const val READER_ZOOM_RESET = "reader-zoom-reset"
    const val READER_CONTINUOUS = "reader-continuous"
    const val READER_EMPTY = "reader-empty"
    const val READER_ERROR = "reader-error"
    const val READER_CHAPTER_END = "reader-chapter-end"
    const val READER_PAGE_DECODED = "reader-page-decoded"
    const val READER_ZOOM_LEVEL = "reader-zoom-level"
    const val READER_MODE_LABEL = "reader-mode-label"
    const val READER_SEEK = "reader-seek"
    const val READER_RESTORED = "reader-restored"

    /** Present only while the page currently shown has finished decoding (test synchronization). */
    const val READER_PAGE_READY = "reader-page-ready"

    fun readerPage(index: Int): String = "reader-page-$index"

    fun railItem(key: String): String = "rail-$key"

    fun source(sourceId: String): String = "source-$sourceId"

    fun manga(url: String): String = "manga-$url"

    fun chapter(url: String): String = "chapter-$url"

    // --- T10: main tabs (5) --------------------------------------------------------
    const val HISTORY_SCREEN = "history-screen"
    const val HISTORY_LIST = "history-list"
    const val HISTORY_EMPTY = "history-empty"
    const val HISTORY_REFRESH = "history-refresh"
    const val HISTORY_CLEAR_ALL = "history-clear-all"
    const val HISTORY_SELECT_ALL = "history-select-all"
    const val HISTORY_DELETE_SELECTED = "history-delete-selected"
    const val HISTORY_CONFIRM_DIALOG = "history-confirm-dialog"
    const val HISTORY_CONFIRM_ACTION = "history-confirm-action"
    const val HISTORY_CONFIRM_CANCEL = "history-confirm-cancel"
    const val HISTORY_EXIT_SELECTION = "history-exit-selection"

    const val UPDATES_SCREEN = "updates-screen"
    const val UPDATES_LIST = "updates-list"
    const val UPDATES_EMPTY = "updates-empty"
    const val UPDATES_REFRESH = "updates-refresh"
    const val UPDATES_CHECK = "updates-check"
    const val UPDATES_CHECKING = "updates-checking"

    const val MORE_SCREEN = "more-screen"
    const val MORE_ABOUT_ENTRY = "more-about"
    const val MORE_SETTINGS_ENTRY = "more-settings"
    const val MORE_CATEGORIES_ENTRY = "more-categories"
    const val MORE_STATISTICS_ENTRY = "more-statistics"
    const val MORE_DOWNLOADS_ENTRY = "more-downloads"

    // --- T35: More hub — switches + the three missing entries ----------------------------
    const val MORE_DOWNLOADED_ONLY_ENTRY = "more-downloaded-only"
    const val MORE_DOWNLOADED_ONLY_SWITCH = "more-downloaded-only-switch"
    const val MORE_INCOGNITO_ENTRY = "more-incognito"
    const val MORE_INCOGNITO_SWITCH = "more-incognito-switch"
    const val MORE_UPDATE_ERRORS_ENTRY = "more-update-errors"
    const val MORE_DATA_STORAGE_ENTRY = "more-data-storage"
    const val MORE_BATCH_IMPORT_ENTRY = "more-batch-import"

    const val DATA_STORAGE_SCREEN = "data-storage-screen"
    const val DATA_STORAGE_TOTAL = "data-storage-total"
    const val DATA_STORAGE_DOWNLOADS = "data-storage-downloads"
    const val DATA_STORAGE_CACHE = "data-storage-cache"
    const val DATA_STORAGE_LOGS = "data-storage-logs"
    const val DATA_STORAGE_RECALCULATE = "data-storage-recalculate"

    /**
     * T38: shown only when no backup store is attached (previews/tests) — the page then states the
     * gap instead of drawing buttons that cannot work. Renamed from the T35 `…-placeholder` tag
     * because it is now the "engine unavailable" branch, not a permanent placeholder.
     */
    const val DATA_STORAGE_BACKUP_UNAVAILABLE = "data-storage-backup-unavailable"

    // --- T38: 备份与恢复 (导出 / 预览 / 合并与覆盖导入) -------------------------------------
    const val DATA_STORAGE_BACKUP_EXPORT = "data-storage-backup-export"

    /** The two lines under the export row: what a backup includes / does not include. */
    const val DATA_STORAGE_BACKUP_INCLUDES = "data-storage-backup-includes"
    const val DATA_STORAGE_BACKUP_EXCLUDES = "data-storage-backup-excludes"
    const val DATA_STORAGE_BACKUP_IMPORT = "data-storage-backup-import"
    const val DATA_STORAGE_BACKUP_BUSY = "data-storage-backup-busy"
    const val DATA_STORAGE_BACKUP_ERROR = "data-storage-backup-error"
    const val DATA_STORAGE_BACKUP_EXPORT_RESULT = "data-storage-backup-export-result"
    const val DATA_STORAGE_BACKUP_IMPORT_RESULT = "data-storage-backup-import-result"

    const val BACKUP_PREVIEW_DIALOG = "backup-preview-dialog"
    const val BACKUP_PREVIEW_SOURCE = "backup-preview-source"
    const val BACKUP_PREVIEW_MANGAS = "backup-preview-mangas"
    const val BACKUP_PREVIEW_CHAPTERS = "backup-preview-chapters"
    const val BACKUP_PREVIEW_MODE_MERGE = "backup-preview-mode-merge"
    const val BACKUP_PREVIEW_MODE_OVERWRITE = "backup-preview-mode-overwrite"
    const val BACKUP_PREVIEW_CONFIRM = "backup-preview-confirm"
    const val BACKUP_PREVIEW_CANCEL = "backup-preview-cancel"

    const val BACKUP_OVERWRITE_CONFIRM_DIALOG = "backup-overwrite-confirm-dialog"
    const val BACKUP_OVERWRITE_CONFIRM_BODY = "backup-overwrite-confirm-body"
    const val BACKUP_OVERWRITE_CONFIRM_ACTION = "backup-overwrite-confirm-action"
    const val BACKUP_OVERWRITE_CONFIRM_CANCEL = "backup-overwrite-confirm-cancel"

    const val BATCH_IMPORT_SCREEN = "batch-import-screen"

    // --- T16: statistics screen ----------------------------------------------------
    const val STATISTICS_SCREEN = "statistics-screen"
    const val STATISTICS_LOADING = "statistics-loading"
    const val STATISTICS_EMPTY = "statistics-empty"
    const val STATISTICS_ERROR = "statistics-error"
    const val STATISTICS_CONTENT = "statistics-content"
    const val STATISTICS_TOTAL_MANGA = "statistics-total-manga"
    const val STATISTICS_TOTAL_CHAPTERS = "statistics-total-chapters"
    const val STATISTICS_READ_CHAPTERS = "statistics-read-chapters"
    const val STATISTICS_UNREAD_CHAPTERS = "statistics-unread-chapters"
    const val STATISTICS_BOOKMARKS = "statistics-bookmarks"
    const val STATISTICS_HISTORY = "statistics-history"
    const val STATISTICS_READ_DURATION = "statistics-read-duration"
    const val STATISTICS_BY_SOURCE_EMPTY = "statistics-by-source-empty"
    const val STATISTICS_BY_CATEGORY_EMPTY = "statistics-by-category-empty"

    fun statisticsSourceRow(sourceId: String): String = "statistics-source-$sourceId"

    fun statisticsCategoryRow(categoryId: Long): String = "statistics-category-$categoryId"

    fun historyRow(id: Long): String = "history-row-$id"

    fun historyDelete(id: Long): String = "history-delete-$id"

    fun updateRow(mangaId: Long): String = "update-row-$mangaId"

    fun updateUnread(mangaId: Long): String = "update-unread-$mangaId"

    // --- T15: settings -------------------------------------------------------------
    const val SETTINGS_SCREEN = "settings-screen"
    const val SETTINGS_APPEARANCE_SCREEN = "settings-appearance-screen"
    const val SETTINGS_READER_SCREEN = "settings-reader-screen"
    const val SETTINGS_LIBRARY_SCREEN = "settings-library-screen"
    const val SETTINGS_DOWNLOADS_SCREEN = "settings-downloads-screen"
    const val SETTINGS_ADVANCED_SCREEN = "settings-advanced-screen"

    const val SETTINGS_ROW_APPEARANCE = "settings-row-appearance"
    const val SETTINGS_ROW_READER = "settings-row-reader"
    const val SETTINGS_ROW_LIBRARY = "settings-row-library"
    const val SETTINGS_ROW_DOWNLOADS = "settings-row-downloads"
    const val SETTINGS_ROW_ADVANCED = "settings-row-advanced"
    const val SETTINGS_ROW_ABOUT = "settings-row-about"

    // --- T36: two-pane settings + the four categories upstream has ------------------------
    /** The left category list (EXPANDED only). */
    const val SETTINGS_CATEGORY_PANE = "settings-category-pane"

    /** The embedded detail pane (EXPANDED only) — switching categories does not navigate. */
    const val SETTINGS_DETAIL_PANE = "settings-detail-pane"
    const val SETTINGS_ROW_PROGRESS = "settings-row-progress"
    const val SETTINGS_ROW_BROWSE = "settings-row-browse"
    const val SETTINGS_ROW_DATA_STORAGE = "settings-row-data-and-storage"
    const val SETTINGS_ROW_PRIVACY = "settings-row-privacy"

    const val SETTINGS_PROGRESS_SCREEN = "settings-progress-screen"
    const val SETTINGS_BROWSE_SCREEN = "settings-browse-screen"
    const val SETTINGS_PRIVACY_SCREEN = "settings-privacy-screen"

    /** 浏览 → 全局搜索: the search-concurrency choice row (`settings-choice-<prefix>`). */
    const val SETTINGS_SEARCH_CONCURRENCY = "settings-choice-search-concurrency"
    const val SETTINGS_PRIVACY_APP_LOCK = "settings-privacy-app-lock"
    const val SETTINGS_PRIVACY_INCOGNITO_SWITCH = "settings-privacy-incognito"

    /** Category row inside the two-pane list, keyed by `SettingsCategory.key`. */
    fun settingsCategoryRow(key: String): String = "settings-row-$key"

    /** The leading icon of a category row (proves "icon + title + subtitle", not text only). */
    fun settingsCategoryIcon(key: String): String = "settings-row-icon-$key"

    const val SETTINGS_LANGUAGE_ROW = "settings-language-row"

    // --- T37: 外观 page — segmented theme mode + eight theme presets + pure black -----------
    /** The horizontally scrolling row that holds the eight preview cards. */
    const val SETTINGS_THEME_PRESETS = "settings-theme-presets"

    /** One segment of the 主题 segmented control; key is `ThemeMode.key`. */
    fun settingsSegment(prefix: String, key: String): String = "settings-segment-$prefix-$key"

    /** One theme preset card; key is `ThemePreset.key`. Clicking it applies the palette. */
    fun settingsThemePreset(key: String): String = "settings-theme-preset-$key"

    /** The check mark on the selected preset — proves the selected state is drawn, not only stored. */
    fun settingsThemePresetCheck(key: String): String = "settings-theme-preset-check-$key"

    const val SETTINGS_AMOLED_SWITCH = "settings-amoled-dark"
    const val SETTINGS_CUSTOM_SEED = "settings-custom-seed"
    const val SETTINGS_CUSTOM_SEED_SWATCH = "settings-custom-seed-swatch"
    const val SETTINGS_CUSTOM_SEED_HUE = "settings-custom-seed-hue"
    const val SETTINGS_CUSTOM_SEED_SATURATION = "settings-custom-seed-saturation"
    const val SETTINGS_CUSTOM_SEED_LIGHTNESS = "settings-custom-seed-lightness"
    const val SETTINGS_COVER_BASED_THEME_ROW = "settings-cover-based-theme"
    const val SETTINGS_COVER_BASED_STYLE_ROW = "settings-cover-based-style"
    const val SETTINGS_PANORAMA_SWITCH = "settings-panorama-cover"

    /** Present only while the manga detail header renders the cover as a panorama band. */
    const val MANGA_HEADER_PANORAMA = "manga-header-panorama"

    const val SETTINGS_UNREAD_BADGES_SWITCH = "settings-unread-badges"
    const val SETTINGS_OPEN_DATA_DIR = "settings-open-data-dir"
    const val SETTINGS_OPEN_LOG_DIR = "settings-open-log-dir"
    const val SETTINGS_OPEN_DOWNLOAD_DIR = "settings-open-download-dir"
    const val SETTINGS_CHANGE_DOWNLOAD_DIR = "settings-change-download-dir"
    const val SETTINGS_CLEAR_HISTORY = "settings-clear-history"
    const val SETTINGS_CLEAR_CACHE = "settings-clear-cache"
    const val SETTINGS_ROW_EXTENSION_DIAGNOSTICS = "settings-row-extension-diagnostics"
    const val SETTINGS_VERSION_ROW = "settings-version-row"
    const val SETTINGS_UPSTREAM_ROW = "settings-upstream-row"

    fun settingsOption(prefix: String, label: String): String = "settings-option-$prefix-$label"

    fun settingsChoice(prefix: String): String = "settings-choice-$prefix"

    fun libraryUnreadBadge(mangaUrl: String): String = "library-unread-$mangaUrl"

    // --- T19: covers ---------------------------------------------------------------
    fun coverPlaceholder(title: String): String = "cover-placeholder-$title"

    fun coverImage(title: String): String = "cover-image-$title"

    // --- T17: download queue --------------------------------------------------------------
    const val DOWNLOADS_SCREEN = "downloads-screen"
    const val DOWNLOADS_LIST = "downloads-list"
    const val DOWNLOADS_EMPTY = "downloads-empty"
    const val DOWNLOADS_SUMMARY = "downloads-summary"
    const val DOWNLOADS_PROGRESS = "downloads-progress"
    const val DOWNLOADS_PAUSE = "downloads-pause"
    const val DOWNLOADS_RESUME = "downloads-resume"
    const val DOWNLOADS_CANCEL_ALL = "downloads-cancel-all"
    const val DOWNLOADS_CLEAR_COMPLETED = "downloads-clear-completed"
    const val DOWNLOADS_DISK_USAGE = "downloads-disk-usage"
    const val DOWNLOADS_DOWNLOADED_SECTION = "downloads-downloaded-section"

    fun downloadRow(chapterId: Long): String = "download-row-$chapterId"

    fun downloadCancel(chapterId: Long): String = "download-cancel-$chapterId"

    fun downloadRetry(chapterId: Long): String = "download-retry-$chapterId"

    fun downloadRemove(chapterId: Long): String = "download-remove-$chapterId"

    fun downloadProgress(chapterId: Long): String = "download-progress-$chapterId"

    fun downloadGroup(mangaId: Long): String = "download-group-$mangaId"

    fun downloadGroupRemove(chapterId: Long): String = "download-group-remove-$chapterId"

    fun chapterDownload(url: String): String = "chapter-download-$url"

    fun chapterDownloaded(url: String): String = "chapter-downloaded-$url"

    // --- T24: manga detail action surface ---------------------------------------------------
    const val MANGA_MENU = "manga-menu"
    const val MANGA_MENU_EDIT = "manga-menu-edit"
    const val MANGA_MENU_SHARE = "manga-menu-share"
    const val MANGA_MENU_TRACKING = "manga-menu-tracking"
    const val MANGA_MENU_REMOVE = "manga-menu-remove"
    const val MANGA_MENU_DOWNLOADS = "manga-menu-downloads"

    const val MANGA_EDIT_DIALOG = "manga-edit-dialog"
    const val MANGA_EDIT_TITLE = "manga-edit-title"
    const val MANGA_EDIT_AUTHOR = "manga-edit-author"
    const val MANGA_EDIT_ARTIST = "manga-edit-artist"
    const val MANGA_EDIT_COVER = "manga-edit-cover"
    const val MANGA_EDIT_DESCRIPTION = "manga-edit-description"
    const val MANGA_EDIT_GENRES = "manga-edit-genres"
    const val MANGA_EDIT_STATUS = "manga-edit-status"
    const val MANGA_EDIT_SOURCE_HINT = "manga-edit-source-hint"
    const val MANGA_EDIT_RESET = "manga-edit-reset"
    const val MANGA_EDIT_SAVE = "manga-edit-save"
    const val MANGA_EDIT_CANCEL = "manga-edit-cancel"

    const val MANGA_DELETE_DIALOG = "manga-delete-dialog"
    const val MANGA_DELETE_CHAPTERS = "manga-delete-chapters"
    const val MANGA_DELETE_DOWNLOADS = "manga-delete-downloads"
    const val MANGA_DELETE_CONFIRM = "manga-delete-confirm"
    const val MANGA_DELETE_CANCEL = "manga-delete-cancel"

    const val MANGA_TRACKING_ENTRY = "manga-tracking-entry"
    const val MANGA_TRACKING_SETTINGS = "manga-tracking-settings"
    const val MANGA_TRACKING_DIALOG = "manga-tracking-dialog"
    const val MANGA_TRACKING_DIALOG_OK = "manga-tracking-dialog-ok"

    const val CHAPTER_SORT_BUTTON = "chapter-sort-button"
    const val CHAPTER_FILTER_ALL = "chapter-filter-all"
    const val CHAPTER_FILTER_UNREAD = "chapter-filter-unread"
    const val CHAPTER_FILTER_READ = "chapter-filter-read"
    const val CHAPTER_VIEW_SUMMARY = "chapter-view-summary"

    const val CHAPTER_SELECTION_TOOLBAR = "chapter-selection-toolbar"
    const val CHAPTER_SELECTION_COUNT = "chapter-selection-count"
    const val CHAPTER_SELECT_ALL = "chapter-select-all"
    const val CHAPTER_BATCH_READ = "chapter-batch-read"
    const val CHAPTER_BATCH_UNREAD = "chapter-batch-unread"
    const val CHAPTER_BATCH_DOWNLOAD = "chapter-batch-download"
    const val CHAPTER_EXIT_SELECTION = "chapter-exit-selection"

    fun chapterSortOption(label: String): String = "chapter-sort-$label"

    fun chapterSelect(url: String): String = "chapter-select-$url"

    /** Read-state icon of a chapter row (contentDescription is 已读 / 未读). */
    fun chapterState(url: String): String = "chapter-state-$url"

    // --- T26: update summary, library update errors, onboarding, shared empty state -------
    const val UPDATES_SUMMARY = "updates-summary"
    const val UPDATES_SUMMARY_DISMISS = "updates-summary-dismiss"
    const val UPDATES_SUMMARY_VIEW_ERRORS = "updates-summary-view-errors"
    const val UPDATES_ERRORS_ENTRY = "updates-errors-entry"

    const val LIBUPDATE_ERRORS_SCREEN = "libupdate-errors-screen"
    const val LIBUPDATE_ERRORS_LIST = "libupdate-errors-list"
    const val LIBUPDATE_ERRORS_EMPTY = "libupdate-errors-empty"
    const val LIBUPDATE_ERRORS_CLEAR = "libupdate-errors-clear"

    fun libUpdateErrorRow(errorId: Long): String = "libupdate-error-$errorId"

    fun libUpdateErrorDelete(errorId: Long): String = "libupdate-error-delete-$errorId"

    fun libUpdateErrorGroup(label: String): String = "libupdate-error-group-$label"

    const val ONBOARDING_SCREEN = "onboarding-screen"
    const val ONBOARDING_START = "onboarding-start"
    const val ONBOARDING_SKIP = "onboarding-skip"
    const val ONBOARDING_LANGUAGE = "onboarding-language"
    const val ONBOARDING_DATA_DIR = "onboarding-data-dir"
    const val ONBOARDING_OPEN_DATA_DIR = "onboarding-open-data-dir"
    const val ONBOARDING_BACKUP = "onboarding-backup"

    const val SETTINGS_SHOW_ONBOARDING = "settings-show-onboarding"

    // --- T29: extension icons -------------------------------------------------------------
    fun sourceIconImage(id: String): String = "source-icon-image-$id"

    fun sourceIconFallback(id: String): String = "source-icon-fallback-$id"

    // --- T22: extension management --------------------------------------------------------
    const val EXTENSIONS_SCREEN = "extensions-screen"
    const val EXTENSIONS_LIST = "extensions-list"
    const val EXTENSIONS_EMPTY = "extensions-empty"
    const val EXTENSIONS_INSTALL = "extensions-install"
    const val EXTENSIONS_RESULT = "extensions-result"
    const val EXTENSIONS_REFRESH = "extensions-refresh"
    const val EXTENSIONS_UNINSTALL_CONFIRM = "extensions-uninstall-confirm"
    const val EXTENSIONS_UNINSTALL_CANCEL = "extensions-uninstall-cancel"

    fun extensionRow(packageName: String): String = "extension-row-$packageName"

    fun extensionUninstall(packageName: String): String = "extension-uninstall-$packageName"

    // --- T23: extension settings ----------------------------------------------------------
    const val EXTENSION_SETTINGS_SCREEN = "extension-settings-screen"
    const val EXTENSION_SETTINGS_LIST = "extension-settings-list"
    const val EXTENSION_SETTINGS_RESULT = "extension-settings-result"
    const val EXTENSION_SETTINGS_TEXT_DIALOG = "extension-settings-text-dialog"
    const val EXTENSION_SETTINGS_TEXT_FIELD = "extension-settings-text-field"
    const val EXTENSION_SETTINGS_TEXT_SAVE = "extension-settings-text-save"
    const val EXTENSION_SETTINGS_TEXT_CANCEL = "extension-settings-text-cancel"

    fun extensionSettingsButton(packageName: String): String = "extension-settings-$packageName"

    fun extensionPreferenceRow(key: String): String = "extension-pref-$key"

    fun extensionPreferenceEdit(key: String): String = "extension-pref-edit-$key"

    fun extensionPreferenceToggle(key: String): String = "extension-pref-toggle-$key"

    fun extensionPreferenceOption(key: String, value: String): String = "extension-pref-option-$key-$value"

    fun extensionPreferenceMultiOption(key: String, value: String): String =
        "extension-pref-multi-$key-$value"
}

