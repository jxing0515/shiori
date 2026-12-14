package app.shiori.desktop.data

import app.shiori.ui.data.UpdatesStore
import app.shiori.ui.model.UpdateEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import shiori.log.JvmLog
import shiori.log.JvmLogLevel
import tachiyomi.data.ShioriDataLayer

/**
 * Updates ("更新") on top of the T3 database — T10.
 *
 * Reads the shelf through the existing `MangaRepository.getLibraryManga()` result: each row
 * already carries `latestUpload` (newest chapter `date_upload`) and `unreadCount`, so this needs
 * no new table and no new query. Mangas without any fetched chapter (`latestUpload == 0`) are
 * omitted — "no chapters yet" is not an update, and the empty state explains how to populate it.
 *
 * Sorting is newest first at the store level and re-applied by the screen when grouping by day.
 */
class SqlUpdatesStore(
    private val data: ShioriDataLayer,
    private val scope: CoroutineScope,
) : UpdatesStore {

    private val mangaRepository = data.mangaRepository
    private val state = MutableStateFlow<List<UpdateEntry>>(emptyList())

    override val entries: StateFlow<List<UpdateEntry>> = state.asStateFlow()

    init {
        scope.launch { runCatching { refresh() }.onFailure { log("initial load", it) } }
    }

    override suspend fun refresh() = withContext(Dispatchers.IO) {
        state.value = mangaRepository.getLibraryManga()
            .filter { it.latestUpload > 0L }
            .map { library ->
                val manga = library.manga
                UpdateEntry(
                    mangaId = manga.id,
                    sourceId = manga.source.toString(),
                    mangaUrl = manga.url,
                    title = manga.title,
                    latestUpload = library.latestUpload,
                    unreadCount = library.unreadCount.coerceAtLeast(0L).toInt(),
                    chapterCount = library.totalChapters.toInt(),
                    lastReadAt = library.lastRead,
                    thumbnailUrl = manga.thumbnailUrl,
                    coverSeed = manga.title.hashCode(),
                )
            }
            .sortedByDescending { it.latestUpload }
    }

    private fun log(action: String, error: Throwable) {
        JvmLog.log(
            JvmLogLevel.ERROR.priority,
            "SqlUpdatesStore",
            "updates $action failed: ${error::class.java.simpleName}: ${error.message}",
        )
    }
}
