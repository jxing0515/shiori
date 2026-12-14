package app.shiori.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runSkikoComposeUiTest
import app.shiori.ui.data.DemoCatalogue
import app.shiori.ui.data.DemoLibraryStore
import app.shiori.ui.model.MangaSummary
import app.shiori.ui.model.ShioriBuildInfo
import app.shiori.ui.navigation.ShioriNavigator
import app.shiori.ui.navigation.ShioriRoute
import app.shiori.ui.platform.LocalWindowSizeClass
import app.shiori.ui.platform.WindowSizeClass
import app.shiori.ui.settings.InMemorySettingsStore
import app.shiori.ui.settings.ShioriSettings
import app.shiori.ui.settings.ThemeMode
import app.shiori.ui.theme.ShioriTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T34 — the eight shelf-card switches, each verified by what the card really renders.
 *
 * Every assertion is "element missing when the switch is off / present when it is on" against the
 * unmerged semantics tree, because markers live inside the clickable card. Language and the source
 * icon come from the real `Catalogue.sources()` seam (DemoCatalogue's four sources), and the
 * category/download/local values are the same fields the SQL shelf fills.
 */
@OptIn(ExperimentalTestApi::class)
class T34LibraryBadgesTest {

    private val buildInfo = ShioriBuildInfo(
        version = "1.0.0",
        upstreamBaseCommit = "815e1370eba51eb65cb781f41679e192389a3be0",
        dataDirectory = "C:/Users/test/AppData/Roaming/Shiori",
    )

    /** Chinese source, 3 unread + 2 downloaded + 2 categories + local. */
    private val rich = MangaSummary(
        sourceId = "demo.copy",
        url = "https://demo.test/manga/rich",
        title = "标记测试",
        author = "作者",
        chapterCount = 12,
        unreadCount = 3,
        downloadCount = 2,
        isLocal = true,
        categories = listOf("Action", "Drama"),
        coverSeed = 7,
    )

    /** English source, fully read: must never show 继续阅读 or the unread counter. */
    private val read = MangaSummary(
        sourceId = "demo.mangadex",
        url = "https://demo.test/manga/read",
        title = "已读完",
        author = "作者",
        chapterCount = 8,
        unreadCount = 0,
        downloadCount = 0,
        isLocal = false,
        categories = listOf("Comedy"),
        coverSeed = 8,
    )

    private val entries = listOf(rich, read)

    private val allOff = ShioriSettings(
        onboardingDone = true,
        libraryColumns = 2,
        libraryDownloadBadge = false,
        showUnreadBadges = false,
        libraryLocalBadge = false,
        libraryLanguageBadge = false,
        librarySourceBadge = false,
        libraryContinueReadingButton = false,
        libraryCategoryLabels = false,
    )

    private fun render(
        test: ComposeUiTest,
        store: InMemorySettingsStore,
        tier: WindowSizeClass = WindowSizeClass.EXPANDED,
    ) {
        test.setContent {
            CompositionLocalProvider(LocalWindowSizeClass provides tier) {
                ShioriTheme(themeMode = ThemeMode.LIGHT) {
                    ShioriApp(
                        catalogue = DemoCatalogue(latencyMillis = 0),
                        libraryStore = DemoLibraryStore(entries),
                        buildInfo = buildInfo,
                        navigator = ShioriNavigator(ShioriRoute.Library),
                        settingsStore = store,
                    )
                }
            }
        }
        test.waitUntil(timeoutMillis = 5_000) {
            test.onAllNodesWithTag(ShioriTestTags.manga(rich.url)).fetchSemanticsNodes().isNotEmpty()
        }
        // The source snapshot is loaded asynchronously; language/source markers appear after it.
        test.waitUntil(timeoutMillis = 5_000) {
            test.onAllNodesWithTag(ShioriTestTags.manga(read.url)).fetchSemanticsNodes().isNotEmpty()
        }
        test.waitForIdle()
    }

    private fun runBadgeTest(block: ComposeUiTest.(InMemorySettingsStore) -> Unit) =
        runSkikoComposeUiTest(size = Size(1200f, 900f)) {
            val store = InMemorySettingsStore(allOff)
            render(this, store)
            block(store)
        }

    private fun ComposeUiTest.exists(tag: String): Boolean =
        onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.textExists(text: String): Boolean =
        onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    // --- 1. 已下载的章节数 -------------------------------------------------------------

    @Test
    fun downloadBadgeOnlyAppearsWhenEnabled() = runBadgeTest { store ->
        assertFalse("off: no download badge", exists(ShioriTestTags.libraryDownloadBadge(rich.url)))
        store.setLibraryDownloadBadge(true)
        waitForIdle()
        assertTrue("on: download badge", exists(ShioriTestTags.libraryDownloadBadge(rich.url)))
        // No downloaded chapters → no badge, even with the switch on.
        assertFalse(
            "a manga without downloaded chapters has no badge",
            exists(ShioriTestTags.libraryDownloadBadge(read.url)),
        )
    }

    // --- 2. 未读章节 -------------------------------------------------------------------

    @Test
    fun unreadBadgeOnlyAppearsWhenEnabled() = runBadgeTest { store ->
        assertFalse("off: no unread badge", exists(ShioriTestTags.libraryUnreadBadge(rich.url)))
        store.setShowUnreadBadges(true)
        waitForIdle()
        assertTrue("on: unread badge", exists(ShioriTestTags.libraryUnreadBadge(rich.url)))
        assertFalse(
            "a fully read manga has no unread badge",
            exists(ShioriTestTags.libraryUnreadBadge(read.url)),
        )
    }

    // --- 3. 本地源 ---------------------------------------------------------------------

    @Test
    fun localMarkerOnlyAppearsForLocalMangasWhenEnabled() = runBadgeTest { store ->
        assertFalse("off: no local marker", exists(ShioriTestTags.libraryLocalBadge(rich.url)))
        store.setLibraryLocalBadge(true)
        waitForIdle()
        assertTrue("on: local marker on a local manga", exists(ShioriTestTags.libraryLocalBadge(rich.url)))
        assertFalse(
            "a network manga is not marked local",
            exists(ShioriTestTags.libraryLocalBadge(read.url)),
        )
    }

    // --- 4/5. 语言 与 使用语言图标 -------------------------------------------------------

    @Test
    fun languageIconAndTextFollowTheTwoSwitches() = runBadgeTest { store ->
        assertFalse("off: no language marker", exists(ShioriTestTags.libraryLanguageIcon(rich.url)))
        assertFalse("off: no language text", exists(ShioriTestTags.libraryLanguageText(rich.url)))

        store.setLibraryLanguageBadge(true)
        waitForIdle()
        // Language badge on + use language icon (default true) → icon, not the code.
        assertTrue("icon mode: icon", exists(ShioriTestTags.libraryLanguageIcon(rich.url)))
        assertFalse("icon mode: no text", exists(ShioriTestTags.libraryLanguageText(rich.url)))
        assertTrue(
            "icon mode still describes the language",
            onAllNodesWithContentDescription("语言 zh", useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty(),
        )

        store.setLibraryLanguageIcon(false)
        waitForIdle()
        assertFalse("text mode: no icon", exists(ShioriTestTags.libraryLanguageIcon(rich.url)))
        assertTrue("text mode: code", exists(ShioriTestTags.libraryLanguageText(rich.url)))
        assertTrue("text mode shows zh", textExists("zh"))
    }

    // --- 6. 源图标 ---------------------------------------------------------------------

    @Test
    fun sourceIconOnlyAppearsWhenEnabled() = runBadgeTest { store ->
        val fallbackTag = ShioriTestTags.sourceIconFallback(rich.sourceId)
        assertFalse("off: no source icon", exists(fallbackTag))
        store.setLibrarySourceBadge(true)
        waitForIdle()
        // DemoCatalogue sources carry no host-extracted icon, so the documented fallback renders.
        assertTrue("on: source icon (fallback tile)", exists(fallbackTag))
    }

    // --- 7. 继续阅读按钮 ----------------------------------------------------------------

    @Test
    fun continueReadingButtonNeedsSwitchAndUnreadChapters() = runBadgeTest { store ->
        assertFalse("off: no continue button", exists(ShioriTestTags.libraryContinueReading(rich.url)))
        store.setLibraryContinueReading(true)
        waitForIdle()
        assertTrue("on: continue button for unread manga", exists(ShioriTestTags.libraryContinueReading(rich.url)))
        assertFalse(
            "a fully read manga has nothing to continue",
            exists(ShioriTestTags.libraryContinueReading(read.url)),
        )
    }

    @Test
    fun continueReadingButtonOpensTheReader() = runSkikoComposeUiTest(size = Size(1200f, 900f)) {
        val demo = DemoCatalogue(latencyMillis = 0)
        val manga = runBlocking { demo.popular("demo.copy", 1).items.first() }
        val entry = manga.copy(inLibrary = true, unreadCount = 2, chapterCount = 5)
        val store = InMemorySettingsStore(
            allOff.copy(libraryContinueReadingButton = true, libraryColumns = 2),
        )
        setContent {
            CompositionLocalProvider(LocalWindowSizeClass provides WindowSizeClass.EXPANDED) {
                ShioriTheme(themeMode = ThemeMode.LIGHT) {
                    ShioriApp(
                        catalogue = demo,
                        libraryStore = DemoLibraryStore(listOf(entry)),
                        buildInfo = buildInfo,
                        navigator = ShioriNavigator(ShioriRoute.Library),
                        settingsStore = store,
                    )
                }
            }
        }
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.manga(entry.url)).fetchSemanticsNodes().isNotEmpty()
        }
        waitForIdle()
        onNodeWithTag(ShioriTestTags.libraryContinueReading(entry.url)).performClick()
        waitUntil(timeoutMillis = 10_000) {
            onAllNodesWithTag(ShioriTestTags.READER_SCREEN).fetchSemanticsNodes().isNotEmpty()
        }
    }

    // --- 8. 显示分类标签 ----------------------------------------------------------------

    @Test
    fun categoryLabelsOnlyAppearWhenEnabled() = runBadgeTest { store ->
        assertFalse("off: no category label", exists(ShioriTestTags.libraryCategory(rich.url)))
        store.setLibraryCategoryLabels(true)
        waitForIdle()
        assertTrue("on: category label", exists(ShioriTestTags.libraryCategory(rich.url)))
        assertTrue("category name rendered", textExists("Action · Drama"))
    }

    // --- defaults ------------------------------------------------------------------------

    @Test
    fun defaultsMatchUpstreamScreenshot() = runSkikoComposeUiTest(size = Size(1200f, 900f)) {
        // Production defaults: download=false, unread=true, local=true, language=true,
        // useLangIcon=true, source=true, continue=false, category labels=true.
        val store = InMemorySettingsStore(ShioriSettings(onboardingDone = true, libraryColumns = 2))
        render(this, store)

        assertFalse("下载角标 default off", exists(ShioriTestTags.libraryDownloadBadge(rich.url)))
        assertTrue("未读 default on", exists(ShioriTestTags.libraryUnreadBadge(rich.url)))
        assertTrue("本地 default on", exists(ShioriTestTags.libraryLocalBadge(rich.url)))
        assertTrue("语言 default on", exists(ShioriTestTags.libraryLanguageIcon(rich.url)))
        assertTrue(
            "源图标 default on",
            exists(ShioriTestTags.sourceIconFallback(rich.sourceId)),
        )
        assertFalse("继续阅读 default off", exists(ShioriTestTags.libraryContinueReading(rich.url)))
        assertTrue("分类标签 default on", exists(ShioriTestTags.libraryCategory(rich.url)))
    }

    // --- panel wiring (not just the store) ------------------------------------------------

    @Test
    fun panelCheckboxesDriveTheCard() = runSkikoComposeUiTest(size = Size(1200f, 900f)) {
        val store = InMemorySettingsStore(allOff)
        render(this, store)

        onNodeWithTag(ShioriTestTags.LIBRARY_FILTER_SORT).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.LIBRARY_PANEL).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag(ShioriTestTags.libraryBadgeToggle("download-count")).performClick()
        onNodeWithTag(ShioriTestTags.libraryBadgeToggle("category-labels")).performClick()
        waitForIdle()
        assertTrue(store.settings.value.libraryDownloadBadge)
        assertTrue(store.settings.value.libraryCategoryLabels)
        onNodeWithTag(ShioriTestTags.LIBRARY_PANEL_CLOSE).performClick()
        waitForIdle()

        assertTrue("panel toggle turned the badge on", exists(ShioriTestTags.libraryDownloadBadge(rich.url)))
        assertTrue("panel toggle turned category labels on", exists(ShioriTestTags.libraryCategory(rich.url)))
    }

    // --- Compact degradation --------------------------------------------------------------

    @Test
    fun compactWindowDegradesLanguageAndCategoryLabels() =
        runSkikoComposeUiTest(size = Size(700f, 800f)) {
            // Icon mode is on, but Compact must fall back to the code; categories show only the first.
            val store = InMemorySettingsStore(
                ShioriSettings(onboardingDone = true, libraryColumns = 2),
            )
            render(this, store, tier = WindowSizeClass.COMPACT)

            assertFalse(
                "compact: language icon is not used",
                exists(ShioriTestTags.libraryLanguageIcon(rich.url)),
            )
            assertTrue(
                "compact: language code is shown instead",
                exists(ShioriTestTags.libraryLanguageText(rich.url)),
            )
            assertTrue("compact: local marker shortened to 本", textExists("本"))
            assertTrue(
                "compact: first category shown",
                exists(ShioriTestTags.libraryCategory(rich.url)),
            )
            assertTrue("compact: first category name", textExists("Action"))
            assertFalse("compact: second category dropped", textExists("Drama"))
        }

    @Test
    fun wideWindowKeepsLanguageIconAndAllCategoryLabels() = runSkikoComposeUiTest(size = Size(1400f, 900f)) {
        val store = InMemorySettingsStore(ShioriSettings(onboardingDone = true, libraryColumns = 2))
        render(this, store, tier = WindowSizeClass.EXPANDED)
        assertTrue("wide: icon mode", exists(ShioriTestTags.libraryLanguageIcon(rich.url)))
        assertTrue("wide: both categories", textExists("Action · Drama"))
        assertEquals(1, onAllNodesWithTag(ShioriTestTags.libraryCategory(rich.url), useUnmergedTree = true)
            .fetchSemanticsNodes().size)
    }
}
