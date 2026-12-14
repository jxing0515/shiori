package app.shiori.ui.screens

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Selection state for the History tab, hoisted to the app shell for one reason: the shell owns
 * the `Esc` key handler, and "Esc exits multi-select before it leaves the tab" is upstream
 * behavior (`HistoryScreen`'s back handling). Kept as a tiny mutable state holder so the screen
 * stays a pure function of state + callbacks.
 */
class HistorySelectionState {
    var selecting: Boolean by mutableStateOf(false)
        private set

    var selectedIds: Set<Long> by mutableStateOf(emptySet())
        private set

    val count: Int get() = selectedIds.size

    fun enter(historyId: Long) {
        selecting = true
        selectedIds = setOf(historyId)
    }

    fun toggle(historyId: Long) {
        selectedIds = if (historyId in selectedIds) {
            selectedIds - historyId
        } else {
            selectedIds + historyId
        }
    }

    fun selectAll(ids: Collection<Long>) {
        selectedIds = ids.toSet()
    }

    fun exit() {
        selecting = false
        selectedIds = emptySet()
    }
}
