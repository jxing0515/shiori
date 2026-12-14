package app.shiori.ui.data

import app.shiori.ui.model.LibraryUpdateFailure
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * T26 — 更新失败列表 seam.
 *
 * Backed by the tables upstream already has: `library_update_error` (one row per manga) and
 * `library_update_error_message` (deduplicated reason text). Nothing new is invented:
 *
 *  - the manual check writes/clears rows through the same repositories
 *    (`SqlLibraryUpdateRunner`, mirroring `LibraryUpdateJob.writeErrorToDB` / `clearErrorFromDB`);
 *  - this seam only reads the joined view and maps it to UI rows, and deletes rows the user
 *    dismisses.
 *
 * The flow is a `StateFlow` so the Updates tab can show "N 本更新失败" without polling and the
 * failure screen repaints when a check finishes.
 */
interface LibraryUpdateErrorStore {
    val errors: StateFlow<List<LibraryUpdateFailure>>

    /** Re-reads the error view (after a check, on screen entry, after a delete). */
    suspend fun refresh()

    /** Removes the given `library_update_error` rows (the message rows stay deduplicated). */
    suspend fun delete(errorIds: List<Long>)

    /** Removes every error row. */
    suspend fun clear()

    companion object {
        /** Preview/test default: an empty list, writes are no-ops. */
        val Unavailable: LibraryUpdateErrorStore = object : LibraryUpdateErrorStore {
            private val empty = MutableStateFlow<List<LibraryUpdateFailure>>(emptyList())
            override val errors: StateFlow<List<LibraryUpdateFailure>> = empty.asStateFlow()
            override suspend fun refresh() = Unit
            override suspend fun delete(errorIds: List<Long>) = Unit
            override suspend fun clear() = Unit
        }
    }
}

/** In-memory implementation for previews and UI tests (the desktop runtime uses SQL). */
class InMemoryLibraryUpdateErrorStore(
    initial: List<LibraryUpdateFailure> = emptyList(),
) : LibraryUpdateErrorStore {

    private val state = MutableStateFlow(initial)
    override val errors: StateFlow<List<LibraryUpdateFailure>> = state.asStateFlow()

    /** Every delete call, newest last (test observability). */
    val deletedIds = mutableListOf<List<Long>>()

    var clearCalls: Int = 0
        private set

    override suspend fun refresh() = Unit

    override suspend fun delete(errorIds: List<Long>) {
        deletedIds += errorIds
        state.value = state.value.filterNot { it.errorId in errorIds }
    }

    override suspend fun clear() {
        clearCalls++
        state.value = emptyList()
    }
}

// T42: `UpdatesReportState` (Compose `mutableStateOf`) deliberately stayed in :ui-shiori —
// file `app/shiori/ui/data/UpdatesReportState.kt`. It is presentation state, not a seam/DTO.
