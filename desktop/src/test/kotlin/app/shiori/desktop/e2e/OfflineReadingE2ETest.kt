package app.shiori.desktop.e2e

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runComposeUiTest
import app.shiori.desktop.data.SqlLibraryStore
import app.shiori.desktop.reader.ProgressAwareCatalogue
import app.shiori.desktop.reader.ReaderDataBridge
import app.shiori.desktop.reader.ShioriImageLoaders
import app.shiori.desktop.source.ExtensionCatalogue
import app.shiori.desktop.source.ExtensionChapterPageSource
import app.shiori.desktop.source.OfflineFirstChapterPageSource
import app.shiori.desktop.source.SourceKeys
import app.shiori.desktop.source.SqlChapterIdResolver
import app.shiori.ui.ShioriApp
import app.shiori.ui.ShioriTestTags
import app.shiori.ui.model.ShioriBuildInfo
import app.shiori.ui.navigation.ShioriNavigator
import app.shiori.ui.navigation.ShioriRoute
import app.shiori.ui.reader.LocalShioriImageLoader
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
import tachiyomi.data.download.DownloadChapter
import tachiyomi.data.download.DownloadEngine
import tachiyomi.data.download.DownloadPaths
import java.io.File
import javax.imageio.ImageIO

/**
 * T13 offline-reading acceptance through the real UI (JUnit4, run by `:desktop:uiE2eTest`).
 *
 * Real Compose screens + real SQLite + real download engine; only the extension host is fake
 * ([FakeSourceHost]). The chapter is downloaded first, then the host is switched to "process gone",
 * which is exactly the scenario the task asks for:
 *
 *   完整下载 1 章 -> 停掉宿主 -> 仍能正常翻页阅读完整内容
 *
 * and the second case covers
 *
 *   部分下载 + 宿主不可用 -> 已下载页可读，缺失页有明确错误态，不崩溃
 *
 * Screenshots are written under `docs/evidence/t13/` and are sync'd on the reader's
 * `READER_PAGE_READY` marker (real decoded pixels, no timer).
 */
@OptIn(ExperimentalTestApi::class)
class OfflineReadingE2ETest {

    @get:Rule
    val temp = TemporaryFolder()

    private val buildInfo = ShioriBuildInfo(
        appName = "Shiori",
        version = "1.0.0",
        upstreamBaseCommit = "815e1370eba51eb65cb781f41679e192389a3be0",
        dataDirectory = "build/t13-offline-profile",
    )

    private val evidenceDir: File
        get() = File(System.getProperty("shiori.evidenceDir") ?: "build/evidence", "t13").apply { mkdirs() }

    private class Wiring(
        val dir: File,
        val data: ShioriDataLayer,
        val host: FakeSourceHost,
        val engine: DownloadEngine,
        val bridge: ReaderDataBridge,
        val library: SqlLibraryStore,
        val catalogue: ProgressAwareCatalogue,
        val pageSource: OfflineFirstChapterPageSource,
        val scope: CoroutineScope,
    ) : AutoCloseable {
        override fun close() {
            runCatching { engine.close() }
            runCatching { scope.cancel() }
            runCatching { data.close() }
            runCatching { host.close() }
        }
    }

    private fun wiring(dir: File): Wiring = runBlocking {
        val data = ShioriDataLayer.open(dir)
        data.registerInjekt()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val host = FakeSourceHost()
        val engine = data.downloadEngine(host, File(dir, "downloads"), concurrency = 2, scope = scope)
        val bridge = ReaderDataBridge(data, sourceKey = SourceKeys.resolver())
        val catalogue = ProgressAwareCatalogue(
            ExtensionCatalogue(host, extensionListStatus = "扩展目录：memory（测试）"),
            bridge,
        )
        // Materialise the manga + chapters in the database, like opening the detail screen does.
        catalogue.details(host.sourceId, host.mangaUrl)

        Wiring(
            dir = dir,
            data = data,
            host = host,
            engine = engine,
            bridge = bridge,
            library = SqlLibraryStore(data, scope),
            catalogue = catalogue,
            pageSource = OfflineFirstChapterPageSource(
                remote = ExtensionChapterPageSource(host),
                downloads = engine,
                chapterIds = SqlChapterIdResolver(
                    mangaRepository = data.mangaRepository,
                    chapterRepository = data.chapterRepository,
                    sourceKey = SourceKeys.resolver(),
                ),
            ),
            scope = scope,
        )
    }

    private suspend fun Wiring.download(chapterIndex: Int) {
        val sourceKey = SourceKeys.of(host.sourceId)
        val manga = requireNotNull(data.mangaRepository.getMangaByUrlAndSourceId(host.mangaUrl, sourceKey))
        val chapter = requireNotNull(
            data.chapterRepository.getChapterByUrlAndMangaId(host.chapterUrls[chapterIndex], manga.id),
        )
        val queued = engine.enqueue(
            listOf(
                DownloadChapter(
                    chapterId = chapter.id,
                    mangaId = manga.id,
                    sourceId = sourceKey,
                    chapterUrl = chapter.url,
                    chapterName = chapter.name,
                    mangaTitle = host.mangaTitle,
                ),
            ),
        )
        assertEquals("the chapter must be queued for download", 1, queued)
        engine.awaitIdle()
        assertTrue("setup: chapter must be fully downloaded", engine.isDownloaded(chapter.id))
    }

