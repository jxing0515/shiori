package app.shiori.desktop.e2e

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.runComposeUiTest
import app.shiori.desktop.data.DownloadsController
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
import tachiyomi.data.download.DownloadEngine
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO

/**
 * T17 end-to-end through the real UI (JUnit4, run by `:desktop:uiE2eTest`).
 *
 * Flow exactly as the acceptance describes:
 *
 *   漫画详情 -> 点「下载这一章」 -> 更多 -> 下载 -> 队列页看到该章 -> 完成 -> 已下载分组 + 磁盘占用
 *
 * Real Compose screens, real SQLite, real T12 engine; only the extension host is [FakeSourceHost].
 * The reported disk usage is compared with the actual `downloads/` directory.
 */
@OptIn(ExperimentalTestApi::class)
class DownloadQueueE2ETest {

    @get:Rule
    val temp = TemporaryFolder()

    private val buildInfo = ShioriBuildInfo(
        appName = "Shiori",
        version = "1.0.0",
        upstreamBaseCommit = "815e1370eba51eb65cb781f41679e192389a3be0",
        dataDirectory = "build/t17-e2e-profile",
    )

    private val evidenceDir: File
        get() = File(System.getProperty("shiori.evidenceDir") ?: "build/evidence", "t17").apply { mkdirs() }

    private class Wiring(
        val dir: File,
        val downloadsRoot: File,
        val data: ShioriDataLayer,
        val host: FakeSourceHost,
        val engine: DownloadEngine,
        val controller: DownloadsController,
        val catalogue: ProgressAwareCatalogue,
        val library: SqlLibraryStore,
        val bridge: ReaderDataBridge,
        val pageSource: ExtensionChapterPageSource,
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
        val downloadsRoot = File(dir, "downloads")
        val engine = data.downloadEngine(host, downloadsRoot, concurrency = 2, scope = scope)
        val bridge = ReaderDataBridge(data, sourceKey = SourceKeys.resolver())
        val catalogue = ProgressAwareCatalogue(
            ExtensionCatalogue(host, extensionListStatus = "扩展目录：memory（测试）"),
            bridge,
        )
        catalogue.details(host.sourceId, host.mangaUrl)
        Wiring(
            dir = dir,
            downloadsRoot = downloadsRoot,
            data = data,
            host = host,
            engine = engine,
            controller = DownloadsController(engine, data, bridge, scope),
            catalogue = catalogue,
            library = SqlLibraryStore(data, scope),
            bridge = bridge,
            pageSource = ExtensionChapterPageSource(host),
            scope = scope,
        )
    }

    @Test
    fun downloadFromMangaDetailShowsUpInQueueAndCompletes() = runComposeUiTest {
        val dir = temp.newFolder("t17-download")
        val wiring = wiring(dir)
        val host = wiring.host
        val loader = ShioriImageLoaders.build(File(dir, "cache/images"))
        try {
            setContent {
                CompositionLocalProvider(LocalShioriImageLoader provides loader) {
                    ShioriTheme {
                        ShioriApp(
                            catalogue = wiring.catalogue,
                            libraryStore = wiring.library,
                            buildInfo = buildInfo,
                            navigator = ShioriNavigator(
                                ShioriRoute.Manga(host.sourceId, host.mangaUrl),
                            ),
                            readerPages = wiring.pageSource,
                            readerProgress = wiring.bridge,
                            downloads = wiring.controller,
                        )
                    }
                }
            }

            // 1. Manga detail -> chapter list -> download this chapter.
            waitUntil(timeoutMillis = 20_000) {
                onAllNodesWithTag(ShioriTestTags.MANGA_CONTENT).fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithTag(ShioriTestTags.MANGA_CONTENT).performScrollToNode(
                hasTestTag(ShioriTestTags.CHAPTER_HEADER),
            )
            waitUntil(timeoutMillis = 20_000) {
                onAllNodesWithTag(ShioriTestTags.chapterDownload(host.chapterUrls.first()))
                    .fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithTag(ShioriTestTags.chapterDownload(host.chapterUrls.first())).performClick()
            waitUntil(timeoutMillis = 20_000) {
                wiring.controller.state.value.items.isNotEmpty()
            }

            // 2. More -> 下载 (the real navigation path, not a direct route injection).
            onNodeWithTag(ShioriTestTags.railItem("more")).performClick()
            waitUntil(timeoutMillis = 10_000) {
                onAllNodesWithTag(ShioriTestTags.MORE_DOWNLOADS_ENTRY).fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithTag(ShioriTestTags.MORE_DOWNLOADS_ENTRY).performClick()
            waitUntil(timeoutMillis = 20_000) {
                onAllNodesWithTag(ShioriTestTags.DOWNLOADS_SCREEN).fetchSemanticsNodes().isNotEmpty()
            }

            // 3. The chapter becomes COMPLETED and moves into the downloaded section.
            waitUntil(timeoutMillis = 60_000) {
                wiring.controller.state.value.completed == 1
            }
            waitUntil(timeoutMillis = 60_000) {
                wiring.controller.state.value.downloaded.chapterCount >= 1
            }
            waitUntil(timeoutMillis = 20_000) {
                onAllNodesWithText(host.chapterNames.first()).fetchSemanticsNodes().isNotEmpty()
            }
            runCatching { capture("t17-03-e2e-completed") }
            waitUntil(timeoutMillis = 20_000) {
                onAllNodesWithTag(ShioriTestTags.DOWNLOADS_DOWNLOADED_SECTION).fetchSemanticsNodes().isNotEmpty()
            }
            waitUntil(timeoutMillis = 20_000) {
                onAllNodesWithText("磁盘占用", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            capture("t17-03-e2e-completed")

            // 4. Disk usage shown by the seam equals the real directory.
            runBlocking { wiring.controller.refreshDownloaded() }
            val actual = Files.walk(wiring.downloadsRoot.toPath()).use { stream ->
                stream.filter { Files.isRegularFile(it) }.mapToLong { Files.size(it) }.sum()
            }
            assertEquals(
                "UI disk usage must match downloads/ exactly",
                actual,
                wiring.controller.state.value.downloaded.totalBytes,
            )
            assertTrue("download must occupy bytes", actual > 0)
        } finally {
            runCatching { loader.shutdown() }
            runCatching { wiring.close() }
        }
    }

    private fun ComposeUiTest.capture(name: String) {
        val image = onRoot().captureToImage().toAwtImage()
        ImageIO.write(image, "png", File(evidenceDir, "$name.png"))
    }
}
