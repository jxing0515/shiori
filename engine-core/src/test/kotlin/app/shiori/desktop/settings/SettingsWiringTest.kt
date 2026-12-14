package app.shiori.desktop.settings

import app.shiori.desktop.e2e.FakeSourceHost
import app.shiori.desktop.reader.ReaderDataBridge
import app.shiori.desktop.reader.toChapter
import app.shiori.desktop.reader.toManga
import app.shiori.ui.model.ChapterItem
import app.shiori.ui.model.LibraryDisplayMode
import app.shiori.ui.model.LibrarySort
import app.shiori.ui.model.LibrarySortType
import app.shiori.ui.model.MangaSummary
import app.shiori.ui.reader.ReadingDirection
import app.shiori.ui.reader.ReadingMode
import app.shiori.ui.reader.ReaderDisplayMode
import app.shiori.ui.reader.ReaderPageLayout
import app.shiori.ui.settings.ThemePreset
import app.shiori.ui.settings.SettingsKeys
import app.shiori.ui.settings.TapZoneMode
import app.shiori.ui.settings.ThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.core.common.preference.JvmPreferenceStore
import tachiyomi.data.ShioriDataLayer
import tachiyomi.domain.history.model.HistoryUpdate
import java.io.File
import java.util.Date

/**
 * T15 acceptance for the desktop side: preferences persist, the download engine really receives
 * `setConcurrency`, the reader really reads the settings values, and the advanced actions touch
 * the real repositories/cache directory.
 */
class SettingsWiringTest {

    private fun openData(dir: File): ShioriDataLayer =
        ShioriDataLayer.open(dir).also { it.registerInjekt() }

