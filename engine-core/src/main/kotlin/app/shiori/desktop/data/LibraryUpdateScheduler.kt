package app.shiori.desktop.data

import app.shiori.desktop.settings.ScheduledUpdateSettings
import app.shiori.ui.data.LibraryUpdateRunner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import shiori.log.JvmLog
import shiori.log.JvmLogLevel

/**
 * T42 — periodic library update check, the desktop replacement for Komikku's WorkManager job
 * (`LibraryUpdateJob.setupTask` → `PeriodicWorkRequest`, 10 min flex; `komikku/.../LibraryUpdateJob.kt:796-845`).
 *
 * Behaviour (all times are epoch millis from the injected [clock], so tests run on virtual time):
 *
 *  1. **Startup delay** — when enabled and nothing is persisted yet, the first run is scheduled
 *     [startupDelayMillis] after start (default 2 min). Komikku hands the periodic job to
 *     WorkManager, which decides when it first executes; the desktop port makes that grace period
 *     explicit so a check never races the extension host coming up.
 *  2. **Persisted schedule** — the next run time lives in
 *     [ScheduledUpdateSettings.KEY_NEXT_RUN_AT]; a restart honours the remaining time instead of
 *     resetting the countdown, and an overdue time runs as soon as the scheduler starts (the check
 *     was missed while the app was closed).
 *  3. **Periodicity** — after a check finishes, the next run is `finishedAt + interval`;
 *     fixed-delay (not fixed-rate), so a slow check never causes a catch-up burst.
 *  4. **Live settings** — disabling stops scheduling immediately and enabling starts it again
 *     within the same process: the loop waits on [ScheduledUpdateSettings.state], so no restart
 *     is needed. An interval change applies from the next scheduled run.
 *  5. **No stacking** — the loop awaits each check before scheduling the next one; a check that
 *     already ran counts as this tick (next = finish + interval), so ticks that came due during a
 *     long check do not pile up.
 *  6. **Shared with manual checks** — the loop calls the same [LibraryUpdateRunner] the manual
 *     "检查更新" button uses. `SqlLibraryUpdateRunner` single-flights concurrent calls (reusing the
 *     in-flight result), so a manual check and a scheduled check can never hit the sources at the
 *     same time.
 *
 * The scheduled path writes failures through that same runner, i.e. into T26's
 * `library_update_error` / `library_update_error_message` tables ("更新失败列表"), not into a
 * second store.
 */
class LibraryUpdateScheduler(
    private val settings: ScheduledUpdateSettings,
    private val runner: LibraryUpdateRunner,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
    private val startupDelayMillis: Long = DEFAULT_STARTUP_DELAY_MILLIS,
) : AutoCloseable {

    private var job: Job? = null

    /** Starts the periodic loop; idempotent (calling twice does not create a second loop). */
    @Synchronized
    fun start() {
        if (job?.isActive == true) return
        val schedule = settings.snapshot()
        log(
            JvmLogLevel.INFO,
            "scheduler started: enabled=${schedule.enabled} intervalHours=${schedule.intervalHours} " +
                "nextRunAt=${schedule.nextRunAt} startupDelay=${startupDelayMillis}ms",
        )
        job = scope.launch { loop() }
    }

    override fun close() {
        val running = job ?: return
        job = null
        running.cancel()
    }

    /**
     * Cancels the loop and waits until it has fully unwound, including the cancellation path that
     * persists the next run time. Tests use this so that write cannot outlive the test's data
     * directory; production shutdown uses [close].
     */
    suspend fun stop() {
        val running = job ?: return
        job = null
        running.cancelAndJoin()
    }

    // --- internals ---------------------------------------------------------------------------

    private suspend fun loop() {
        while (currentCoroutineContext().isActive) {
            var schedule = settings.snapshot()
            if (!schedule.enabled) {
                // Nothing to do until the switch is turned back on; this is a flow, not a poll, so
                // re-enabling takes effect without restarting the process.
                settings.state.first { it.enabled }
                schedule = settings.snapshot()
            }
            if (schedule.nextRunAt <= 0L) {
                // Fresh install or first enable: first check after the startup delay.
                settings.saveNextRunAt(clock() + startupDelayMillis)
                continue
            }

            val target = schedule.nextRunAt
            val remaining = target - clock()
            if (remaining > 0L && waitForScheduleChange(target, remaining)) {
                // Disabled or rescheduled while waiting; the next iteration re-reads the state.
                continue
            }

            // Re-read: the schedule may have changed exactly as the timer fired.
            val current = settings.snapshot()
            if (!current.enabled || current.nextRunAt != target) continue

            runScheduledCheck()
        }
    }

    /**
     * Waits until [target] is due. Returns `true` when the wait ended because the schedule changed
     * (disable / new next-run), `false` when the target time was reached.
     */
    private suspend fun waitForScheduleChange(target: Long, timeoutMillis: Long): Boolean {
        val changed = withTimeoutOrNull(timeoutMillis) {
            settings.state.first { !it.enabled || it.nextRunAt != target }
        }
        return changed != null
    }

    private suspend fun runScheduledCheck() {
        log(
            JvmLogLevel.INFO,
            "scheduled library update starting (nextRunAt was ${settings.snapshot().nextRunAt})",
        )
        try {
            val outcome = runner.checkLibrary()
            log(
                JvmLogLevel.INFO,
                "scheduled library update finished: checked=${outcome.mangaChecked} " +
                    "updated=${outcome.mangaUpdated} newChapters=${outcome.newChapters} " +
                    "failed=${outcome.failed} skipped=${outcome.skipped}",
            )
        } catch (e: CancellationException) {
            // Process shutting down: persist the next run so the restart resumes from here.
            persistSchedule()
            throw e
        } catch (t: Throwable) {
            // The whole check could not start (per-manga failures already went to the error
            // tables inside the runner). Never let this kill the loop.
            log(
                JvmLogLevel.WARN,
                "scheduled library update failed: ${t::class.java.simpleName}: ${t.message}",
            )
        }
        persistSchedule()
    }

    private suspend fun persistSchedule() {
        withContext(NonCancellable) {
            val finishedAt = clock()
            settings.saveLastRunAt(finishedAt)
            if (settings.snapshot().enabled) {
                settings.saveNextRunAt(finishedAt + settings.intervalMillis())
            } else {
                // Disabled while the check was running: stay parked until re-enabled.
                settings.saveNextRunAt(0L)
            }
        }
    }

    private fun log(level: JvmLogLevel, message: String) {
        JvmLog.log(level.priority, TAG, message)
    }

    companion object {
        private const val TAG = "LibraryUpdateScheduler"

        /** Startup grace: the host/extension process gets time to come up before the first check. */
        const val DEFAULT_STARTUP_DELAY_MILLIS: Long = 2L * 60L * 1000L
    }
}
