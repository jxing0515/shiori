package app.shiori.desktop.data

import app.shiori.sourcehost.api.SourceHostApi
import app.shiori.ui.data.LibraryUpdateRunner
import app.shiori.ui.model.LibraryUpdateFailureReason
import app.shiori.ui.model.LibraryUpdateOutcome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import tachiyomi.data.ShioriDataLayer
import tachiyomi.data.updates.MangaUpdateEntry
import tachiyomi.data.updates.MangaUpdateStatus
import tachiyomi.domain.libraryUpdateError.model.LibraryUpdateError
import tachiyomi.domain.libraryUpdateErrorMessage.model.LibraryUpdateErrorMessage

/**
 * "检查更新" on top of T11's one-shot library checker — T10, extended in T26.
 *
 * The checker is per-manga try/catch (one broken extension never aborts the batch); this adapter
 * reshapes its report for the UI and keeps the failure reasons.
 *
 * T26 adds upstream's persistence step (`LibraryUpdateJob.writeErrorToDB` /
 * `clearErrorFromDB`): every failed manga is written to `library_update_error` with a
 * deduplicated message row, and every manga that succeeded has its stale error row removed.
 * That is what makes 更新失败列表 real rather than a one-shot snackbar — the list is read from
 * the database and survives a restart.
 *
 * Message text is `<reason.label>：<detail>`; [LibraryUpdateFailureReason] is the shared codec so
 * the UI can group by reason without parsing exception text. Nothing here touches Android.
 *
 * ## One check at a time (manual + scheduled)
 *
 * T42's [LibraryUpdateScheduler] calls this same runner, so two callers can meet here: the manual
 * "检查更新" button and a scheduled tick. [checkLibrary] single-flights them — the first caller
 * runs the check, concurrent callers await that same result instead of starting a second pass over
 * the sources. That covers both "user clicks while the timer fired" and a double manual click.
 */
class SqlLibraryUpdateRunner(
    private val data: ShioriDataLayer,
    private val host: SourceHostApi,
) : LibraryUpdateRunner {

    private val gate = Mutex()

    /** Non-null while a check is running; concurrent callers join it instead of stacking. */
    private var inFlight: CompletableDeferred<LibraryUpdateOutcome>? = null

    override suspend fun checkLibrary(): LibraryUpdateOutcome {
        val (pending, owner) = gate.withLock {
            val running = inFlight
            if (running != null) {
                running to false
            } else {
                CompletableDeferred<LibraryUpdateOutcome>().also { inFlight = it } to true
            }
        }
        if (!owner) return pending.await()

        return try {
            val outcome = withContext(Dispatchers.IO) { runCheck() }
            pending.complete(outcome)
            outcome
        } catch (t: Throwable) {
            pending.completeExceptionally(t)
            throw t
        } finally {
            gate.withLock { inFlight = null }
        }
    }

    private suspend fun runCheck(): LibraryUpdateOutcome {
        val report = data.libraryUpdateChecker(host).checkLibrary()
        persistErrors(report.entries)

        val failures = report.entries
            .filter { it.status.toFailureReason(it.error) != null }
            .map { entry ->
                val reason = entry.status.toFailureReason(entry.error)!!
                buildString {
                    append(entry.title)
                    append("：")
                    append(reason.label)
                    entry.error?.takeIf { it.isNotBlank() }?.let {
                        append(" (")
                        append(it)
                        append(')')
                    }
                }
            }

        return LibraryUpdateOutcome(
            mangaChecked = report.mangaChecked,
            mangaUpdated = report.mangaUpdated,
            newChapters = report.newChapters,
            updatedChapters = report.updatedChapters,
            failed = report.failed,
            skipped = report.skipped,
            durationMillis = report.durationMillis,
            failureSummaries = failures.take(MAX_SUMMARY_LINES),
        )
    }

    /**
     * Mirrors upstream's per-manga error bookkeeping:
     *  - errors of mangas that are no longer on the shelf are dropped
     *    (`cleanUnrelevantMangaErrors`);
     *  - a manga that answered successfully loses its old error row;
     *  - a manga that failed gets `(mangaId, messageId)` upserted (one row per manga).
     */
    private suspend fun persistErrors(entries: List<MangaUpdateEntry>) {
        runCatching { data.libraryUpdateErrorRepository.cleanUnrelevantMangaErrors() }

        for (entry in entries) {
            val reason = entry.status.toFailureReason(entry.error)
            if (reason == null) {
                runCatching {
                    data.libraryUpdateErrorRepository.deleteMangaError(listOf(entry.mangaId))
                }
                continue
            }
            runCatching {
                val messageId = data.libraryUpdateErrorMessageRepository.insert(
                    LibraryUpdateErrorMessage(
                        id = -1L,
                        message = reason.messageFor(entry.error),
                    ),
                )
                data.libraryUpdateErrorRepository.upsert(
                    LibraryUpdateError(
                        id = -1L,
                        mangaId = entry.mangaId,
                        messageId = messageId,
                    ),
                )
            }
        }
    }

    /** `null` = this entry is not a failure. */
    private fun MangaUpdateStatus.toFailureReason(error: String?): LibraryUpdateFailureReason? = when (this) {
        MangaUpdateStatus.UPDATED, MangaUpdateStatus.NO_CHANGES -> null
        MangaUpdateStatus.SOURCE_UNAVAILABLE -> LibraryUpdateFailureReason.SOURCE_UNAVAILABLE
        MangaUpdateStatus.MANGA_GONE -> LibraryUpdateFailureReason.MANGA_GONE
        MangaUpdateStatus.FAILED -> if (isNetworkError(error)) {
            LibraryUpdateFailureReason.NETWORK
        } else {
            LibraryUpdateFailureReason.UNKNOWN
        }
    }

    /**
     * The checker already collapses everything that is not a 404 into `FAILED`. The coarsest
     * useful split for the user is network vs everything else, based on the message the host
     * humanised (no HTTP internals are invented here).
     */
    private fun isNetworkError(message: String?): Boolean {
        val text = message?.lowercase() ?: return true
        return NETWORK_MARKERS.any { text.contains(it) }
    }

    private companion object {
        /** Keep the inline summary short; the full report is in the log. */
        const val MAX_SUMMARY_LINES = 3

        val NETWORK_MARKERS = listOf(
            "timeout",
            "timed out",
            "connect",
            "connection",
            "network",
            "unreachable",
            "socket",
            "dns",
            "ssl",
            "io error",
            "ioexception",
            "http 5",
            "host",
        )
    }
}
