package app.shiori.desktop.reader

import app.shiori.ui.data.DemoCatalogue
import app.shiori.ui.reader.ReaderProgress
import app.shiori.ui.reader.ReaderSettings
import app.shiori.ui.reader.ReadingDirection
import app.shiori.ui.reader.ReadingMode
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.data.ShioriDataLayer
import java.io.File

/**
 * T5 acceptance: reading progress is persisted through Komikku's own repositories and survives a
 * process restart.
 *
 * "Restart" is simulated exactly like the T3 acceptance: close the driver, reopen the same
 * database file with a brand new driver, then read everything back through the unchanged
 * repository interfaces (the two halves of a test share no in-memory state).
 */
class ReaderProgressDbTest {

    private val sourceId = "demo.mangadex"

    @Test
    fun pagePositionSurvivesRestartThroughChapterAndHistoryRepositories(@TempDir dir: File) = runBlocking {
        val catalogue = DemoCatalogue(latencyMillis = 0)
        val summary = catalogue.popular(sourceId, 1).items.first { it.title == "深海图书馆" }
        val details = catalogue.details(sourceId, summary.url)
        val chapter = details.chapters.first()
        val pages = 8

        // --- first process: read to page 4 (index 3), then quit ---------------------------
        val first = ShioriDataLayer.open(dir)
        first.registerInjekt()
        try {
            val bridge = ReaderDataBridge(first)
            val decorated = bridge.decorate(details)
            assertEquals(details.chapters.size, decorated.chapters.size, "all chapters must be mirrored")

            val mangaId = first.mangaRepository
                .getMangaByUrlAndSourceId(summary.url, ReaderDataBridge.sourceKeyOf(sourceId))?.id
            assertNotNull(mangaId, "manga row must exist after decorate")
            assertEquals(
                details.chapters.size,
                first.chapterRepository.getChapterByMangaId(mangaId!!).size,
                "chapter rows must exist in the database",
            )

            bridge.saveProgress(
                ReaderProgress(sourceId, summary.url, chapter.url, pageIndex = 3, pageCount = pages),
            )
            assertEquals(3, bridge.loadProgress(sourceId, summary.url, chapter.url)?.pageIndex)
            assertEquals(
                chapter.url,
                bridge.lastReadPosition(sourceId, summary.url)?.first,
                "history must point at the chapter that was read",
            )
            assertFalse(
                bridge.decorate(details).chapters.first { it.url == chapter.url }.read,
                "a chapter read halfway must not be marked read",
            )
        } finally {
            first.close()
        }

        // --- second process: same file, new driver ----------------------------------------
        val second = ShioriDataLayer.open(dir)
        second.registerInjekt()
        try {
            val bridge = ReaderDataBridge(second)
            val restored = bridge.loadProgress(sourceId, summary.url, chapter.url)
            assertNotNull(restored, "progress must survive a restart")
            assertEquals(3, restored?.pageIndex, "the reader must reopen on the same page")
            assertEquals(chapter.url, bridge.lastReadPosition(sourceId, summary.url)?.first)

            // the detail screen must show the stored position for that chapter
            val decorated = bridge.decorate(details)
            assertEquals(3, decorated.chapters.first { it.url == chapter.url }.lastPageRead)
            assertEquals(chapter.url, decorated.lastReadChapterUrl)

            // reaching the last page marks the chapter read
            bridge.saveProgress(
                ReaderProgress(sourceId, summary.url, chapter.url, pageIndex = pages - 1, pageCount = pages),
            )
            assertTrue(bridge.decorate(details).chapters.first { it.url == chapter.url }.read)

            // ... and saving an earlier page afterwards must not un-read it
            bridge.saveProgress(
                ReaderProgress(sourceId, summary.url, chapter.url, pageIndex = 1, pageCount = pages),
            )
            assertTrue(
                bridge.decorate(details).chapters.first { it.url == chapter.url }.read,
                "saving an earlier page must not un-read a finished chapter",
            )
        } finally {
            second.close()
        }
    }

