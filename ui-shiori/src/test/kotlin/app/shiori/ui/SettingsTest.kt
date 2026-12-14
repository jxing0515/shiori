package app.shiori.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.runComposeUiTest
import app.shiori.ui.data.DemoCatalogue
import app.shiori.ui.data.DemoLibraryStore
import app.shiori.ui.model.MangaStatus
import app.shiori.ui.model.MangaSummary
import app.shiori.ui.model.ShioriBuildInfo
import app.shiori.ui.platform.LocalWindowSizeClass
import app.shiori.ui.platform.WindowSizeClass
import app.shiori.ui.reader.ReaderDisplayMode
import app.shiori.ui.settings.InMemorySettingsStore
import app.shiori.ui.settings.SettingsActions
import app.shiori.ui.settings.TapZoneMode
import app.shiori.ui.settings.ThemeMode
import app.shiori.ui.settings.ThemePreset
import app.shiori.ui.theme.ShioriTheme
import app.shiori.ui.platform.HostCapabilities
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T15 / T36 acceptance for the settings UI: navigation, immediate effect through the settings
 * snapshot, and every "real consumer" path that can be exercised without the desktop runtime
 * (persistence, engine concurrency, real repositories and directory opening are covered by
 * `desktop/src/test/.../SettingsWiringTest.kt`).
 *
 * T36: the shell is pinned to the COMPACT tier here — the subject of these tests is the
 * single-column list (a row pushes a page, the back arrow returns). The two-pane EXPANDED layout
 * has its own suite in `T36SettingsTwoPaneTest`.
 */
@OptIn(ExperimentalTestApi::class)
class SettingsTest {

    private val buildInfo = ShioriBuildInfo(
        appName = "Shiori",
        version = "1.0.0",
        upstreamBaseCommit = "815e1370eba51eb65cb781f41679e192389a3be0",
        dataDirectory = "C:/Users/test/AppData/Roaming/Shiori",
    )

    private class RecordingHost : HostCapabilities {
        val opened = mutableListOf<String>()
        val copied = mutableListOf<String>()
        var chooseResult: String? = null
        var lastChooseInitial: String? = null

        override fun openUri(uri: String) = Unit

        override fun openDirectory(path: String) {
            opened += path
        }

        override fun copyToClipboard(text: String) {
            copied += text
        }

        override fun chooseDirectory(initialPath: String?): String? {
            lastChooseInitial = initialPath
            return chooseResult
        }
    }

    private class RecordingActions : SettingsActions {
        override val dataDirectory: String = "/data/Shiori"
        override val logDirectory: String = "/data/Shiori/logs"
        override val downloadDirectory: String = "/data/Shiori/downloads"
        var clearHistoryCalls = 0
        var clearCacheCalls = 0
        var clearedBytes = 2048L

        override suspend fun clearHistory(): Boolean {
            clearHistoryCalls += 1
            return true
        }

        override suspend fun clearCache(): Long {
            clearCacheCalls += 1
            return clearedBytes
        }
    }

    private fun libraryEntry(title: String, unread: Int) = MangaSummary(
        sourceId = "100",
        url = "https://example.test/manga/$title",
        title = title,
        author = "测试作者",
        status = MangaStatus.ONGOING,
        coverSeed = title.hashCode(),
        inLibrary = true,
        unreadCount = unread,
    )

    private fun ComposeUiTest.openSettings() {
        onNodeWithTag(ShioriTestTags.railItem("more")).performClick()
        onNodeWithTag(ShioriTestTags.MORE_SETTINGS_ENTRY).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.SETTINGS_SCREEN).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun ComposeUiTest.backFromScreen(expectedAfter: String) {
        onNodeWithContentDescription("返回").performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(expectedAfter).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun ComposeUiTest.selectOption(optionPrefix: String, optionLabel: String) {
        onNodeWithTag(ShioriTestTags.settingsChoice(optionPrefix)).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.settingsOption(optionPrefix, optionLabel))
                .fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag(ShioriTestTags.settingsOption(optionPrefix, optionLabel)).performClick()
    }

    @Composable
    private fun App(
        store: InMemorySettingsStore,
        host: HostCapabilities = RecordingHost(),
        actions: SettingsActions = RecordingActions(),
        library: DemoLibraryStore = DemoLibraryStore(),
    ) {
        ShioriTheme {
            CompositionLocalProvider(LocalWindowSizeClass provides WindowSizeClass.COMPACT) {
                ShioriApp(
                    catalogue = DemoCatalogue(latencyMillis = 0),
                    libraryStore = library,
                    buildInfo = buildInfo,
                    host = host,
                    settingsStore = store,
                    settingsActions = actions,
                )
            }
        }
    }

