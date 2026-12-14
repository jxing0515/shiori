package app.shiori.ui.data

import app.shiori.ui.model.HistoryEntry
import app.shiori.ui.model.LibraryUpdateOutcome
import app.shiori.ui.model.UpdateEntry
import kotlinx.coroutines.flow.StateFlow

/**
 * History ("历史") seam — T10.
 *
 * Backed by T3's `HistoryRepository` through a desktop adapter (no new storage): one row per
 * manga, newest read first. Deletion is the repository's semantics, not the UI's:
 * `resetHistory(ids)` clears `last_read` for the given history rows, `deleteAllHistory()` drops
 * every row — reading progress on chapters is not touched by either.
 */
interface HistoryStore {
    val entries: StateFlow<List<HistoryEntry>>

    /** Re-reads the history view (pull-to-refresh / tab entry). */
    suspend fun refresh()

    suspend fun delete(historyIds: List<Long>)

    suspend fun clearAll()
}

/**
 * Updates ("更新") seam — T10.
 *
 * Reads the shelf from the existing `MangaRepository.getLibraryManga()` result (so it needs no
 * extra table): one row per shelf manga, sorted by the newest chapter timestamp. Source-side
 * checking is a separate, explicit action ([LibraryUpdateRunner]).
 */
interface UpdatesStore {
    val entries: StateFlow<List<UpdateEntry>>

    /** Re-reads the shelf (after a check, after pull-to-refresh, on tab entry). */
    suspend fun refresh()
}

/**
 * Manual "check for updates" seam — T11's `LibraryUpdateChecker` behind a UI-shaped interface.
 *
 * The screen owns the waiting state; the runner owns the repository/host wiring. Implementations
 * must not throw for individual manga failures (the checker already isolates them), but a thrown
 * exception means the whole check could not start and is rendered as an error.
 */
interface LibraryUpdateRunner {
    suspend fun checkLibrary(): LibraryUpdateOutcome
}