    @Test
    fun decoratingTwiceDoesNotDuplicateChapters(@TempDir dir: File) = runBlocking {
        val catalogue = DemoCatalogue(latencyMillis = 0)
        val summary = catalogue.popular(sourceId, 1).items.first { it.title == "深海图书馆" }
        val details = catalogue.details(sourceId, summary.url)

        val data = ShioriDataLayer.open(dir)
        data.registerInjekt()
        try {
            val bridge = ReaderDataBridge(data)
            val firstPass = bridge.decorate(details)
            val secondPass = bridge.decorate(details)
            assertEquals(firstPass.chapters.size, secondPass.chapters.size)

            val mangaId = data.mangaRepository
                .getMangaByUrlAndSourceId(summary.url, ReaderDataBridge.sourceKeyOf(sourceId))?.id
            assertNotNull(mangaId)
            val rows = data.chapterRepository.getChapterByMangaId(mangaId!!)
            assertEquals(
                details.chapters.size,
                rows.size,
                "a second detail load must not insert duplicate chapter rows",
            )
            assertEquals(
                rows.size,
                rows.map { it.url }.toSet().size,
                "chapter URLs must stay unique",
            )
        } finally {
            data.close()
        }
    }

    @Test
    fun chaptersKeepIndependentPositionsAndEmptyPositionMeansNoProgress(@TempDir dir: File) = runBlocking {
        val catalogue = DemoCatalogue(latencyMillis = 0)
        val summary = catalogue.popular(sourceId, 1).items.first { it.title == "深海图书馆" }
        val details = catalogue.details(sourceId, summary.url)
        val firstChapter = details.chapters.first()
        val lastChapter = details.chapters.last()

        val data = ShioriDataLayer.open(dir)
        data.registerInjekt()
        try {
            val bridge = ReaderDataBridge(data)
            bridge.decorate(details)

            bridge.saveProgress(ReaderProgress(sourceId, summary.url, firstChapter.url, 0, 8))
            bridge.saveProgress(ReaderProgress(sourceId, summary.url, lastChapter.url, 7, 8))

            // page 0 is upstream's "no position yet" value, so the first chapter reports no
            // progress while the last chapter keeps its own position.
            assertNull(bridge.loadProgress(sourceId, summary.url, firstChapter.url))
            assertEquals(7, bridge.loadProgress(sourceId, summary.url, lastChapter.url)?.pageIndex)
        } finally {
            data.close()
        }
    }

    @Test
    fun progressForUnknownMangaIsANoOpInsteadOfACrash(@TempDir dir: File) = runBlocking {
        val data = ShioriDataLayer.open(dir)
        data.registerInjekt()
        try {
            val bridge = ReaderDataBridge(data)
            assertNull(bridge.loadProgress("nope.source", "nope://manga", "nope://manga/chapter/1"))
            assertNull(bridge.lastReadPosition("nope.source", "nope://manga"))
            bridge.saveProgress(
                ReaderProgress("nope.source", "nope://manga", "nope://manga/chapter/1", 2, 5),
            )
            assertNull(bridge.loadProgress("nope.source", "nope://manga", "nope://manga/chapter/1"))
        } finally {
            data.close()
        }
    }

    @Test
    fun readerSettingsPersistInPreferences(@TempDir dir: File) = runBlocking {
        val first = ShioriDataLayer.open(dir)
        first.registerInjekt()
        try {
            ReaderDataBridge(first).saveSettings(
                // T79: the stored preference is the six-mode value; the legacy pair maps onto it
                // (single page + RTL = RIGHT_TO_LEFT, which round-trips losslessly).
                ReaderSettings(
                    mode = ReadingMode.SINGLE_PAGE,
                    direction = ReadingDirection.RIGHT_TO_LEFT,
                    zoom = 1.5f,
                ),
            )
        } finally {
            first.close()
        }

        val second = ShioriDataLayer.open(dir)
        second.registerInjekt()
        try {
            val settings = ReaderDataBridge(second).loadSettings()
            assertEquals(ReadingMode.SINGLE_PAGE, settings.mode)
            assertEquals(ReadingDirection.RIGHT_TO_LEFT, settings.direction)
            assertEquals(1.5f, settings.zoom, 0.0001f)
            assertTrue(File(dir, "config/preferences.json").isFile)

            // A strip mode is stored as its own value and comes back as a strip: the direction
            // has no meaning there, so it reads back as upstream's default (left to right).
            runBlocking {
                ReaderDataBridge(second).saveSettings(
                    ReaderSettings(mode = ReadingMode.CONTINUOUS, direction = ReadingDirection.RIGHT_TO_LEFT),
                )
            }
            val strip = ReaderDataBridge(second).loadSettings()
            assertEquals(ReadingMode.CONTINUOUS, strip.mode)
            assertEquals(ReadingDirection.LEFT_TO_RIGHT, strip.direction)
        } finally {
            second.close()
        }
    }
}