    private fun Wiring.chapterDirectory(chapterIndex: Int): File {
        val sourceKey = SourceKeys.of(host.sourceId)
        val mangaId = requireNotNull(
            runBlocking { data.mangaRepository.getMangaByUrlAndSourceId(host.mangaUrl, sourceKey) },
        ).id
        val chapterId = requireNotNull(
            runBlocking {
                data.chapterRepository.getChapterByUrlAndMangaId(host.chapterUrls[chapterIndex], mangaId)
            },
        ).id
        val row = requireNotNull(runBlocking { engine.statusOf(chapterId) })
        return requireNotNull(row.directory?.let(::File))
    }

    // ---------------------------------------------------------------------------------------
    // 1. fully downloaded chapter, host offline -> complete read with real pixels
    // ---------------------------------------------------------------------------------------
    @Test
    fun readsFullyDownloadedChapterWithHostOffline() = runComposeUiTest {
        val dir = temp.newFolder("offline-full")
        val wiring = wiring(dir)
        val host = wiring.host
        val chapterUrl = host.chapterUrls.first()

        val loader = ShioriImageLoaders.build(
            cacheDir = File(dir, "cache/images"),
            // Deliberately offline: any host image fetch throws inside the fake.
            hostDownload = { sourceId, pageUrl -> host.fetchImage(sourceId, pageUrl).bytes },
        )
        try {
            runBlocking { wiring.download(chapterIndex = 0) }

            // The extension host "process" is gone from here on.
            host.offline = true
            val hostPageCallsBefore = host.pageListCalls
            val hostImageCallsBefore = host.imageCalls

            setContent {
                CompositionLocalProvider(LocalShioriImageLoader provides loader) {
                    ShioriTheme {
                        ShioriApp(
                            catalogue = wiring.catalogue,
                            libraryStore = wiring.library,
                            buildInfo = buildInfo,
                            navigator = ShioriNavigator(
                                ShioriRoute.Reader(host.sourceId, host.mangaUrl, chapterUrl),
                            ),
                            readerPages = wiring.pageSource,
                            readerProgress = wiring.bridge,
                        )
                    }
                }
            }

            waitUntil(timeoutMillis = 20_000) {
                onAllNodesWithTag(ShioriTestTags.READER_PAGE_READY).fetchSemanticsNodes().isNotEmpty()
            }
            indicatorIs("1 / ${host.pageCount}")
            capture("t13-01-offline-reader-page1")

            // Page forward through the whole chapter while the host is unreachable.
            repeat(host.pageCount - 1) {
                onNodeWithTag(ShioriTestTags.READER_SCREEN).performKeyInput {
                    pressKey(Key.DirectionRight)
                }
                waitUntil(timeoutMillis = 20_000) {
                    onAllNodesWithTag(ShioriTestTags.READER_PAGE_READY).fetchSemanticsNodes().isNotEmpty()
                }
            }
            indicatorIs("${host.pageCount} / ${host.pageCount}")
            capture("t13-02-offline-reader-last-page")

            // No page error anywhere: every page came from disk.
            assertTrue(
                "offline reading must not show page errors, tree:\n" +
                    onAllNodesWithTag(ShioriTestTags.READER_PAGE_ERROR).fetchSemanticsNodes(),
                onAllNodesWithTag(ShioriTestTags.READER_PAGE_ERROR).fetchSemanticsNodes().isEmpty(),
            )
            assertEquals(
                "a fully downloaded chapter must not ask the host for pages",
                hostPageCallsBefore,
                host.pageListCalls,
            )
            assertEquals(
                "a fully downloaded chapter must not fetch images from the host",
                hostImageCallsBefore,
                host.imageCalls,
            )
        } finally {
            runCatching { loader.shutdown() }
            runCatching { wiring.close() }
        }
    }

