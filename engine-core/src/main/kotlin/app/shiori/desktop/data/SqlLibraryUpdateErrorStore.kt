package app.shiori.desktop.data

import app.shiori.sourcehost.api.SourceHostApi
import app.shiori.ui.data.LibraryUpdateErrorStore
import app.shiori.ui.model.LibraryUpdateFailure
import app.shiori.ui.model.LibraryUpdateFailureReason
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

/**
 * T26 — 更新失败列表 over the tables upstream already has.
 *
 * Read path: `libraryUpdateErrorView` (joins favourite mangas) → message row by id → source name
 * from the extension host. The view filters to favourites, so an error row cannot outlive the
 * shelf membership (the runner also cleans those up).
 *
 * Write path is the runner's job (`SqlLibraryUpdateRunner`); this store only deletes rows the user
 * dismisses. Nothing is cached beyond the last [refresh]: the screen re-reads after each check.
 */
class SqlLibraryUpdateErrorStore(
    private val data: ShioriDataLayer,
    private val host: SourceHostApi,
    private val scope: CoroutineScope,
) : LibraryUpdateErrorStore {

    private val state = MutableStateFlow<List<LibraryUpdateFailure>>(emptyList())

    override val errors: StateFlow<List<LibraryUpdateFailure>> = state.asStateFlow()

    init {
        scope.launch { runCatching { refresh() }.onFailure { log("initial load", it) } }
    }

    override suspend fun refresh() = withContext(Dispatchers.IO) {
        val rows = data.libraryUpdateErrorWithRelationsRepository.subscribeAll().first()
        val messages = data.libraryUpdateErrorMessageRepository.getAll().associate { it.id to it.message }
        val sourceNames = sourceNames()

        state.value = rows.mapNotNull { row ->
            val message = messages[row.messageId] ?: return@mapNotNull null
            val sourceId = row.mangaSource.toString()
            val manga = runCatching { data.mangaRepository.getMangaById(row.mangaId) }.getOrNull()
            LibraryUpdateFailure(
                errorId = row.errorId,
                mangaId = row.mangaId,
                mangaTitle = row.mangaTitle,
                mangaUrl = manga?.url,
                sourceId = sourceId,
                sourceName = sourceNames[sourceId] ?: sourceId,
                reason = LibraryUpdateFailureReason.fromMessage(message),
                message = message,
                // `libraryUpdateError.last_update` is written with `strftime('%s', 'now')` (seconds).
                lastUpdate = row.lastUpdate * 1_000L,
                thumbnailUrl = row.mangaThumbnail,
                coverSeed = row.mangaTitle.hashCode(),
            )
        }.sortedByDescending { it.lastUpdate }
    }

    override suspend fun delete(errorIds: List<Long>) {
        if (errorIds.isEmpty()) return
        withContext(Dispatchers.IO) {
            runCatching { data.libraryUpdateErrorRepository.delete(errorIds) }
                .onFailure { log("delete $errorIds", it) }
        }
        refresh()
    }

    override suspend fun clear() {
        withContext(Dispatchers.IO) {
            runCatching { data.libraryUpdateErrorRepository.deleteAll() }
                .onFailure { log("clear", it) }
        }
        refresh()
    }

    /**
     * `source` id -> display name, from the same host the checker uses. When the host is down (the
     * most common failure!), the caller falls back to the numeric id instead of hiding the row.
     */
    private suspend fun sourceNames(): Map<String, String> = runCatching {
        host.listSources().associate { dto ->
            dto.id to dto.displayName.ifBlank { dto.name }.ifBlank { dto.id }
        }
    }.getOrElse {
        log("resolve source names", it)
        emptyMap()
    }

    private fun log(action: String, error: Throwable) {
        JvmLog.log(
            JvmLogLevel.WARN.priority,
            "SqlLibraryUpdateErrorStore",
            "library update errors $action failed: ${error::class.java.simpleName}: ${error.message}",
        )
    }
}
