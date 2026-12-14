package app.shiori.ui.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.shiori.ui.model.LibraryUpdateOutcome

/**
 * T26 — the last check's summary, hoisted out of the Updates screen.
 *
 * The summary must be closable *and not pop back* when the user switches tabs: keeping it in the
 * screen's `remember` would recreate it on every tab entry. The app shell owns one instance (like
 * `HistorySelectionState`), a new check replaces the report, and dismissing hides that report for
 * the rest of the session. Nothing is persisted — a restart has no report to show, which is the
 * honest state (no fake "unread summary").
 *
 * T42: this class stayed in :ui-shiori while its sibling seam
 * ([LibraryUpdateErrorStore], in `:engine-api`) moved out — it holds Compose `mutableStateOf`
 * values, i.e. it is presentation state. The file was split, not renamed away: same package.
 */
class UpdatesReportState {

    /** The report to render, or `null` when there is none / it was closed. */
    var visibleReport: LibraryUpdateOutcome? by mutableStateOf(null)
        private set

    /** True once a recorded report was closed. A new [record] opens a new summary. */
    var isDismissed: Boolean by mutableStateOf(false)
        private set

    /** Records a finished check and (re)opens the summary. */
    fun record(outcome: LibraryUpdateOutcome) {
        visibleReport = outcome
        isDismissed = false
    }

    /** Closes the current summary; the next check opens a new one. */
    fun dismiss() {
        visibleReport = null
        isDismissed = true
    }
}