    @Test
    fun settingsPersistAcrossStoreInstances(@TempDir dir: File) {
        val prefsFile = File(dir, "config/preferences.json")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val store = DesktopSettingsStore(JvmPreferenceStore(prefsFile), null, scope)
            store.setThemeMode(ThemeMode.DARK)
            // T37: theme preset + custom seed + pure black + panorama cover persist like the rest.
            store.setThemePreset(ThemePreset.LAVENDER)
            store.setCustomThemeSeed(0xFFFF8800L)
            store.setAmoledDark(true)
            store.setPanoramaCovers(true)
            store.setReaderMode(ReaderDisplayMode.WEBTOON)
            store.setReaderPageLayout(ReaderPageLayout.DOUBLE_PAGES)
            store.setReaderDualPageSplit(true)
            store.setReaderDualPageInvert(true)
            store.setReaderMaxZoom(6f)
            store.setTapZoneMode(TapZoneMode.DISABLED)
            store.setLibraryColumns(4)
            // T33: the library panel's sort/display settings go through the same store.
            store.setLibraryDisplayMode(LibraryDisplayMode.COMFORTABLE_GRID_PANORAMA)
            store.setLibrarySort(LibrarySort(LibrarySortType.LAST_UPDATE, ascending = false))
            // T34: every shelf-card marker switch is persisted through the same store.
            store.setLibraryDownloadBadge(true)
            store.setShowUnreadBadges(false)
            store.setLibraryLocalBadge(false)
            store.setLibraryLanguageBadge(false)
            store.setLibraryLanguageIcon(false)
            store.setLibrarySourceBadge(false)
            store.setLibraryContinueReading(true)
            store.setLibraryCategoryLabels(false)
            store.setDownloadConcurrency(6)
            store.setDownloadDirectory("/custom/downloads")
            // T36: 浏览 → 全局搜索并发数 is persisted like every other setting.
            store.setSearchConcurrency(5)

            assertTrue(prefsFile.isFile, "preferences.json must be written")
            val raw = prefsFile.readText()
            listOf(
                SettingsKeys.THEME_MODE,
                SettingsKeys.THEME_PRESET,
                SettingsKeys.THEME_CUSTOM_SEED,
                SettingsKeys.THEME_AMOLED,
                SettingsKeys.PANORAMA_COVER,
                SettingsKeys.READER_MODE,
                SettingsKeys.READER_PAGE_LAYOUT,
                SettingsKeys.READER_DUAL_PAGE_SPLIT,
                SettingsKeys.READER_DUAL_PAGE_INVERT,
                SettingsKeys.READER_MAX_ZOOM,
                SettingsKeys.READER_TAP_ZONE,
                SettingsKeys.LIBRARY_COLUMNS,
                SettingsKeys.LIBRARY_DISPLAY_MODE,
                SettingsKeys.LIBRARY_SORT_MODE,
                SettingsKeys.LIBRARY_UNREAD_BADGES,
                SettingsKeys.LIBRARY_DOWNLOAD_BADGE,
                SettingsKeys.LIBRARY_LOCAL_BADGE,
                SettingsKeys.LIBRARY_LANGUAGE_BADGE,
                SettingsKeys.LIBRARY_LANGUAGE_ICON,
                SettingsKeys.LIBRARY_SOURCE_BADGE,
                SettingsKeys.LIBRARY_CONTINUE_READING,
                SettingsKeys.LIBRARY_CATEGORY_LABELS,
                SettingsKeys.DOWNLOAD_CONCURRENCY,
                SettingsKeys.DOWNLOAD_DIRECTORY,
                SettingsKeys.SEARCH_CONCURRENCY,
            ).forEach { key -> assertTrue(raw.contains(key), "missing key $key in $raw") }

            // A new store over the same file is what a restart looks like.
            val reloaded = DesktopSettingsStore(JvmPreferenceStore(prefsFile), null, scope)
            val settings = reloaded.settings.value
            assertEquals(ThemeMode.DARK, settings.themeMode)
            assertEquals(ThemePreset.LAVENDER, settings.themePreset)
            assertEquals(0xFFFF8800L, settings.customThemeSeed)
            assertEquals(true, settings.amoledDark)
            assertEquals(true, settings.panoramaCovers)
            assertEquals(ReaderDisplayMode.WEBTOON, settings.readerMode)
            assertEquals(ReaderPageLayout.DOUBLE_PAGES, settings.readerPageLayout)
            assertEquals(true, settings.readerDualPageSplit)
            assertEquals(true, settings.readerDualPageInvert)
            assertEquals(6f, settings.readerMaxZoom, 0.001f)
            assertEquals(TapZoneMode.DISABLED, settings.tapZoneMode)
            assertEquals(4, settings.libraryColumns)
            assertEquals(LibraryDisplayMode.COMFORTABLE_GRID_PANORAMA, settings.libraryDisplayMode)
            assertEquals(LibrarySort(LibrarySortType.LAST_UPDATE, false), settings.librarySort)
            assertEquals(false, settings.showUnreadBadges)
            // T34: all eight marker switches survive a restart with the exact values written.
            assertEquals(true, settings.libraryDownloadBadge)
            assertEquals(false, settings.libraryLocalBadge)
            assertEquals(false, settings.libraryLanguageBadge)
            assertEquals(false, settings.libraryLanguageIcon)
            assertEquals(false, settings.librarySourceBadge)
            assertEquals(true, settings.libraryContinueReadingButton)
            assertEquals(false, settings.libraryCategoryLabels)
            assertEquals(6, settings.downloadConcurrency)
            assertEquals("/custom/downloads", settings.downloadDirectory)
            assertEquals(5, settings.searchConcurrency)
        } finally {
            runCatching { scope.cancel() }
        }
    }

    @Test
    fun downloadConcurrencyReallyCallsEngineSetConcurrency(@TempDir dir: File) {
        val data = openData(dir)
        val host = FakeSourceHost()
        val engine = data.downloadEngine(
            host = host,
            downloadsRoot = File(dir, "downloads"),
            concurrency = 3,
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            assertEquals(3, engine.snapshot.value.concurrency)
            val prefs = JvmPreferenceStore(File(dir, "config/preferences.json"))
            val store = DesktopSettingsStore(prefs, engine, scope)

            store.setDownloadConcurrency(6)

            runBlocking {
                withTimeout(5_000) {
                    while (engine.snapshot.value.concurrency != 6) delay(20)
                }
            }
            assertEquals(6, engine.snapshot.value.concurrency)
            assertEquals(6, prefs.getInt(SettingsKeys.DOWNLOAD_CONCURRENCY, 3).get())
        } finally {
            runCatching { scope.cancel() }
            runCatching { engine.close() }
            runCatching { host.close() }
            data.close()
        }
    }

    @Test
    fun readerBridgeReadsTheSettingsValues(@TempDir dir: File) {
        val data = openData(dir)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val prefs = JvmPreferenceStore(File(dir, "config/preferences.json"))
            val store = DesktopSettingsStore(prefs, null, scope)
            store.setReaderMode(ReaderDisplayMode.WEBTOON)
            store.setReaderMaxZoom(3f)
            store.setTapZoneMode(TapZoneMode.HALVES)

            val bridge = ReaderDataBridge(data, sourceKey = { it.toLongOrNull() ?: 0L })
            val loaded = runBlocking { bridge.loadSettings() }
            // T79: the six-mode preference maps onto the legacy two-viewer pair.
            assertEquals(ReadingMode.CONTINUOUS, loaded.mode)
            assertEquals(ReadingDirection.LEFT_TO_RIGHT, loaded.direction)
            assertEquals(3f, loaded.maxZoom, 0.001f)
            assertEquals(TapZoneMode.HALVES, loaded.tapZone)

            // The reader itself writes the same keys; a fresh store must see the new values.
            // Saving the legacy pair (single page, LTR) writes `LEFT_TO_RIGHT` back.
            runBlocking {
                bridge.saveSettings(
                    loaded.copy(
                        mode = ReadingMode.SINGLE_PAGE,
                        zoom = 2.5f,
                        maxZoom = 3f,
                        tapZone = TapZoneMode.THIRDS,
                    ),
                )
            }
            val reloaded = DesktopSettingsStore(
                JvmPreferenceStore(File(dir, "config/preferences.json")),
                null,
                scope,
            )
            assertEquals(ReaderDisplayMode.LEFT_TO_RIGHT, reloaded.settings.value.readerMode)
            assertEquals(TapZoneMode.THIRDS, reloaded.settings.value.tapZoneMode)
            assertEquals(3f, reloaded.settings.value.readerMaxZoom, 0.001f)
        } finally {
            runCatching { scope.cancel() }
            data.close()
        }
    }

    @Test
    fun advancedActionsClearHistoryAndCache(@TempDir dir: File) {
        val data = openData(dir)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val manga = runBlocking {
                data.mangaRepository.insertNetworkManga(
                    listOf(
                        MangaSummary(
                            sourceId = "100",
                            url = "https://example.test/settings",
                            title = "设置测试",
                            coverSeed = 1,
                        ).toManga(100L).copy(favorite = true, dateAdded = 1L),
                    ),
                    updateInfo = false,
                ).single()
            }
            val chapters = runBlocking {
                data.chapterRepository.addAll(
                    listOf(
                        ChapterItem(
                            url = "${manga.url}/chapter/0",
                            name = "第 1 话",
                            chapterNumber = 1f,
                            uploadedAt = 1_000L,
                            read = true,
                            pageCount = 5,
                        ).toChapter(manga.id, 0L),
                    ),
                )
            }
            runBlocking {
                data.historyRepository.upsertHistory(
                    HistoryUpdate(chapters.single().id, Date(1_000_000L), 1),
                )
            }
            val historyStore = app.shiori.desktop.data.SqlHistoryStore(data, scope)
            runBlocking { historyStore.refresh() }
            assertEquals(1, historyStore.entries.value.size)

            val cacheDir = File(dir, "cache/images").apply { mkdirs() }
            File(cacheDir, "page-1.jpg").writeBytes(ByteArray(2048))
            val downloadsDir = File(dir, "downloads").apply { mkdirs() }

            val actions = DesktopSettingsActions(
                data = data,
                historyStore = historyStore,
                dataDir = dir,
                cacheDir = File(dir, "cache"),
                downloadsDir = downloadsDir,
            )

            assertTrue(actions.dataDirectory.endsWith(dir.name))
            assertEquals(File(dir, "logs").absolutePath, actions.logDirectory)
            assertEquals(downloadsDir.absolutePath, actions.downloadDirectory)

            assertTrue(runBlocking { actions.clearHistory() })
            assertTrue(historyStore.entries.value.isEmpty(), "history tab reloads after clearing")

            val freed = runBlocking { actions.clearCache() }
            assertTrue(freed >= 2048L, "cache bytes reported, got $freed")
            assertTrue(cacheDir.listFiles().isNullOrEmpty(), "cache directory is empty")
        } finally {
            runCatching { scope.cancel() }
            data.close()
        }
    }

    @Test
    fun bootstrapResolvesDownloadDirectoryAndClampsConcurrency(@TempDir dir: File) {
        val prefs = JvmPreferenceStore(File(dir, "preferences.json"))
        val defaultDir = File(dir, "default-downloads")
        assertEquals(defaultDir, SettingsBootstrap.downloadsDir(prefs, defaultDir))

        prefs.getString(SettingsKeys.DOWNLOAD_DIRECTORY, "").set("/custom/dl")
        assertEquals(File("/custom/dl"), SettingsBootstrap.downloadsDir(prefs, defaultDir))

        prefs.getInt(SettingsKeys.DOWNLOAD_CONCURRENCY, 3).set(99)
        assertEquals(SettingsKeys.MAX_CONCURRENCY, SettingsBootstrap.downloadConcurrency(prefs))

        prefs.getInt(SettingsKeys.DOWNLOAD_CONCURRENCY, 3).set(0)
        assertEquals(SettingsKeys.MIN_CONCURRENCY, SettingsBootstrap.downloadConcurrency(prefs))
    }
}
