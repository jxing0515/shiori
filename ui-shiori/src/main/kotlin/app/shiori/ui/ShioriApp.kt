package app.shiori.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.LibraryBooks
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.NewReleases
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.shiori.ui.data.BackupStore
import app.shiori.ui.data.Catalogue
import app.shiori.ui.data.CategoryStore
import app.shiori.ui.data.Downloads
import app.shiori.ui.data.ExtensionManager
import app.shiori.ui.data.HistoryStore
import app.shiori.ui.data.InMemoryCategoryStore
import app.shiori.ui.data.InMemorySortTagStore
import app.shiori.ui.data.LibraryStore
import app.shiori.ui.data.LibraryUpdateErrorStore
import app.shiori.ui.data.LibraryUpdateRunner
import app.shiori.ui.data.MangaDetailStore
import app.shiori.ui.data.SortTagStore
import app.shiori.ui.data.StatisticsStore
import app.shiori.ui.data.StorageUsageStore
import app.shiori.ui.data.UnavailableStorageUsageStore
import app.shiori.ui.data.UpdatesReportState
import app.shiori.ui.data.UpdatesStore
import app.shiori.ui.model.ShioriBuildInfo
import app.shiori.ui.model.SourceRef
import app.shiori.ui.navigation.ShioriNavigator
import app.shiori.ui.navigation.ShioriRoute
import app.shiori.ui.navigation.TopLevelDestination
import app.shiori.ui.platform.HostCapabilities
import app.shiori.ui.platform.LocalShioriHost
import app.shiori.ui.platform.LocalShioriNotifier
import app.shiori.ui.platform.CoilShioriImages
import app.shiori.ui.platform.LocalShioriImages
import app.shiori.ui.platform.LocalShioriStrings
import app.shiori.ui.platform.LocalShioriSystemAccent
import app.shiori.ui.platform.ShioriImages
import app.shiori.ui.platform.ShioriNotifier
import app.shiori.ui.reader.ChapterPageSource
import app.shiori.ui.reader.InMemoryReaderProgressStore
import app.shiori.ui.reader.LocalShioriImageLoader
import app.shiori.ui.reader.ReaderProgressStore
import app.shiori.ui.reader.ReaderScreen
import app.shiori.ui.screens.AboutScreen
import app.shiori.ui.screens.BatchImportScreen
import app.shiori.ui.screens.DataAndStorageScreen
import app.shiori.ui.screens.settings.AdvancedSettingsScreen
import app.shiori.ui.screens.settings.AppearanceSettingsScreen
import app.shiori.ui.screens.settings.BrowseSettingsScreen
import app.shiori.ui.screens.settings.DownloadSettingsScreen
import app.shiori.ui.screens.settings.ExtensionDiagnosticsScreen
import app.shiori.ui.screens.settings.ExtensionSettingsScreen
import app.shiori.ui.screens.settings.LibrarySettingsScreen
import app.shiori.ui.screens.settings.PrivacySettingsScreen
import app.shiori.ui.screens.settings.ProgressSettingsScreen
import app.shiori.ui.screens.settings.ReaderSettingsScreen
import app.shiori.ui.screens.settings.SettingsScreen
import app.shiori.ui.screens.BrowseScreen
import app.shiori.ui.screens.DownloadQueueScreen
import app.shiori.ui.screens.HistoryScreen
import app.shiori.ui.screens.HistorySelectionState
import app.shiori.ui.screens.LibraryScreen
import app.shiori.ui.screens.LibraryUpdateErrorsScreen
import app.shiori.ui.screens.MangaScreen
import app.shiori.ui.screens.MoreScreen
import app.shiori.ui.screens.SearchScreen
import app.shiori.ui.screens.SourceBrowseScreen
import app.shiori.ui.screens.StatisticsScreen
import app.shiori.ui.screens.UpdatesScreen
import app.shiori.ui.screens.category.CategoryDetailScreen
import app.shiori.ui.screens.category.CategoryListScreen
import app.shiori.ui.screens.category.SortTagScreen
import app.shiori.ui.screens.category.SourceCategoryScreen
import app.shiori.ui.screens.onboarding.OnboardingScreen
import app.shiori.ui.settings.InMemorySettingsStore
import app.shiori.ui.settings.LocalShioriSettings
import app.shiori.ui.settings.LocalShioriSettingsActions
import app.shiori.ui.settings.LocalShioriSettingsStore
import app.shiori.ui.settings.NoOpSettingsActions
import app.shiori.ui.settings.SettingsActions
import app.shiori.ui.settings.SettingsStore
import app.shiori.ui.theme.ShioriTheme
import kotlinx.coroutines.launch
import tachiyomi.presentation.core.components.material.NavigationRail
import tachiyomi.presentation.core.components.material.padding

