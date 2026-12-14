package app.shiori.desktop.reader

import app.shiori.ui.data.DemoCatalogue
import app.shiori.ui.reader.ReaderProgress
import app.shiori.ui.settings.SettingsKeys
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.data.ShioriDataLayer
import java.io.File

/**
 * T35 acceptance, data layer: 无痕模式 covers the reader's three write paths.
 *
 * Upstream gates them in `ReaderViewModel` (`Chapter.read` marking, `Chapter.lastPageRead`,
 * `HistoryRepository.upsertHistory`). In Shiori all three go through
 * `ReaderDataBridge.saveProgress`, so the switch is asserted here — with the same repositories the
 * real reader uses — instead of through a mock.
 *
 * The assertion is not "a callback was not invoked": the chapter row and the history row are read
 * back from the database, and their values must be *unchanged* after a full-page read in incognito,
 * then change again once the switch is off.
 */
class T35IncognitoReaderTest {

    private val sourceId = "demo.mangadex"

    @Test
    fun incognitoBlocksReadFlagLastPageReadAndHistory(@TempDir dir: File) = runBlocking {
        val data = ShioriDataLayer.open(dir).also { it.registerInjekt() }
        try {
            val catalogue = DemoCatalogue(latencyMillis = 0)
            val summary = catalogue.popular(sourceId, 1).items.first { it.title == "深海图书馆" }
            val details = catalogue.details(sourceId, summary.url)
            val chapter = details.chapters.first()
            val pages = 8

            val bridge = ReaderDataBridge(data)
            bridge.decorate(details)
            val mangaId = data.mangaRepository
                .getMangaByUrlAndSourceId(summary.url, ReaderDataBridge.sourceKeyOf(sourceId))!!.id

            suspend fun chapterRow() =
                data.chapterRepository.getChapterByUrlAndMangaId(chapter.url, mangaId)!!

            suspend fun historyReadAt(): Long? =
                data.historyRepository.getHistoryByMangaId(mangaId).firstOrNull()?.readAt?.time

            // --- 1. switch off: a normal read writes all three records --------------------
            bridge.saveProgress(
                ReaderProgress(
                    sourceId,
                    summary.url,
                    chapter.url,
                    pageIndex = 3,
                    pageCount = pages,
                    updatedAt = 1_700_000_000_000L,
                ),
            )
            assertEquals(3L, chapterRow().lastPageRead)
            assertFalse(chapterRow().read, "halfway through the chapter it is not read yet")
            assertEquals(1_700_000_000_000L, historyReadAt())

            // --- 2. switch on: reading to the last page must write nothing -----------------
            data.preferences.getBoolean(SettingsKeys.INCOGNITO_MODE, false).set(true)

            bridge.saveProgress(
                ReaderProgress(
                    sourceId,
                    summary.url,
                    chapter.url,
                    pageIndex = pages - 1,
                    pageCount = pages,
                    updatedAt = 1_800_000_000_000L,
                ),
            )
            assertEquals(3L, chapterRow().lastPageRead, "lastPageRead must not move in incognito")
            assertFalse(chapterRow().read, "a fully read chapter must not be marked read in incognito")
            assertEquals(
                1_700_000_000_000L,
                historyReadAt(),
                "no history write (neither a new row nor a new timestamp) in incognito",
            )
            assertEquals(1, data.historyRepository.getHistoryByMangaId(mangaId).size)

            // The reader still restores the last *real* position, exactly like upstream.
            assertEquals(
                3,
                bridge.loadProgress(sourceId, summary.url, chapter.url)?.pageIndex,
                "incognito hides the position for this session but keeps the last stored one",
            )

            // --- 3. switch off again: writes resume -----------------------------------------
            data.preferences.getBoolean(SettingsKeys.INCOGNITO_MODE, false).set(false)

            bridge.saveProgress(
                ReaderProgress(
                    sourceId,
                    summary.url,
                    chapter.url,
                    pageIndex = 5,
                    pageCount = pages,
                    updatedAt = 1_900_000_000_000L,
                ),
            )
            assertEquals(5L, chapterRow().lastPageRead)
            assertEquals(1_900_000_000_000L, historyReadAt())

            // And reaching the end now really marks it read.
            bridge.saveProgress(
                ReaderProgress(
                    sourceId,
                    summary.url,
                    chapter.url,
                    pageIndex = pages - 1,
                    pageCount = pages,
                    updatedAt = 1_900_000_001_000L,
                ),
            )
            assertEquals(true, chapterRow().read)
            assertNotNull(historyReadAt())
        } finally {
            data.close()
        }
    }
}
