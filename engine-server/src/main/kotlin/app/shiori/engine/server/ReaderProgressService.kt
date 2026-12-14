package app.shiori.engine.server

import app.shiori.desktop.ShioriEngine
import app.shiori.desktop.source.SourceKeys
import app.shiori.ui.reader.ReaderProgress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * T55: reading progress at the HTTP edge.
 *
 * **Write** goes through the engine's own reader seam — [app.shiori.ui.reader.ReaderProgressStore],
 * i.e. `ReaderDataBridge.saveProgress` (`Chapter.lastPageRead`, `Chapter.read` at the last page and
 * the `history` row). The server does not open a second database or invent extra columns; the
 * Compose reader and this HTTP reader therefore write exactly the same three records.
 *
 * **Read** answers from those same chapter rows, which is what makes the response honest:
 *
 *  - `saved` is only true when the row was read back and holds the requested index — a missing row
 *    (detail never decorated), or a write suppressed by incognito mode, answers `saved=false`
 *    instead of echoing the request;
 *  - [state] is used by `GET /api/reader/pages` so reopening a chapter resumes at the stored page;
 *    `null` (no row) is a distinct answer and the reader starts at page 1.
 *
 * The read uses the repositories directly because `ReaderProgressStore.loadProgress` cannot express
 * the two things the protocol needs (it returns `null` both for "no row" and for `lastPageRead=0`,
 * and it does not carry `Chapter.read`). It is a read of the same database the writer writes, not a
 * parallel source of truth.
 */
internal class ReaderProgressService(private val engine: ShioriEngine) {

    /** The chapter row's persisted state, or `null` when the manga/chapter has no row. */
    suspend fun state(sourceId: String, mangaUrl: String, chapterUrl: String): WireChapterReadingState? =
        withContext(Dispatchers.IO) { chapterRow(sourceId, mangaUrl, chapterUrl) }

    /**
     * Writes the position through [ReaderProgressStore.saveProgress] and then reads the row back.
     *
     * Validation (400 `bad_parameter`) happens before the write: a negative index or an index at or
     * past a known `pageCount` is a client bug, and silently clamping it would make the UI believe a
     * position was stored that the reader never displayed.
     */
    suspend fun save(
        request: WireReaderProgressRequest,
        sourceId: String,
    ): WireReaderProgressResponse {
        val mangaUrl = request.effectiveMangaUrl
        val chapterUrl = request.effectiveChapterUrl
        val pageIndex = request.pageIndex
        val pageCount = request.pageCount

        if (pageIndex < 0) {
            throw HttpError(400, "bad_parameter", "pageIndex 从 0 开始，收到：$pageIndex")
        }
        if (pageCount < 0) {
            throw HttpError(400, "bad_parameter", "pageCount 不能为负：$pageCount")
        }
        if (pageCount > 0 && pageIndex >= pageCount) {
            throw HttpError(
                400,
                "bad_parameter",
                "pageIndex 必须小于 pageCount（收到 pageIndex=$pageIndex, pageCount=$pageCount）",
            )
        }

        engine.progressStore.saveProgress(
            ReaderProgress(
                sourceId = sourceId,
                mangaUrl = mangaUrl,
                chapterUrl = chapterUrl,
                pageIndex = pageIndex,
                pageCount = pageCount,
            ),
        )

        val row = chapterRow(sourceId, mangaUrl, chapterUrl)
        return WireReaderProgressResponse(
            sourceId = sourceId,
            mangaUrl = mangaUrl,
            chapterUrl = chapterUrl,
            pageIndex = pageIndex,
            pageCount = pageCount,
            saved = row != null && row.pageIndex == pageIndex,
            chapterRead = row?.read == true,
            lastPageRead = row?.pageIndex,
        )
    }

    private suspend fun chapterRow(
        sourceId: String,
        mangaUrl: String,
        chapterUrl: String,
    ): WireChapterReadingState? = withContext(Dispatchers.IO) {
        val manga = engine.data.mangaRepository
            .getMangaByUrlAndSourceId(mangaUrl, SourceKeys.of(sourceId))
            ?: return@withContext null
        val chapter = engine.data.chapterRepository
            .getChapterByUrlAndMangaId(chapterUrl, manga.id)
            ?: return@withContext null
        WireChapterReadingState(
            pageIndex = chapter.lastPageRead.toInt().coerceAtLeast(0),
            read = chapter.read,
        )
    }
}