/**
 * The Shiori desktop application shell.
 *
 * Layout mirrors Komikku's main screen structure: a persistent navigation rail (upstream's
 * bottom navigation bar, desktop-appropriate) plus a screen stack. The rail carries the same
 * five destinations as upstream — 书架 / 更新 / 历史 / 浏览 / 更多 — and About moved under the
 * More shell when the tabs were completed (T10).
 *
 * Dependencies are injected explicitly ([catalogue], [libraryStore], [historyStore],
 * [updatesStore], [updateRunner], [host], [buildInfo]) so integration is a wiring change in
 * `Main.kt`, and tests can drive the real UI headlessly with fakes.
 */
@Composable
fun ShioriApp(
    catalogue: Catalogue,
    libraryStore: LibraryStore,
    buildInfo: ShioriBuildInfo,
    host: HostCapabilities = HostCapabilities.NoOp,
    navigator: ShioriNavigator = remember { ShioriNavigator() },
    readerPages: ChapterPageSource = ChapterPageSource.Empty,
    readerProgress: ReaderProgressStore? = null,
    historyStore: HistoryStore? = null,
    updatesStore: UpdatesStore? = null,
    updateRunner: LibraryUpdateRunner? = null,
    /** T26: persisted library-update failures (upstream `library_update_error`) for the errors page. */
    libraryUpdateErrors: LibraryUpdateErrorStore? = null,
    statisticsStore: StatisticsStore? = null,
    settingsStore: SettingsStore? = null,
    settingsActions: SettingsActions? = null,
    /** T14: category / sort-tag seams (SQL-backed in :desktop, in-memory in previews/tests). */
    categoryStore: CategoryStore? = null,
    sortTagStore: SortTagStore? = null,
    /** T17: download queue seam (real engine in :desktop, no-op in previews/tests). */
    downloads: Downloads = Downloads.Unavailable,
    /** T24: manga detail write side (edits, chapter flags, batch read, removal teardown). */
    detailStore: MangaDetailStore = MangaDetailStore.NoOp,
    /** T22: extension management seam; the desktop host performs it in the out-of-process host. */
    extensions: ExtensionManager = ExtensionManager.Unavailable,
    /** T22: file picker (AWT dialog in :desktop; a stub in tests). */
    pickExtensionFile: () -> String? = { null },
    /**
     * T35: 数据与存储 — real directories + measured size. `null` (previews/tests) keeps the page
     * honest: it renders and says the numbers are unavailable instead of showing fake zeros.
     */
    storageUsage: StorageUsageStore? = null,
    /**
     * T38: 备份与恢复 — the T25 engine behind the UI port. `null` (previews/tests) keeps the page
     * honest: it states that backup is not wired instead of drawing dead buttons.
     */
    backupStore: BackupStore? = null,
) {
    val strings = LocalShioriStrings.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val notifier = remember(snackbarHostState) {
        ShioriNotifier { message ->
            scope.launch { snackbarHostState.showSnackbar(message) }
        }
    }
    val libraryEntries by libraryStore.entries.collectAsState()
    // T34: the shelf's language / source-icon markers read the installed sources through the
    // existing Catalogue seam (one load, shared by every card). A failure just means no markers.
    val librarySources by produceState<Map<String, SourceRef>>(emptyMap(), catalogue) {
        value = runCatching { catalogue.sources() }
            .getOrDefault(emptyList())
            .associateBy { it.id }
    }
    // T14: category screens must render without a database (previews and these UI tests), so a
    // missing seam falls back to the in-memory implementation with the same rules.
    val categories = remember(categoryStore) { categoryStore ?: InMemoryCategoryStore() }
    // T21: the library settings page offers the real category list as the default-category choices.
    val categoryList by categories.categories.collectAsState()
    val sortTags = remember(sortTagStore) { sortTagStore ?: InMemorySortTagStore() }
    // The reader keeps its position/settings through this store; the desktop host injects the
    // SQLDelight-backed one, previews and tests fall back to memory.
    val progressStore = remember(readerProgress) {
        readerProgress ?: InMemoryReaderProgressStore()
    }
    // Hoisted here because the shell owns Esc: "leave multi-select" comes before "leave the tab".
    val historySelection = remember { HistorySelectionState() }
    // T26: the last update check's summary is shell state, so closing it survives a tab switch
    // (a screen-local remember would bring it back on every entry).
    val updatesReport = remember { UpdatesReportState() }
    // T15: settings are one StateFlow; the UI reads the snapshot through a CompositionLocal so
    // theme/library/reader consumers see a change on the next frame.
    val appSettingsStore = remember(settingsStore) { settingsStore ?: InMemorySettingsStore() }
    val appSettings by appSettingsStore.settings.collectAsState()
    val appSettingsActions = settingsActions ?: NoOpSettingsActions
    // T35: 仅限已下载内容 — the switch is persisted in SettingsStore and applied by the *store*,
    // so every consumer of `entries` (the shelf, statistics of the visible shelf) sees the same
    // filtered list. Running this once at startup is what makes the switch survive a restart.
    LaunchedEffect(libraryStore, appSettings.libraryDownloadedOnly) {
        runCatching { libraryStore.setDownloadedOnly(appSettings.libraryDownloadedOnly) }
    }
    // T19: real covers when the desktop host provided its Coil loader (memory + disk cache);
    // previews/tests without a loader keep the deterministic gradient placeholder.
    val hostImageLoader = LocalShioriImageLoader.current
    val coverImages = remember(hostImageLoader) {
        hostImageLoader?.let { CoilShioriImages(it) } ?: ShioriImages.Placeholder
    }

    CompositionLocalProvider(
        LocalShioriHost provides host,
        LocalShioriNotifier provides notifier,
        LocalShioriImages provides coverImages,
        LocalShioriSettings provides appSettings,
        LocalShioriSettingsStore provides appSettingsStore,
        LocalShioriSettingsActions provides appSettingsActions,
    ) {
        ShioriTheme(
            themeMode = appSettings.themeMode,
            preset = appSettings.themePreset,
            customSeedArgb = appSettings.customThemeSeed,
            dynamicSeedArgb = LocalShioriSystemAccent.current,
            amoledDark = appSettings.amoledDark,
        ) {
            if (!appSettings.onboardingDone) {
                // T26: first-run guide. Shown until finished *or* skipped (both persist the flag),
                // and reachable again from 设置 → 高级 → 重新显示引导.
                OnboardingScreen(
                    dataDirectory = buildInfo.dataDirectory,
                    onOpenDataDirectory = {
                        if (buildInfo.dataDirectory.isNotBlank()) {
                            host.openDirectory(buildInfo.dataDirectory)
                        }
                    },
                    onComplete = { appSettingsStore.setOnboardingDone(true) },
                    onSkip = { appSettingsStore.setOnboardingDone(true) },
                )
            } else {
                Scaffold(
                snackbarHost = { SnackbarHost(snackbarHostState) },
                contentWindowInsets = WindowInsets(0),
            ) { contentPadding ->
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                        .onPreviewKeyEvent { event ->
                            if (event.type == KeyEventType.KeyDown && event.key == Key.Escape) {
                                if (navigator.current == ShioriRoute.History && historySelection.selecting) {
                                    historySelection.exit()
                                    true
                                } else {
                                    navigator.pop()
                                }
                            } else {
                                false
                            }
                        },
                ) {
                    // The reader is immersive, like upstream's dedicated ReaderActivity: the app
                    // rail would eat page width and is not part of the reading surface.
                    if (navigator.current !is ShioriRoute.Reader) {
                        ShioriNavigationRail(
                            navigator = navigator,
                            onSelectDestination = { destination ->
                                historySelection.exit()
                                navigator.selectTopLevel(destination)
                            },
                        )
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                    ) {
                        when (val route = navigator.current) {
                            ShioriRoute.Library -> LibraryScreen(
                                entries = libraryEntries,
                                onOpenManga = { manga ->
                                    navigator.push(ShioriRoute.Manga(manga.sourceId, manga.url))
                                },
                                onBrowseClick = {
                                    navigator.selectTopLevel(TopLevelDestination.BROWSE)
                                },
                                onSearchClick = { navigator.push(ShioriRoute.Search(null)) },
                                // T33: 更多 → 刷新书架 re-reads the shelf from its store.
                                onRefreshLibrary = {
                                    scope.launch { runCatching { libraryStore.refresh() } }
                                },
                                // T34: card markers + 继续阅读.
                                sourceInfo = librarySources,
                                onContinueReading = { manga ->
                                    scope.launch {
                                        val details = runCatching {
                                            catalogue.details(manga.sourceId, manga.url)
                                        }.getOrNull()
                                        val next = details?.chapters?.firstOrNull { !it.read }
                                        if (next != null) {
                                            navigator.push(
                                                ShioriRoute.Reader(
                                                    sourceId = manga.sourceId,
                                                    mangaUrl = manga.url,
                                                    chapterUrl = next.url,
                                                ),
                                            )
                                        } else {
                                            notifier.notify(strings.libraryNoNextChapter)
                                        }
                                    }
                                },
                            )

                            ShioriRoute.Updates -> UpdatesScreen(
                                updatesStore = updatesStore,
                                updateRunner = updateRunner,
                                errorStore = libraryUpdateErrors,
                                reportState = updatesReport,
                                onOpenUpdateErrors = { navigator.push(ShioriRoute.LibraryUpdateErrors) },
                                onOpenManga = { entry ->
                                    navigator.push(ShioriRoute.Manga(entry.sourceId, entry.mangaUrl))
                                },
                            )

                            ShioriRoute.LibraryUpdateErrors -> LibraryUpdateErrorsScreen(
                                errorStore = libraryUpdateErrors,
                                onBack = { navigator.pop() },
                                onOpenManga = { sourceId, mangaUrl ->
                                    navigator.push(ShioriRoute.Manga(sourceId, mangaUrl))
                                },
                            )

                            ShioriRoute.History -> HistoryScreen(
                                historyStore = historyStore,
                                selection = historySelection,
                                onOpenManga = { entry ->
                                    navigator.push(ShioriRoute.Manga(entry.sourceId, entry.mangaUrl))
                                },
                            )

                            ShioriRoute.More -> MoreScreen(
                                buildInfo = buildInfo,
                                onOpenAbout = { navigator.push(ShioriRoute.About) },
                                onOpenStatistics = { navigator.push(ShioriRoute.Statistics) },
                                onOpenSettings = { navigator.push(ShioriRoute.Settings) },
                                onOpenDownloads = { navigator.push(ShioriRoute.Downloads) },
                                onOpenCategories = { navigator.push(ShioriRoute.Categories) },
                                // T35: 库更新错误 has a second entry here (the Updates tab keeps
                                // its own); both push the same T26 route.
                                onOpenLibraryUpdateErrors = {
                                    navigator.push(ShioriRoute.LibraryUpdateErrors)
                                },
                                onOpenDataAndStorage = {
                                    navigator.push(ShioriRoute.DataAndStorage)
                                },
                                onOpenBatchImport = {
                                    navigator.push(ShioriRoute.BatchImport)
                                },
                                downloadedOnly = appSettings.libraryDownloadedOnly,
                                onDownloadedOnlyChange = appSettingsStore::setLibraryDownloadedOnly,
                                incognitoMode = appSettings.incognitoMode,
                                onIncognitoModeChange = appSettingsStore::setIncognitoMode,
                            )

                            // T35: 数据与存储 / 批量导入.
                            ShioriRoute.DataAndStorage -> DataAndStorageScreen(
                                onBack = { navigator.pop() },
                                storageStore = storageUsage ?: UnavailableStorageUsageStore,
                                backupStore = backupStore,
                                onBackupImported = {
                                    // A backup import replaced library rows: re-read the shelf so
                                    // the visible library matches the database again.
                                    scope.launch { runCatching { libraryStore.refresh() } }
                                },
                            )

                            ShioriRoute.BatchImport -> BatchImportScreen(
                                onBack = { navigator.pop() },
                            )

                            // T14: 分类管理、分类内漫画、排序标签、按来源分组.
                            ShioriRoute.Categories -> CategoryListScreen(
                                store = categories,
                                onBack = { navigator.pop() },
                                onOpenCategory = { category ->
                                    navigator.push(ShioriRoute.CategoryDetail(category.id, category.name))
                                },
                                onOpenSortTags = { navigator.push(ShioriRoute.SortTags) },
                                onOpenSourceCategories = { navigator.push(ShioriRoute.SourceCategories) },
                            )

                            is ShioriRoute.CategoryDetail -> CategoryDetailScreen(
                                store = categories,
                                categoryId = route.categoryId,
                                categoryName = route.categoryName,
                                onBack = { navigator.pop() },
                                onOpenManga = { sourceId, mangaUrl ->
                                    navigator.push(ShioriRoute.Manga(sourceId.toString(), mangaUrl))
                                },
                            )

                            ShioriRoute.SortTags -> SortTagScreen(
                                store = sortTags,
                                onBack = { navigator.pop() },
                            )

                            ShioriRoute.SourceCategories -> SourceCategoryScreen(
                                catalogue = catalogue,
                                store = categories,
                                onBack = { navigator.pop() },
                                onOpenManga = { sourceId, mangaUrl ->
                                    navigator.push(ShioriRoute.Manga(sourceId.toString(), mangaUrl))
                                },
                            )

                            ShioriRoute.Downloads -> DownloadQueueScreen(
                                downloads = downloads,
                                onBack = { navigator.pop() },
                            )

                            ShioriRoute.Statistics -> StatisticsScreen(
                                statisticsStore = statisticsStore,
                                onBack = { navigator.pop() },
                            )

                            ShioriRoute.Settings -> SettingsScreen(
                                buildInfo = buildInfo,
                                extensions = extensions,
                                pickExtensionFile = pickExtensionFile,
                                storageStore = storageUsage ?: UnavailableStorageUsageStore,
                                backupStore = backupStore,
                                onBackupImported = {
                                    scope.launch { runCatching { libraryStore.refresh() } }
                                },
                                categories = categoryList,
                                onOpenAppearance = { navigator.push(ShioriRoute.SettingsAppearance) },
                                onOpenReader = { navigator.push(ShioriRoute.SettingsReader) },
                                onOpenLibrary = { navigator.push(ShioriRoute.SettingsLibrary) },
                                onOpenDownloads = { navigator.push(ShioriRoute.SettingsDownloads) },
                                onOpenProgress = { navigator.push(ShioriRoute.SettingsProgress) },
                                onOpenBrowse = { navigator.push(ShioriRoute.SettingsBrowse) },
                                onOpenDataAndStorage = { navigator.push(ShioriRoute.DataAndStorage) },
                                onOpenPrivacy = { navigator.push(ShioriRoute.SettingsPrivacy) },
                                onOpenAdvanced = { navigator.push(ShioriRoute.SettingsAdvanced) },
                                onOpenAbout = { navigator.push(ShioriRoute.About) },
                                onOpenExtensionDiagnostics = {
                                    navigator.push(ShioriRoute.SettingsExtensionDiagnostics)
                                },
                                onOpenExtensionSettings = { sourceId, sourceName ->
                                    navigator.push(
                                        ShioriRoute.ExtensionSettings(sourceId, sourceName),
                                    )
                                },
                                onBack = { navigator.pop() },
                            )

                            // T36: the categories the narrow-window settings list pushes.
                            ShioriRoute.SettingsProgress -> ProgressSettingsScreen(
                                onBack = { navigator.pop() },
                            )

                            ShioriRoute.SettingsBrowse -> BrowseSettingsScreen(
                                manager = extensions,
                                pickExtensionFile = pickExtensionFile,
                                onBack = { navigator.pop() },
                                onOpenSettings = { sourceId, sourceName ->
                                    navigator.push(
                                        ShioriRoute.ExtensionSettings(sourceId, sourceName),
                                    )
                                },
                            )

                            is ShioriRoute.ExtensionSettings -> ExtensionSettingsScreen(
                                manager = extensions,
                                sourceId = route.sourceId,
                                sourceName = route.sourceName,
                                onBack = { navigator.pop() },
                            )

                            ShioriRoute.SettingsPrivacy -> PrivacySettingsScreen(
                                onBack = { navigator.pop() },
                            )

                            ShioriRoute.SettingsAppearance -> AppearanceSettingsScreen(
                                onBack = { navigator.pop() },
                            )

                            ShioriRoute.SettingsReader -> ReaderSettingsScreen(
                                onBack = { navigator.pop() },
                            )

                            ShioriRoute.SettingsLibrary -> LibrarySettingsScreen(
                                onBack = { navigator.pop() },
                                categories = categoryList,
                            )

                            ShioriRoute.SettingsDownloads -> DownloadSettingsScreen(
                                onBack = { navigator.pop() },
                            )

                            ShioriRoute.SettingsAdvanced -> AdvancedSettingsScreen(
                                buildInfo = buildInfo,
                                onBack = { navigator.pop() },
                                onOpenExtensionDiagnostics = {
                                    navigator.push(ShioriRoute.SettingsExtensionDiagnostics)
                                },
                            )

                            ShioriRoute.SettingsExtensionDiagnostics -> ExtensionDiagnosticsScreen(
                                catalogue = catalogue,
                                onBack = { navigator.pop() },
                            )

                            ShioriRoute.Browse -> BrowseScreen(
                                catalogue = catalogue,
                                onOpenSource = { source ->
                                    navigator.push(ShioriRoute.SourceBrowse(source.id))
                                },
                                onGlobalSearch = { navigator.push(ShioriRoute.Search(null)) },
                                onOpenDiagnostics = {
                                    navigator.push(ShioriRoute.SettingsExtensionDiagnostics)
                                },
                            )

                            ShioriRoute.About -> AboutScreen(buildInfo = buildInfo)

                            is ShioriRoute.SourceBrowse -> SourceBrowseScreen(
                                catalogue = catalogue,
                                sourceId = route.sourceId,
                                order = route.order,
                                onBack = { navigator.pop() },
                                onOpenManga = { manga ->
                                    navigator.push(ShioriRoute.Manga(manga.sourceId, manga.url))
                                },
                                onSearch = { navigator.push(ShioriRoute.Search(route.sourceId)) },
                                onOrderChange = { order ->
                                    navigator.replaceCurrent(
                                        ShioriRoute.SourceBrowse(route.sourceId, order),
                                    )
                                },
                            )

                            is ShioriRoute.Search -> SearchScreen(
                                catalogue = catalogue,
                                sourceId = route.sourceId,
                                onBack = { navigator.pop() },
                                onOpenManga = { manga ->
                                    navigator.push(ShioriRoute.Manga(manga.sourceId, manga.url))
                                },
                            )

                            is ShioriRoute.Manga -> MangaScreen(
                                catalogue = catalogue,
                                libraryStore = libraryStore,
                                sourceId = route.sourceId,
                                mangaUrl = route.mangaUrl,
                                onBack = { navigator.pop() },
                                downloads = downloads,
                                detailStore = detailStore,
                                onOpenDownloads = { navigator.push(ShioriRoute.Downloads) },
                                onOpenChapter = { details, chapter ->
                                    navigator.push(
                                        ShioriRoute.Reader(
                                            sourceId = details.manga.sourceId,
                                            mangaUrl = details.manga.url,
                                            chapterUrl = chapter.url,
                                        ),
                                    )
                                },
                            )

                            is ShioriRoute.Reader -> ReaderScreen(
                                sourceId = route.sourceId,
                                mangaUrl = route.mangaUrl,
                                chapterUrl = route.chapterUrl,
                                catalogue = catalogue,
                                pageSource = readerPages,
                                progressStore = progressStore,
                                onBack = { navigator.pop() },
                                onSwitchChapter = { nextChapterUrl ->
                                    navigator.replaceCurrent(
                                        route.copy(chapterUrl = nextChapterUrl),
                                    )
                                },
                            )
                        }
                    }
                }
                }
            }
        }
    }
}