    // ---------------------------------------------------------------------------------------
    // 2. partial download + host offline -> readable pages + explicit error page, no crash
    // ---------------------------------------------------------------------------------------
    @Test
    fun partialDownloadOfflineShowsReadablePagesAndAnExplicitGap() = runComposeUiTest {
        val dir = temp.newFolder("offline-partial")
        val wiring = wiring(dir)
        val host = wiring.host
        val chapterUrl = host.chapterUrls.first()

        val loader = ShioriImageLoaders.build(
            cacheDir = File(dir, "cache/images"),
            hostDownload = { sourceId, pageUrl -> host.fetchImage(sourceId, pageUrl).bytes },
        )
        try {
            runBlocking { wiring.download(chapterIndex = 0) }

            // Remove page 2 from disk: a chapter that was downloaded and then partially lost.
            val chapterDir = wiring.chapterDirectory(chapterIndex = 0)
            val page2 = chapterDir.listFiles().orEmpty()
                .firstOrNull { DownloadPaths.pageIndex(it.name) == 1 }
            assertTrue("setup: page 2 must exist", page2 != null && page2.delete())
            host.offline = true

            setContent {
                CompositionLocalProvider(LocalShioriImageLoader provides loader) {
                    ShioriTheme {
                        ShioriApp(
                            catalogue = wiring.catalogue,
                            libraryStore = wiring.library,
                            buildInfo = buildInfo,
                            navigator = ShioriNavigator(
                                ShioriRoute.Reader(host.sourceId, host.mangaUrl, chapterUrl),
                            ),
                            readerPages = wiring.pageSource,
                            readerProgress = wiring.bridge,
                        )
                    }
                }
            }

            waitUntil(timeoutMillis = 20_000) {
                onAllNodesWithTag(ShioriTestTags.READER_PAGE_READY).fetchSemanticsNodes().isNotEmpty()
            }
            indicatorIs("1 / ${host.pageCount}")

            // Move to the missing page: it must render an explicit error, not spin or crash.
            onNodeWithTag(ShioriTestTags.READER_SCREEN).performKeyInput {
                pressKey(Key.DirectionRight)
            }
            indicatorIs("2 / ${host.pageCount}")
            waitUntil(timeoutMillis = 20_000) {
                onAllNodesWithTag(ShioriTestTags.READER_PAGE_ERROR).fetchSemanticsNodes().isNotEmpty()
            }
            assertTrue(
                "the missing page must explain that it is not downloaded, not just fail",
                onAllNodesWithText("未下载", substring = true).fetchSemanticsNodes().isNotEmpty(),
            )
            capture("t13-03-offline-partial-gap")

            // The chapter stays navigable: the next downloaded page still opens.
            onNodeWithTag(ShioriTestTags.READER_SCREEN).performKeyInput {
                pressKey(Key.DirectionRight)
            }
            indicatorIs("3 / ${host.pageCount}")
            waitUntil(timeoutMillis = 20_000) {
                onAllNodesWithTag(ShioriTestTags.READER_PAGE_READY).fetchSemanticsNodes().isNotEmpty()
            }
            capture("t13-04-offline-partial-recovered")
        } finally {
            runCatching { loader.shutdown() }
            runCatching { wiring.close() }
        }
    }

    // ---------------------------------------------------------------------------------------
    // 3. undownloaded chapter + host offline -> reader error screen (no endless spinner)
    // ---------------------------------------------------------------------------------------
    @Test
    fun undownloadedChapterOfflineShowsTheReaderErrorState() = runComposeUiTest {
        val dir = temp.newFolder("offline-missing")
        val wiring = wiring(dir)
        val host = wiring.host
        val chapterUrl = host.chapterUrls.first()

        val loader = ShioriImageLoaders.build(File(dir, "cache/images"))
        try {
            host.offline = true

            setContent {
                CompositionLocalProvider(LocalShioriImageLoader provides loader) {
                    ShioriTheme {
                        ShioriApp(
                            catalogue = wiring.catalogue,
                            libraryStore = wiring.library,
                            buildInfo = buildInfo,
                            navigator = ShioriNavigator(
                                ShioriRoute.Reader(host.sourceId, host.mangaUrl, chapterUrl),
                            ),
                            readerPages = wiring.pageSource,
                            readerProgress = wiring.bridge,
                        )
                    }
                }
            }

            waitUntil(timeoutMillis = 20_000) {
                onAllNodesWithTag(ShioriTestTags.READER_ERROR).fetchSemanticsNodes().isNotEmpty()
            }
            assertTrue(
                "the error must say the chapter is not downloaded and the host is offline",
                onAllNodesWithText("未下载", substring = true).fetchSemanticsNodes().isNotEmpty(),
            )
            capture("t13-05-offline-undownloaded-error")
        } finally {
            runCatching { loader.shutdown() }
            runCatching { wiring.close() }
        }
    }

    // --- helpers ---------------------------------------------------------------------------

    private fun ComposeUiTest.textOf(tag: String): String? = onAllNodesWithTag(tag)
        .fetchSemanticsNodes()
        .firstOrNull()
        ?.config
        ?.getOrNull(SemanticsProperties.Text)
        ?.joinToString("") { it.text }

    private fun ComposeUiTest.indicatorIs(expected: String) = waitUntil(timeoutMillis = 20_000) {
        textOf(ShioriTestTags.READER_PAGE_INDICATOR) == expected
    }

    private fun ComposeUiTest.capture(name: String) {
        val image = onRoot().captureToImage().toAwtImage()
        ImageIO.write(image, "png", File(evidenceDir, "$name.png"))
    }
}
