package app.shiori.desktop.e2e

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.input.key.Key
import app.shiori.desktop.data.SqlLibraryStore
import app.shiori.desktop.reader.ProgressAwareCatalogue
import app.shiori.desktop.reader.ReaderDataBridge
import app.shiori.desktop.reader.ShioriImageLoaders
import app.shiori.desktop.source.ExtensionCatalogue
import app.shiori.desktop.source.ExtensionChapterPageSource
import app.shiori.desktop.source.SourceKeys
import app.shiori.ui.ShioriApp
import app.shiori.ui.ShioriTestTags
import app.shiori.ui.model.ShioriBuildInfo
import app.shiori.ui.reader.LocalShioriImageLoader
import app.shiori.ui.reader.ReaderProgress
import app.shiori.ui.theme.ShioriTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import tachiyomi.data.ShioriDataLayer
import java.io.File

/**
 * T6 offline end-to-end test (JUnit4 because Compose Multiplatform's desktop harness uses it).
 *
 * Everything is the production wiring except the extension host, which is replaced by
 * [FakeSourceHost] so the test is deterministic and network-free:
 *
 *   real Compose screens -> ExtensionCatalogue -> ProgressAwareCatalogue -> ReaderDataBridge
 *   -> SqlLibraryStore -> ShioriDataLayer (SQLDelight/JDBC) -> a real SQLite file on disk
 *
 * Covered:
 *  - browse lists the source and shows one summary status line; 查看详情 opens 扩展诊断 with the
 *    host's full failure reason (T30: the raw stack text no longer lives on the browse page);
 *  - source -> search -> result -> detail -> chapter list;
 *  - the reader opens a chapter through [ExtensionChapterPageSource] and pages forward;
 *  - the reading position is written to the database when leaving the reader;
 *  - adding to the library writes `favorite` into the same database;
 *  - closing the data layer and reopening the same database (the "restart") keeps both the
 *    shelf entry and the reading position;
 *  - after the restart the real UI shows the shelf entry and the detail screen offers
 *    "继续阅读" — i.e. the position is not merely stored, it is read back by the screens.
 */
@OptIn(ExperimentalTestApi::class)
class AppE2ETest {

    @get:Rule
    val temp = TemporaryFolder()

    private val buildInfo = ShioriBuildInfo(
        appName = "Shiori",
        version = "1.0.0",
        upstreamBaseCommit = "815e1370eba51eb65cb781f41679e192389a3be0",
        dataDirectory = "build/e2e-test-profile",
    )

    private class Wiring(
        val dir: File,
        val data: ShioriDataLayer,
        val host: FakeSourceHost,
        val bridge: ReaderDataBridge,
        val catalogue: ProgressAwareCatalogue,
        val library: SqlLibraryStore,
        val pageSource: ExtensionChapterPageSource,
        val scope: CoroutineScope,
    ) : AutoCloseable {
        override fun close() {
            runCatching { scope.cancel() }
            runCatching { data.close() }
            runCatching { host.close() }
        }
    }

    private fun wiring(dir: File): Wiring {
        val data = ShioriDataLayer.open(dir)
        data.registerInjekt()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val host = FakeSourceHost()
        val bridge = ReaderDataBridge(data, sourceKey = SourceKeys.resolver())
        val catalogue = ProgressAwareCatalogue(
            ExtensionCatalogue(host, extensionListStatus = "扩展目录：memory（测试）"),
            bridge,
        )
        return Wiring(
            dir = dir,
            data = data,
            host = host,
            bridge = bridge,
            catalogue = catalogue,
            library = SqlLibraryStore(data, scope),
            pageSource = ExtensionChapterPageSource(host),
            scope = scope,
        )
    }