@Composable
private fun ShioriNavigationRail(
    navigator: ShioriNavigator,
    onSelectDestination: (TopLevelDestination) -> Unit,
) {
    val strings = LocalShioriStrings.current
    Column(
        modifier = Modifier
            .fillMaxHeight()
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .testTag(ShioriTestTags.NAV_RAIL),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = strings.appName,
            modifier = Modifier.padding(vertical = MaterialTheme.padding.medium),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
        )
        NavigationRail(
            modifier = Modifier.weight(1f),
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            TopLevelDestination.entries.forEach { destination ->
                val label = when (destination) {
                    TopLevelDestination.LIBRARY -> strings.library
                    TopLevelDestination.UPDATES -> strings.updates
                    TopLevelDestination.HISTORY -> strings.history
                    TopLevelDestination.BROWSE -> strings.browse
                    TopLevelDestination.MORE -> strings.more
                }
                val icon = when (destination) {
                    TopLevelDestination.LIBRARY -> Icons.Outlined.LibraryBooks
                    TopLevelDestination.UPDATES -> Icons.Outlined.NewReleases
                    TopLevelDestination.HISTORY -> Icons.Outlined.History
                    TopLevelDestination.BROWSE -> Icons.Outlined.Explore
                    TopLevelDestination.MORE -> Icons.Outlined.MoreHoriz
                }
                NavigationRailItem(
                    selected = navigator.topLevel == destination,
                    onClick = { onSelectDestination(destination) },
                    icon = { Icon(imageVector = icon, contentDescription = null) },
                    label = { Text(label) },
                    modifier = Modifier.testTag(ShioriTestTags.railItem(destination.key)),
                )
            }
            Spacer(modifier = Modifier.height(MaterialTheme.padding.extraSmall))
        }
    }
}