    @Test
    fun settingsNavigationReachesEveryGroupAndReturns() = runComposeUiTest {
        setContent { App(InMemorySettingsStore()) }
        openSettings()

        val groups = listOf(
            ShioriTestTags.SETTINGS_ROW_APPEARANCE to ShioriTestTags.SETTINGS_APPEARANCE_SCREEN,
            ShioriTestTags.SETTINGS_ROW_READER to ShioriTestTags.SETTINGS_READER_SCREEN,
            ShioriTestTags.SETTINGS_ROW_LIBRARY to ShioriTestTags.SETTINGS_LIBRARY_SCREEN,
            ShioriTestTags.SETTINGS_ROW_DOWNLOADS to ShioriTestTags.SETTINGS_DOWNLOADS_SCREEN,
            // T36: the four categories upstream has.
            ShioriTestTags.SETTINGS_ROW_PROGRESS to ShioriTestTags.SETTINGS_PROGRESS_SCREEN,
            ShioriTestTags.SETTINGS_ROW_BROWSE to ShioriTestTags.SETTINGS_BROWSE_SCREEN,
            ShioriTestTags.SETTINGS_ROW_DATA_STORAGE to ShioriTestTags.DATA_STORAGE_SCREEN,
            ShioriTestTags.SETTINGS_ROW_PRIVACY to ShioriTestTags.SETTINGS_PRIVACY_SCREEN,
            ShioriTestTags.SETTINGS_ROW_ADVANCED to ShioriTestTags.SETTINGS_ADVANCED_SCREEN,
        )
        groups.forEach { (rowTag, screenTag) ->
            onNodeWithTag(rowTag).performScrollTo().performClick()
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithTag(screenTag).fetchSemanticsNodes().isNotEmpty()
            }
            backFromScreen(ShioriTestTags.SETTINGS_SCREEN)
        }

