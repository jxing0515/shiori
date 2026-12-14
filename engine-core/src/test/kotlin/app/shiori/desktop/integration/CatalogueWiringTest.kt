package app.shiori.desktop.integration

import app.shiori.desktop.DataLocator
import app.shiori.desktop.data.SqlLibraryStore
import app.shiori.desktop.e2e.FakeSourceHost
import app.shiori.desktop.reader.ProgressAwareCatalogue
import app.shiori.desktop.reader.ReaderDataBridge
import app.shiori.desktop.source.ExtensionCatalogue
import app.shiori.desktop.source.ExtensionChapterPageSource
import app.shiori.desktop.source.SourceKeys
import app.shiori.ui.reader.ReaderProgress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.data.ShioriDataLayer
import java.nio.file.Files
import java.nio.file.Path

/**
 * T6 integration wiring tests (JUnit 5, no Compose, no network).
 *
 * They pin the three seams T5 handed over and the two lifecycles T6 must not break:
 *
 *  1. `ChapterPageSource` is the extension host (not the fixture) and page URLs stay host URLs;
 *  2. chapter URLs are forwarded verbatim and the *same* URL is what progress is stored under;
 *  3. `sourceKey` is the real numeric source id (not the FNV-1a placeholder);
 *  4. the library store persists `favorite` + survives a database restart;
 *  5. reading progress survives a database restart and is readable through the decorated
 *     details path the screen uses;
 *  6. `DataLocator` honours override / portable marker / platform fallback in that order.
 */
class CatalogueWiringTest {

    private val host = FakeSourceHost()

    private fun catalogue(data: ShioriDataLayer) = ProgressAwareCatalogue(
        ExtensionCatalogue(host, extensionListStatus = "扩展目录：memory（测试）"),
        ReaderDataBridge(data, sourceKey = SourceKeys.resolver()),
    )

    // --- 1 + 2: page source and chapter url contract ---------------------------------------
    @Test
    fun chapterPageSourceProducesHostUrlsAndKeepsChapterUrlVerbatim() = runBlocking {
        val pages = ExtensionChapterPageSource(host).pages(
            host.sourceId,
            host.mangaUrl,
            host.chapterUrls.first(),
        )
        assertEquals(host.pageCount, pages.size)
        assertTrue(
            pages.all { it.url.startsWith("shiori-host://${host.sourceId}/") },
            "every page must be a host URL so the Coil fetcher can download it with source headers",
        )
        assertTrue(app.shiori.desktop.reader.HostPageUrls.parse(pages.first().url) != null)
        assertFalse(ExtensionChapterPageSource(host).isDemo)
    }

    // --- 3: sourceKey ----------------------------------------------------------------------
    @Test
    fun sourceKeyUsesTheRealNumericSourceId() {
        assertEquals(FakeSourceHost.SOURCE_KEY, SourceKeys.of(host.sourceId))
        assertTrue(SourceKeys.isNumeric(host.sourceId))
        // The legacy fallback still exists for the demo catalogue in unit tests, but it must be
        // stable and clearly different from the real id.
        val legacy = SourceKeys.of("demo.mangadex")
        assertFalse(legacy == FakeSourceHost.SOURCE_KEY)
        assertEquals(legacy, SourceKeys.of("demo.mangadex"))
    }

    // --- 2 + 5: details, progress, decorated read-back --------------------------------------
    @Test
    fun detailsAndProgressRoundTripThroughTheSameChapterUrl(@TempDir dir: Path) = runBlocking {
        val data = ShioriDataLayer.open(dir.toFile())
        data.registerInjekt()
        try {
            val catalogue = catalogue(data)
            val details = catalogue.details(host.sourceId, host.mangaUrl)
            assertEquals(host.mangaTitle, details.manga.title)
            assertEquals(host.chapterUrls, details.chapters.map { it.url })

            val bridge = ReaderDataBridge(data, sourceKey = SourceKeys.resolver())
            bridge.saveProgress(
                ReaderProgress(
                    sourceId = host.sourceId,
                    mangaUrl = host.mangaUrl,
                    chapterUrl = host.chapterUrls.first(),
                    pageIndex = 2,
                    pageCount = host.pageCount,
                ),
            )
            val progress = bridge.loadProgress(host.sourceId, host.mangaUrl, host.chapterUrls.first())
            assertEquals(2, progress?.pageIndex)

            val decorated = catalogue.details(host.sourceId, host.mangaUrl)
            val chapter = decorated.chapters.first { it.url == host.chapterUrls.first() }
            assertEquals(2, chapter.lastPageRead)
            assertEquals(host.chapterUrls.first(), decorated.lastReadChapterUrl)
        } finally {
            data.close()
        }
    }

    // --- 4 + 5: restart ------------------------------------------------------------------
    @Test
    fun shelfAndProgressSurviveClosingAndReopeningTheDatabase(@TempDir dir: Path) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val first = ShioriDataLayer.open(dir.toFile())
            first.registerInjekt()
            val store = SqlLibraryStore(first, scope)
            val catalogue = catalogue(first)
            val details = catalogue.details(host.sourceId, host.mangaUrl)
            store.add(details.manga)
            store.refresh()
            assertTrue(store.contains(host.sourceId, host.mangaUrl))
            ReaderDataBridge(first, SourceKeys.resolver()).saveProgress(
                ReaderProgress(
                    sourceId = host.sourceId,
                    mangaUrl = host.mangaUrl,
                    chapterUrl = host.chapterUrls.first(),
                    pageIndex = 3,
                    pageCount = host.pageCount,
                ),
            )
            first.close()

