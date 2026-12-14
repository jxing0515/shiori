package app.shiori.desktop.data

import app.shiori.ui.data.HistoryStore
import app.shiori.ui.model.HistoryEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import shiori.log.JvmLog
import shiori.log.JvmLogLevel
import tachiyomi.data.ShioriDataLayer
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga

/**
 * History ("历史") on top of the T3 database — T10.
 *
 * Uses the existing `HistoryRepository.getHistory(...)` query, which already returns **one row
 * per manga** (the view keeps only the chapter with the newest `last_read`), ordered newest
 * first. The adapter adds only what the UI needs and the query does not carry: the manga's
 * source/url (for opening the detail screen) and the chapter name.
 *
 * Deletion semantics come from the repository, not invented here:
 *  - single/selected delete -> `resetHistory(ids)` (clears `last_read`; chapter reading progress
 *    is untouched — upstream behavior);
 *  - clear all -> `deleteAllHistory()`.
 *
 * The flow is re-read after each mutation for the same reason as [SqlLibraryStore]: JDBC query
 * listeners differ per driver version, and an explicit reload makes the change observable (and
 * testable) immediately.
 */
class SqlHistoryStore(
    private val data: ShioriDataLayer,
    private val scope: CoroutineScope,
) : HistoryStore {

    private val historyRepository = data.historyRepository
    private val mangaRepository = data.mangaRepository
    private val chapterRepository = data.chapterRepository

    private val state = MutableStateFlow<List<HistoryEntry>>(emptyList())

    override val entries: StateFlow<List<HistoryEntry>> = state.asStateFlow()

    init {
        scope.launch { runCatching { refresh() }.onFailure { log("initial load", it) } }
    }

    override suspend fun refresh() = withContext(Dispatchers.IO) {
        val rows = historyRepository.getHistory(
            query = "",
            unfinishedManga = null,
            unfinishedChapter = null,
            nonLibraryEntries = null,
        ).first()

        val mangaCache = HashMap<Long, Manga?>()
        val chapterCache = HashMap<Long, Chapter?>()

        state.value = rows
            .sortedByDescending { it.readAt?.time ?: 0L }
            .mapNotNull { row ->
                val manga = mangaCache.getOrPut(row.mangaId) {
                    runCatching { mangaRepository.getMangaById(row.mangaId) }
                        .onFailure { log("manga ${row.mangaId}", it) }
                        .getOrNull()
                } ?: return@mapNotNull null

                val chapter = chapterCache.getOrPut(row.chapterId) {
                    runCatching { chapterRepository.getChapterById(row.chapterId) }
                        .onFailure { log("chapter ${row.chapterId}", it) }
                        .getOrNull()
                }

                HistoryEntry(
                    id = row.id,
                    mangaId = row.mangaId,
                    sourceId = manga.source.toString(),
                    mangaUrl = manga.url,
                    title = row.title,
                    chapterName = chapter?.name ?: chapterNumberLabel(row.chapterNumber),
                    readAt = row.readAt?.time ?: 0L,
                    thumbnailUrl = row.coverData.url ?: manga.thumbnailUrl,
                    coverSeed = manga.title.hashCode(),
                    read = row.read,
                    lastPageRead = row.lastPageRead,
                )
            }
    }

    override suspend fun delete(historyIds: List<Long>) = withContext(Dispatchers.IO) {
        if (historyIds.isNotEmpty()) {
            historyRepository.resetHistory(historyIds)
        }
        refresh()
    }

    override suspend fun clearAll() = withContext(Dispatchers.IO) {
        historyRepository.deleteAllHistory()
        refresh()
    }

    private fun chapterNumberLabel(chapterNumber: Double): String =
        if (chapterNumber > -1.0) {
            if (chapterNumber % 1.0 == 0.0) "第 ${chapterNumber.toInt()} 话" else "第 $chapterNumber 话"
        } else {
            "未知章节"
        }

    private fun log(action: String, error: Throwable) {
        JvmLog.log(
            JvmLogLevel.ERROR.priority,
            "SqlHistoryStore",
            "history $action failed: ${error::class.java.simpleName}: ${error.message}",
        )
    }
}