        onNodeWithTag(ShioriTestTags.SETTINGS_ROW_ABOUT).performScrollTo().performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.ABOUT_SCREEN).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun everyCategoryRowHasIconTitleAndSubtitle() = runComposeUiTest {
        setContent { App(InMemorySettingsStore()) }
        openSettings()

        // Seven T15 groups plus the four T36 additions — each is an icon + title + grey subtitle.
        val expected = mapOf(
            "appearance" to "主题、主题预设、纯黑模式、漫画信息",
            "library" to "网格列数、未读角标、默认分类",
            "reader" to "默认阅读模式、方向、缩放上限、点击翻页区域",
            "downloads" to "下载目录、并发数",
            "progress" to "阅读进度同步、本地备份",
            "browse" to "扩展源、全局搜索",
            "data-and-storage" to "目录、磁盘占用、备份",
            "privacy" to "应用锁、无痕模式",
            "advanced" to "数据/日志目录、清空历史与缓存、版本信息",
            "about" to "版本、上游基准、组件来源",
        )
        expected.forEach { (key, subtitle) ->
            onNodeWithTag(ShioriTestTags.settingsCategoryIcon(key), useUnmergedTree = true)
                .assertExists()
            assertTrue(
                "missing subtitle for $key",
                onAllNodesWithText(subtitle, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty(),
            )
        }
    }

    @Test
    fun progressPageExplainsInsteadOfOfferingSwitches() = runComposeUiTest {
        setContent { App(InMemorySettingsStore()) }
        openSettings()
        onNodeWithTag(ShioriTestTags.SETTINGS_ROW_PROGRESS).performScrollTo().performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.SETTINGS_PROGRESS_SCREEN).fetchSemanticsNodes().isNotEmpty()
        }

        assertTrue(
            "the progress page must explain why sync is missing",
            onAllNodesWithText("不是同步", substring = true).fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue(
            "no toggle may exist on the progress page",
            onAllNodes(androidx.compose.ui.test.isToggleable()).fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun privacyPageHasNoFakeLockAndARealIncognitoSwitch() = runComposeUiTest {
        val store = InMemorySettingsStore()
        setContent { App(store) }
        openSettings()
        onNodeWithTag(ShioriTestTags.SETTINGS_ROW_PRIVACY).performScrollTo().performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.SETTINGS_PRIVACY_SCREEN).fetchSemanticsNodes().isNotEmpty()
        }

        // 应用锁 is a stated limitation row, not a switch / not clickable.
        onNodeWithTag(ShioriTestTags.SETTINGS_PRIVACY_APP_LOCK).assertExists()
        onNodeWithTag(ShioriTestTags.SETTINGS_PRIVACY_APP_LOCK).assertHasNoClickAction()
        assertTrue(
            "the app-lock row must not be a toggle",
            onAllNodesWithTag(ShioriTestTags.SETTINGS_PRIVACY_APP_LOCK)
                .fetchSemanticsNodes()
                .none { node -> node.config.contains(androidx.compose.ui.semantics.SemanticsProperties.ToggleableState) },
        )

        // 无痕模式 is the real switch (same preference the reader checks before every write).
        onNodeWithTag(ShioriTestTags.SETTINGS_PRIVACY_INCOGNITO_SWITCH).assertIsOff()
        onNodeWithTag(ShioriTestTags.SETTINGS_PRIVACY_INCOGNITO_SWITCH).performClick()
        assertTrue(store.settings.value.incognitoMode)
        onNodeWithTag(ShioriTestTags.SETTINGS_PRIVACY_INCOGNITO_SWITCH).assertIsOn()
    }

    @Test
    fun browseCategoryCarriesTheGlobalSearchConcurrency() = runComposeUiTest {
        val store = InMemorySettingsStore()
        setContent { App(store) }
        openSettings()
        onNodeWithTag(ShioriTestTags.SETTINGS_ROW_BROWSE).performScrollTo().performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.SETTINGS_BROWSE_SCREEN).fetchSemanticsNodes().isNotEmpty()
        }

        // The T22 extension page is embedded here (its own tag proves it is the same content).
        onNodeWithTag(ShioriTestTags.EXTENSIONS_SCREEN).assertExists()

        selectOption("search-concurrency", "6")
        assertEquals(6, store.settings.value.searchConcurrency)
        assertTrue(store.searchConcurrencyChanges.contains(6))
    }

    @Test
    fun dataAndStorageReachableFromSettingsAndExplainsBackup() = runComposeUiTest {
        setContent { App(InMemorySettingsStore()) }
        openSettings()
        onNodeWithTag(ShioriTestTags.SETTINGS_ROW_DATA_STORAGE).performScrollTo().performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.DATA_STORAGE_SCREEN).fetchSemanticsNodes().isNotEmpty()
        }
        // The T35 page is reused: no fake 0 B numbers, and the backup placeholder is a note.
        assertTrue(
            onAllNodesWithText("备份", substring = true).fetchSemanticsNodes().isNotEmpty(),
        )
    }

    @Test
    fun appearanceChangesAreStoredImmediately() = runComposeUiTest {
        val store = InMemorySettingsStore()
        setContent { App(store) }
        openSettings()
        onNodeWithTag(ShioriTestTags.SETTINGS_ROW_APPEARANCE).performClick()

        // T37: 主题 is a segmented control now (one segment per mode), not an expandable radio list.
        onNodeWithTag(ShioriTestTags.settingsSegment("theme", ThemeMode.DARK.key)).performClick()
        assertEquals(ThemeMode.DARK, store.settings.value.themeMode)

        // T37: a theme preset card applies the whole palette through the same store.
        onNodeWithTag(ShioriTestTags.settingsThemePreset(ThemePreset.DYNAMIC.key)).performClick()
        assertEquals(ThemePreset.DYNAMIC, store.settings.value.themePreset)
        assertEquals(listOf(ThemePreset.DYNAMIC), store.themePresetChanges)

        // Language is a stated limitation, not a dead control.
        onNodeWithTag(ShioriTestTags.SETTINGS_LANGUAGE_ROW).performScrollTo().assertIsDisplayed()
        assertTrue(onAllNodesWithText("i18n", substring = true).fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun librarySettingsDriveBadgesImmediately() = runComposeUiTest {
        val store = InMemorySettingsStore()
        val library = DemoLibraryStore(listOf(libraryEntry("测试作品", unread = 3)))
        setContent { App(store, library = library) }

        openSettings()
        onNodeWithTag(ShioriTestTags.SETTINGS_ROW_LIBRARY).performClick()

        selectOption("library-columns", "3 列")
        assertEquals(3, store.settings.value.libraryColumns)

        onNodeWithTag(ShioriTestTags.SETTINGS_UNREAD_BADGES_SWITCH).assertIsOn()
        onNodeWithTag(ShioriTestTags.SETTINGS_UNREAD_BADGES_SWITCH).performClick()
        assertTrue(!store.settings.value.showUnreadBadges)
        onNodeWithTag(ShioriTestTags.SETTINGS_UNREAD_BADGES_SWITCH).assertIsOff()

        // The badge disappears on the next frame (the library reads the same snapshot).
        onNodeWithTag(ShioriTestTags.railItem("library")).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(
                ShioriTestTags.libraryUnreadBadge("https://example.test/manga/测试作品"),
                useUnmergedTree = true,
            ).fetchSemanticsNodes().isEmpty()
        }

        // Turning it back on restores it — proof the consumer is the live settings value.
        store.setShowUnreadBadges(true)
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(
                ShioriTestTags.libraryUnreadBadge("https://example.test/manga/测试作品"),
                useUnmergedTree = true,
            ).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun readerDefaultsAreStored() = runComposeUiTest {
        val store = InMemorySettingsStore()
        setContent { App(store) }
        openSettings()
        onNodeWithTag(ShioriTestTags.SETTINGS_ROW_READER).performClick()

        selectOption("reader-mode", "长条")
        assertEquals(ReaderDisplayMode.WEBTOON, store.settings.value.readerMode)

        selectOption("reader-mode", "从右到左")
        assertEquals(ReaderDisplayMode.RIGHT_TO_LEFT, store.settings.value.readerMode)

        selectOption("reader-zoom", "6x")
        assertEquals(6f, store.settings.value.readerMaxZoom)

        selectOption("reader-tap-zone", "禁用点击翻页（仅键盘/HUD）")
        assertEquals(TapZoneMode.DISABLED, store.settings.value.tapZoneMode)
    }

    @Test
    fun downloadSettingsApplyConcurrencyAndDirectory() = runComposeUiTest {
        val store = InMemorySettingsStore()
        val host = RecordingHost().apply { chooseResult = "/tmp/shiori-downloads" }
        setContent { App(store, host = host) }
        openSettings()
        onNodeWithTag(ShioriTestTags.SETTINGS_ROW_DOWNLOADS).performClick()

        selectOption("download-concurrency", "6")
        assertEquals(6, store.settings.value.downloadConcurrency)
        assertTrue(store.concurrencyChanges.contains(6))

        onNodeWithTag(ShioriTestTags.SETTINGS_CHANGE_DOWNLOAD_DIR).performClick()
        waitUntil(timeoutMillis = 5_000) { store.settings.value.downloadDirectory == "/tmp/shiori-downloads" }
        assertEquals("/data/Shiori/downloads", host.lastChooseInitial)

        onNodeWithTag(ShioriTestTags.SETTINGS_OPEN_DOWNLOAD_DIR).performClick()
        assertTrue(host.opened.contains("/tmp/shiori-downloads"))
    }

    @Test
    fun advancedOpensRealDirectoriesAndRunsMaintenance() = runComposeUiTest {
        val host = RecordingHost()
        val actions = RecordingActions()
        setContent { App(InMemorySettingsStore(), host = host, actions = actions) }
        openSettings()
        onNodeWithTag(ShioriTestTags.SETTINGS_ROW_ADVANCED).performClick()

        onNodeWithTag(ShioriTestTags.SETTINGS_OPEN_DATA_DIR).performClick()
        assertTrue(host.opened.contains(actions.dataDirectory))
        onNodeWithTag(ShioriTestTags.SETTINGS_OPEN_LOG_DIR).performClick()
        assertTrue(host.opened.contains(actions.logDirectory))

        onNodeWithTag(ShioriTestTags.SETTINGS_UPSTREAM_ROW).performClick()
        assertTrue(host.copied.contains(buildInfo.upstreamBaseCommit))

        onNodeWithTag(ShioriTestTags.SETTINGS_CLEAR_HISTORY).performClick()
        waitUntil(timeoutMillis = 5_000) { actions.clearHistoryCalls == 1 }

        onNodeWithTag(ShioriTestTags.SETTINGS_CLEAR_CACHE).performClick()
        waitUntil(timeoutMillis = 5_000) { actions.clearCacheCalls == 1 }
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithText("已清理", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
    }
}