    // ---------------------------------------------------------------------------------------
    // 1. Full chain through the real UI
    // ---------------------------------------------------------------------------------------
    @Test
    fun fullChainBrowseSearchReadAddToLibraryAndSurviveRestart() = runComposeUiTest {
        val dir = temp.newFolder("profile")
        var wiring = wiring(dir)
        val host = wiring.host

        val loader = ShioriImageLoaders.build(
            cacheDir = File(dir, "cache/images"),
            hostDownload = { sourceId, pageUrl -> host.fetchImage(sourceId, pageUrl).bytes },
        )
        try {
            setContent {
                CompositionLocalProvider(LocalShioriImageLoader provides loader) {
                    ShioriTheme {
                        ShioriApp(
                            catalogue = wiring.catalogue,
                            libraryStore = wiring.library,
                            buildInfo = buildInfo,
                            readerPages = wiring.pageSource,
                            readerProgress = wiring.bridge,
                        )
                    }
                }
            }

            // --- browse -------------------------------------------------------------------
            onNodeWithTag(ShioriTestTags.railItem("browse")).performClick()
            waitUntil(timeoutMillis = 10_000) {
                onAllNodesWithTag(ShioriTestTags.source(host.sourceId)).fetchSemanticsNodes().isNotEmpty()
            }
            // Source status must be visible, but only as one summary line: the raw exception text,
            // duplicate file names and the (long gone) "filters not forwarded" note are
            // diagnostics and live in 设置 → 高级 → 扩展诊断 (T30).
            waitUntil(timeoutMillis = 10_000) {
                onAllNodesWithTag(ShioriTestTags.SOURCE_STATUS_SUMMARY)
                    .fetchSemanticsNodes().isNotEmpty()
            }
            assertTrue(
                "failed extensions must be summarized, not silently hidden",
                onAllNodesWithText("1 个扩展不可用", substring = true).fetchSemanticsNodes().isNotEmpty(),
            )
            assertTrue(
                "the outdated 'filters not forwarded' claim must be gone",
                onAllNodesWithText("筛选器暂未转发", substring = true).fetchSemanticsNodes().isEmpty(),
            )
            assertTrue(
                "raw exception text must not be printed on the browse screen",
                onAllNodesWithText("NoSuchMethodException", substring = true).fetchSemanticsNodes().isEmpty(),
            )

            // --- enter source, search -----------------------------------------------------
            onNodeWithTag(ShioriTestTags.source(host.sourceId)).performClick()
            waitUntil(timeoutMillis = 10_000) {
                onAllNodesWithText(host.mangaTitle).fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithContentDescription("搜索").performClick()
            waitUntil(timeoutMillis = 10_000) {
                onAllNodesWithTag(ShioriTestTags.SEARCH_FIELD).fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithTag(ShioriTestTags.SEARCH_FIELD).performTextInput("测试")
            onNodeWithTag(ShioriTestTags.SEARCH_FIELD).performKeyInput { pressKey(Key.Enter) }
            waitUntil(timeoutMillis = 10_000) {
                onAllNodesWithTag(ShioriTestTags.SEARCH_RESULTS).fetchSemanticsNodes().isNotEmpty()
            }

            // --- open detail, chapter list -----------------------------------------------
            onNodeWithText(host.mangaTitle).performClick()
            awaitMangaContent()
            onNodeWithTag(ShioriTestTags.MANGA_CONTENT).performScrollToNode(
                hasTestTag(ShioriTestTags.CHAPTER_HEADER),
            )
            waitUntil(timeoutMillis = 10_000) {
                onAllNodesWithText(host.chapterNames.first()).fetchSemanticsNodes().isNotEmpty()
            }

            // --- read the first chapter ---------------------------------------------------
            onNodeWithText(host.chapterNames.first()).performClick()
            waitUntil(timeoutMillis = 15_000) {
                onAllNodesWithTag(ShioriTestTags.READER_SCREEN).fetchSemanticsNodes().isNotEmpty()
            }
            waitUntil(timeoutMillis = 20_000) {
                onAllNodesWithTag(ShioriTestTags.READER_PAGE_READY).fetchSemanticsNodes().isNotEmpty()
            }
            indicatorIs("1 / ${host.pageCount}")

            repeat(2) {
                onNodeWithTag(ShioriTestTags.READER_SCREEN).performKeyInput {
                    pressKey(Key.DirectionRight)
                }
            }
            indicatorIs("3 / ${host.pageCount}")

            // Leaving the reader writes the exact position (T5's non-cancellable final save).
            onNodeWithTag(ShioriTestTags.READER_SCREEN).performKeyInput { pressKey(Key.Escape) }
            waitUntil(timeoutMillis = 10_000) {
                onAllNodesWithTag(ShioriTestTags.MANGA_SCREEN).fetchSemanticsNodes().isNotEmpty()
            }

            // --- add to library -----------------------------------------------------------
            waitUntil(timeoutMillis = 10_000) {
                onAllNodesWithTag(ShioriTestTags.BOOKMARK_TOGGLE).fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithTag(ShioriTestTags.BOOKMARK_TOGGLE).performClick()
            waitUntil(timeoutMillis = 10_000) { wiring.library.contains(host.sourceId, host.mangaUrl) }

            // --- assert the database really holds both facts ------------------------------
            val sourceKey = SourceKeys.of(host.sourceId)
            assertEquals(
                "numeric source ids must map to the real Source.id, not a hash",
                FakeSourceHost.SOURCE_KEY,
                sourceKey,
            )
            val chapterUrl = host.chapterUrls.first()
            waitUntil(timeoutMillis = 10_000) {
                runBlocking {
                    val manga = wiring.data.mangaRepository.getMangaByUrlAndSourceId(host.mangaUrl, sourceKey)
                    val chapter = manga?.let {
                        wiring.data.chapterRepository.getChapterByUrlAndMangaId(chapterUrl, it.id)
                    }
                    manga?.favorite == true && (chapter?.lastPageRead ?: 0L) >= 2L
                }
            }
            runBlocking {
                val manga = wiring.data.mangaRepository.getMangaByUrlAndSourceId(host.mangaUrl, sourceKey)!!
                assertTrue("favorite flag must be persisted", manga.favorite)
                val chapter = wiring.data.chapterRepository.getChapterByUrlAndMangaId(chapterUrl, manga.id)!!
                assertTrue(
                    "reading position must be persisted (lastPageRead=${chapter.lastPageRead})",
                    chapter.lastPageRead >= 2L,
                )
            }

            // --- restart: close and reopen the same database ------------------------------
            wiring.close()
            wiring = wiring(dir)
            loader.shutdown()

            val shelfAfterRestart = runBlocking {
                wiring.library.refresh()
                wiring.library.entries.value
            }
            assertTrue(
                "shelf must survive the restart, got ${shelfAfterRestart.map { it.title }}",
                shelfAfterRestart.any { it.title == host.mangaTitle },
            )
            val progressAfterRestart = runBlocking {
                wiring.bridge.loadProgress(host.sourceId, host.mangaUrl, chapterUrl)
            }
            assertEquals(
                "reading position must survive the restart",
                2,
                progressAfterRestart?.pageIndex,
            )
        } finally {
            runCatching { loader.shutdown() }
            runCatching { wiring.close() }
        }
    }

    // ---------------------------------------------------------------------------------------
    // 1b. T30: the browse summary's 查看详情 opens the full diagnostics page
    // ---------------------------------------------------------------------------------------
    @Test
    fun browseSummaryOpensExtensionDiagnostics() = runComposeUiTest {
        val dir = temp.newFolder("profile-diagnostics")
        val wiring = wiring(dir)
        try {
            setContent {
                ShioriTheme {
                    ShioriApp(
                        catalogue = wiring.catalogue,
                        libraryStore = wiring.library,
                        buildInfo = buildInfo,
                        readerPages = wiring.pageSource,
                        readerProgress = wiring.bridge,
                    )
                }
            }

            onNodeWithTag(ShioriTestTags.railItem("browse")).performClick()
            waitUntil(timeoutMillis = 10_000) {
                onAllNodesWithTag(ShioriTestTags.SOURCE_STATUS_DETAILS)
                    .fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithTag(ShioriTestTags.SOURCE_STATUS_DETAILS).performClick()
            waitUntil(timeoutMillis = 10_000) {
                onAllNodesWithTag(ShioriTestTags.EXTENSION_DIAGNOSTICS_CONTENT)
                    .fetchSemanticsNodes().isNotEmpty()
            }
            assertTrue(
                "the diagnostics page must keep the host's full failure reason",
                onAllNodesWithText("broken-extension.jar", substring = true).fetchSemanticsNodes().isNotEmpty(),
            )
            assertTrue(
                "the diagnostics page must show the extension directory row",
                onAllNodesWithTag(ShioriTestTags.EXTENSION_DIAGNOSTICS_DIRECTORY)
                    .fetchSemanticsNodes().isNotEmpty(),
            )
        } finally {
            wiring.close()
        }
    }

    // ---------------------------------------------------------------------------------------
    // 2. After the restart the screens show the persisted shelf + reading position
    // ---------------------------------------------------------------------------------------    @Test
    fun restartedAppShowsPersistedShelfAndReadingPosition() = runComposeUiTest {
        val dir = temp.newFolder("profile-restart")

        // "Before the restart": write the library entry + progress through the real repositories.
        val before = wiring(dir)
        val host = before.host
        val chapterUrl = host.chapterUrls.first()
        runBlocking {
            val details = before.catalogue.details(host.sourceId, host.mangaUrl)
            before.library.add(details.manga)
            before.bridge.saveProgress(
                ReaderProgress(
                    sourceId = host.sourceId,
                    mangaUrl = host.mangaUrl,
                    chapterUrl = chapterUrl,
                    pageIndex = 2,
                    pageCount = host.pageCount,
                ),
            )
        }
        before.close()

        // "After the restart": a brand-new data layer + UI over the same directory.
        val wiring = wiring(dir)
        val loader = ShioriImageLoaders.build(File(dir, "cache/images"))
        try {
            runBlocking { wiring.library.refresh() }
            setContent {
                CompositionLocalProvider(LocalShioriImageLoader provides loader) {
                    ShioriTheme {
                        ShioriApp(
                            catalogue = wiring.catalogue,
                            libraryStore = wiring.library,
                            buildInfo = buildInfo,
                            readerPages = wiring.pageSource,
                            readerProgress = wiring.bridge,
                        )
                    }
                }
            }

            // The shelf is the default screen and already contains the persisted entry.
            waitUntil(timeoutMillis = 10_000) {
                onAllNodesWithText(host.mangaTitle).fetchSemanticsNodes().isNotEmpty()
            }
            assertTrue(
                "the shelf must show the persisted entry after a restart",
                onAllNodesWithText("1 部作品").fetchSemanticsNodes().isNotEmpty(),
            )

            onNodeWithText(host.mangaTitle).performClick()
            awaitMangaContent()
            waitUntil(timeoutMillis = 10_000) {
                onAllNodesWithText("继续阅读").fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithText("继续阅读").assertIsDisplayed()
        } finally {
            runCatching { loader.shutdown() }
            runCatching { wiring.close() }
        }
    }

    // --- helpers --------------------------------------------------------------------------

    private fun ComposeUiTest.textOf(tag: String): String? = onAllNodesWithTag(tag)
        .fetchSemanticsNodes()
        .firstOrNull()
        ?.config
        ?.getOrNull(SemanticsProperties.Text)
        ?.joinToString("") { it.text }

    private fun ComposeUiTest.indicatorIs(expected: String) = waitUntil(timeoutMillis = 15_000) {
        textOf(ShioriTestTags.READER_PAGE_INDICATOR) == expected
    }

    /**
     * Waits until the detail screen finished loading. Fails with the rendered tree when the screen
     * shows an error instead, because "content never appeared" is otherwise indistinguishable from
     * "the detail load threw".
     */
    private fun ComposeUiTest.awaitMangaContent() {
        waitUntil(timeoutMillis = 20_000) {
            onAllNodesWithTag(ShioriTestTags.MANGA_CONTENT).fetchSemanticsNodes().isNotEmpty() ||
                onAllNodesWithTag(ShioriTestTags.ERROR_STATE).fetchSemanticsNodes().isNotEmpty()
        }
        if (onAllNodesWithTag(ShioriTestTags.MANGA_CONTENT).fetchSemanticsNodes().isEmpty()) {
            throw AssertionError(
                "detail screen failed to load; rendered tree:\n" +
                    onRoot().printToString(maxDepth = 8),
            )
        }
    }
}