            val second = ShioriDataLayer.open(dir.toFile())
            second.registerInjekt()
            try {
                val reopenedStore = SqlLibraryStore(second, scope)
                reopenedStore.refresh()
                assertEquals(listOf(host.mangaTitle), reopenedStore.entries.value.map { it.title })

                val reopenedBridge = ReaderDataBridge(second, SourceKeys.resolver())
                val progress =
                    reopenedBridge.loadProgress(host.sourceId, host.mangaUrl, host.chapterUrls.first())
                assertEquals(3, progress?.pageIndex)

                val reopened = catalogue(second).details(host.sourceId, host.mangaUrl)
                assertNotNull(reopened.lastReadChapterUrl)
                assertEquals(host.chapterUrls.first(), reopened.lastReadChapterUrl)
            } finally {
                second.close()
            }
        } finally {
            scope.cancel()
        }
    }

    // --- 4: removing from the library -----------------------------------------------------
    @Test
    fun removingFromTheLibraryClearsFavoriteButKeepsTheRow(@TempDir dir: Path) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val data = ShioriDataLayer.open(dir.toFile())
        data.registerInjekt()
        try {
            val store = SqlLibraryStore(data, scope)
            val details = catalogue(data).details(host.sourceId, host.mangaUrl)
            store.add(details.manga)
            store.refresh()
            assertTrue(store.contains(host.sourceId, host.mangaUrl))

            store.remove(host.sourceId, host.mangaUrl)
            assertFalse(store.contains(host.sourceId, host.mangaUrl))
            val row = data.mangaRepository.getMangaByUrlAndSourceId(
                host.mangaUrl,
                SourceKeys.of(host.sourceId),
            )
            assertNotNull(row, "row should stay for reading history")
            assertFalse(row!!.favorite)
        } finally {
            data.close()
            scope.cancel()
        }
    }

    // --- 6: DataLocator -------------------------------------------------------------------
    @Test
    fun dataLocatorPrefersOverrideThenPortableThenPlatformDirectory(@TempDir appDir: Path) {
        // Platform fallback (no marker, no override).
        val platform = DataLocator.resolve(appDir = appDir, env = { null }, property = { null })
        assertEquals(DataLocator.Mode.APPDATA, platform.mode)
        assertTrue(platform.dataDir.endsWith("Shiori"))

        // Portable marker next to the application.
        Files.writeString(appDir.resolve(DataLocator.PORTABLE_MARKER), "")
        val portable = DataLocator.resolve(appDir = appDir, env = { null }, property = { null })
        assertEquals(DataLocator.Mode.PORTABLE, portable.mode)
        assertEquals(appDir.resolve("data").toAbsolutePath(), portable.dataDir)

        // Explicit override wins over the marker.
        val override = DataLocator.resolve(
            appDir = appDir,
            env = { null },
            property = { name -> if (name == "shiori.dataDir") "C:/tmp/shiori-test" else null },
        )
        assertEquals(DataLocator.Mode.OVERRIDE, override.mode)
        assertTrue(override.dataDir.endsWith("shiori-test"))
    }

    // --- 7: T30 — diagnostics are split by audience ---------------------------------------
    @Test
    fun browseGetsACountsOnlySummaryWhileDiagnosticsKeepTheDetails() = runBlocking {
        val noisy = FakeSourceHost(
            failures = listOf(
                "broken-extension.jar: java.lang.IllegalStateException: looper is null " +
                    "at app.shiori.sourcehost.native.ExtensionLoader.load(ExtensionLoader.kt:96)",
            ),
            duplicates = listOf("dup-v1.4.1.apk", "dup-v1.4.2.apk"),
        )
        val catalogue = ExtensionCatalogue(
            host = noisy,
            extensionListStatus = "扩展安装：设置 → 扩展 可安装 .apk/.jar（扩展目录：C:/Shiori/extensions）",
            extensionDirectory = "C:/Shiori/extensions",
        )

        assertEquals(1, catalogue.sources().size)
        val diagnostics = catalogue.diagnostics
        assertNotNull(diagnostics)
        diagnostics!!
        assertEquals(1, diagnostics.availableSources)
        assertEquals(1, diagnostics.failures.size)
        assertEquals(2, diagnostics.duplicates.size)
        assertEquals("1 个源可用 · 1 个扩展不可用 · 2 个重复版本已跳过", diagnostics.summary)
        assertEquals("C:/Shiori/extensions", diagnostics.extensionDirectory)
        // The browse line carries counts only: no exception text, no file names.
        assertFalse(diagnostics.summary.contains("IllegalStateException"))
        assertFalse(diagnostics.summary.contains("dup-v1.4.1.apk"))
        // T30 also deletes the outdated T20 claim from the host's notices.
        assertFalse(catalogue.notices.any { it.contains("筛选器暂未转发") })
    }

    @Test
    fun diagnosticsRefreshWorksWithoutAPriorBrowseLoad() = runBlocking {
        val catalogue = ExtensionCatalogue(
            host = FakeSourceHost(failures = emptyList()),
            extensionDirectory = "C:/Shiori/extensions",
        )
        val diagnostics = catalogue.refreshDiagnostics()
        assertNotNull(diagnostics)
        assertEquals("1 个源可用", diagnostics!!.summary)
        assertFalse(diagnostics.hasProblems)
        assertFalse(catalogue.notices.any { it.contains("筛选器暂未转发") })
    }

    @Test
    fun summaryLineTellsTheUserWhenNoExtensionIsInstalled() {
        assertEquals(
            "未发现任何扩展源：可在 设置 → 扩展 安装 .apk/.jar",
            ExtensionCatalogue.summaryLine(availableSources = 0, failures = 0, duplicates = 0),
        )
        assertEquals(
            "0 个源可用 · 1 个扩展不可用",
            ExtensionCatalogue.summaryLine(availableSources = 0, failures = 1, duplicates = 0),
        )
    }
}
