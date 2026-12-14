package app.shiori.desktop.data

import app.shiori.desktop.settings.ScheduledUpdateSettings
import app.shiori.ui.data.LibraryUpdateRunner
import app.shiori.ui.model.LibraryUpdateOutcome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.core.common.preference.JvmPreferenceStore
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * T42 — periodic library update scheduler, on virtual time.
 *
 * The scheduler takes its clock (`testScheduler.currentTime`) and runs in `backgroundScope`, so
 * `advanceTimeBy` moves days of schedule in milliseconds; nothing here waits for a real interval.
 * The runner is a recording fake, which makes every tick observable and lets a tick stay "in
 * flight" while the test advances additional intervals (the stacking case).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LibraryUpdateSchedulerTest {

    // --- settings -----------------------------------------------------------------------------

    @Test
    fun `defaults are disabled with a 24 hour interval and persist across a settings instance`(@TempDir dir: File) {
        val settings = ScheduledUpdateSettings(prefStore(dir))

        // Aligned with Komikku's "never" default (interval 0): nothing is scheduled and no check
        // can run until the switch is turned on explicitly.
        assertEquals(false, settings.snapshot().enabled)
        assertEquals(24, settings.snapshot().intervalHours)
        assertEquals(0L, settings.snapshot().nextRunAt)
        assertEquals(0L, settings.snapshot().lastRunAt)

        settings.setEnabled(true)
        settings.setIntervalHours(6)
        settings.saveNextRunAt(1_234L)
        settings.saveLastRunAt(999L)

        val reopened = ScheduledUpdateSettings(prefStore(dir))
        assertEquals(
            ScheduledUpdateSettings.Schedule(enabled = true, intervalHours = 6, nextRunAt = 1_234L, lastRunAt = 999L),
            reopened.snapshot(),
        )
        val raw = File(dir, "config/preferences.json").readText(Charsets.UTF_8)
        assertTrue(raw.contains(ScheduledUpdateSettings.KEY_INTERVAL_HOURS), raw)
        assertTrue(raw.contains(ScheduledUpdateSettings.KEY_NEXT_RUN_AT), raw)
    }

    @Test
    fun `default disabled schedule stays unscheduled and never runs`(@TempDir dir: File) = runTest {
        val settings = ScheduledUpdateSettings(prefStore(dir))
        val runner = RecordingRunner()
        val scheduler = scheduler(settings, runner, startupDelayMillis = MINUTE)
        scheduler.start()
        runCurrent()

        assertEquals(0L, settings.snapshot().nextRunAt, "default off must not persist a next run")

        // Two days of virtual time: an enabled schedule would have fired twice by now.
        advanceTimeBy(48 * HOUR)
        runCurrent()

        assertEquals(0L, settings.snapshot().nextRunAt)
        assertEquals(0L, settings.snapshot().lastRunAt)
        assertEquals(0, runner.calls.get(), "a default (disabled) schedule never runs a check")

        scheduler.stop()
    }

    @Test
    fun `interval is clamped to the supported range`(@TempDir dir: File) {
        val settings = ScheduledUpdateSettings(prefStore(dir))
        settings.setIntervalHours(0)
        assertEquals(ScheduledUpdateSettings.MIN_INTERVAL_HOURS, settings.snapshot().intervalHours)
        settings.setIntervalHours(999)
        assertEquals(ScheduledUpdateSettings.MAX_INTERVAL_HOURS, settings.snapshot().intervalHours)
    }

    // --- scheduling ---------------------------------------------------------------------------

    @Test
    fun `first check runs after the startup delay and then once per interval`(@TempDir dir: File) = runTest {
        val settings = ScheduledUpdateSettings(prefStore(dir)).apply {
            setEnabled(true)
            setIntervalHours(1)
        }
        val runner = RecordingRunner()
        val startupDelay = 60_000L
        val scheduler = scheduler(settings, runner, startupDelay)
        scheduler.start()
        runCurrent()

        assertEquals(
            startupDelay,
            settings.snapshot().nextRunAt,
            "the first run is scheduled after the startup delay, not immediately",
        )

        advanceTimeBy(startupDelay - 1_000)
        runCurrent()
        assertEquals(0, runner.calls.get(), "nothing runs before the startup delay")

        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(1, runner.calls.get(), "the delayed first check ran")
        assertEquals(startupDelay, settings.snapshot().lastRunAt)
        assertEquals(
            startupDelay + HOUR,
            settings.snapshot().nextRunAt,
            "the next run is one interval after the check finished",
        )

        val secondRunAt = settings.snapshot().nextRunAt
        advanceTimeBy(secondRunAt - testScheduler.currentTime - 1_000)
        runCurrent()
        assertEquals(1, runner.calls.get(), "nothing runs before the next interval")
        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(2, runner.calls.get(), "the periodic check ran")
        assertEquals(secondRunAt, settings.snapshot().lastRunAt)

        scheduler.stop()
    }

    @Test
    fun `restart honours the persisted next run instead of resetting the countdown`(@TempDir dir: File) = runTest {
        ScheduledUpdateSettings(prefStore(dir)).apply {
            setEnabled(true)
            setIntervalHours(1)
            saveNextRunAt(30 * MINUTE)
        }
        // A new instance on the same preferences file == a process restart.
        val settings = ScheduledUpdateSettings(prefStore(dir))
        val runner = RecordingRunner()
        val scheduler = scheduler(settings, runner, startupDelayMillis = MINUTE)
        scheduler.start()

        // The startup delay is 1 min, so a reset would have run long before the persisted 30 min.
        advanceTimeBy(5 * MINUTE)
        runCurrent()
        assertEquals(0, runner.calls.get(), "the remaining time must be honoured")

        advanceTimeBy(25 * MINUTE - 1_000)
        runCurrent()
        assertEquals(0, runner.calls.get())
        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(1, runner.calls.get(), "the persisted run time fired")
        assertEquals(30 * MINUTE + HOUR, settings.snapshot().nextRunAt)

        scheduler.stop()
    }

    @Test
    fun `an overdue persisted schedule runs as soon as the scheduler starts`(@TempDir dir: File) = runTest {
        ScheduledUpdateSettings(prefStore(dir)).apply {
            setEnabled(true)
            setIntervalHours(1)
            saveNextRunAt(10_000L)
        }
        advanceTimeBy(20_000L) // the app was "off" past the scheduled time
        val settings = ScheduledUpdateSettings(prefStore(dir))
        val runner = RecordingRunner()
        val scheduler = scheduler(settings, runner, startupDelayMillis = MINUTE)
        scheduler.start()
        runCurrent()

        assertEquals(1, runner.calls.get(), "a missed check runs immediately on the next start")
        assertEquals(20_000L + HOUR, settings.snapshot().nextRunAt)

        scheduler.stop()
    }

    @Test
    fun `disabling stops scheduling and re-enabling restarts it without a restart`(@TempDir dir: File) = runTest {
        val settings = ScheduledUpdateSettings(prefStore(dir)).apply {
            setEnabled(false)
            setIntervalHours(1)
        }
        val runner = RecordingRunner()
        val scheduler = scheduler(settings, runner, startupDelayMillis = MINUTE)
        scheduler.start()

        advanceTimeBy(5 * HOUR)
        runCurrent()
        assertEquals(0, runner.calls.get(), "a disabled schedule never fires")

        val enabledAt = testScheduler.currentTime
        settings.setEnabled(true)
        runCurrent()
        assertEquals(
            enabledAt + MINUTE,
            settings.snapshot().nextRunAt,
            "enabling schedules the first run",
        )
        advanceTimeBy(2 * MINUTE)
        runCurrent()
        assertEquals(1, runner.calls.get(), "the re-enabled scheduler ran without a restart")

        settings.setEnabled(false)
        runCurrent()
        assertEquals(0L, settings.snapshot().nextRunAt, "disabling clears the persisted schedule")
        advanceTimeBy(5 * HOUR)
        runCurrent()
        assertEquals(1, runner.calls.get(), "no further runs while disabled")

        settings.setEnabled(true)
        runCurrent()
        advanceTimeBy(2 * MINUTE)
        runCurrent()
        assertEquals(2, runner.calls.get(), "enabling again works in the same process")

        scheduler.stop()
    }

    @Test
    fun `changing the interval replans the next run without a restart`(@TempDir dir: File) = runTest {
        val settings = ScheduledUpdateSettings(prefStore(dir)).apply {
            setEnabled(true)
            setIntervalHours(24)
        }
        val runner = RecordingRunner()
        val scheduler = scheduler(settings, runner, startupDelayMillis = MINUTE)
        scheduler.start()
        runCurrent()
        advanceTimeBy(2 * MINUTE)
        runCurrent()
        assertEquals(1, runner.calls.get())

        val changedAt = testScheduler.currentTime
        settings.setIntervalHours(1)
        runCurrent()
        assertEquals(
            changedAt + MINUTE,
            settings.snapshot().nextRunAt,
            "the changed interval re-plans the next run instead of keeping the 24 h one",
        )

        advanceTimeBy(2 * MINUTE)
        runCurrent()
        assertEquals(2, runner.calls.get())
        assertEquals(
            changedAt + MINUTE + HOUR,
            settings.snapshot().nextRunAt,
            "subsequent runs use the new interval",
        )

        scheduler.stop()
    }

    @Test
    fun `a long check does not stack the ticks that come due while it runs`(@TempDir dir: File) = runTest {
        val settings = ScheduledUpdateSettings(prefStore(dir)).apply {
            setEnabled(true)
            setIntervalHours(1)
        }
        val gate = CompletableDeferred<Unit>()
        val runner = RecordingRunner().apply { this.gate = gate }
        val scheduler = scheduler(settings, runner, startupDelayMillis = 1_000L)
        scheduler.start()
        runCurrent()

        advanceTimeBy(2_000)
        runCurrent()
        assertEquals(1, runner.calls.get(), "first tick started and is now blocked")

        // Five intervals pass while the check is still running: none may start a second check.
        advanceTimeBy(5 * HOUR)
        runCurrent()
        assertEquals(1, runner.calls.get(), "ticks must not stack behind an unfinished check")
        assertEquals(1, runner.maxConcurrent.get())

        gate.complete(Unit)
        runCurrent()
        assertEquals(
            5 * HOUR + 2_000 + HOUR,
            settings.snapshot().nextRunAt,
            "the next run is scheduled from when the long check finished (fixed delay, no catch-up burst)",
        )
        assertEquals(1, runner.calls.get())

        advanceTimeBy(HOUR + 1_000)
        runCurrent()
        assertEquals(2, runner.calls.get(), "the schedule continues after the long check")

        scheduler.stop()
    }

    // --- helpers ------------------------------------------------------------------------------

    private fun TestScope.scheduler(
        settings: ScheduledUpdateSettings,
        runner: LibraryUpdateRunner,
        startupDelayMillis: Long,
    ): LibraryUpdateScheduler = LibraryUpdateScheduler(
        settings = settings,
        runner = runner,
        scope = backgroundScope,
        clock = { testScheduler.currentTime },
        startupDelayMillis = startupDelayMillis,
    )

    private fun prefStore(dir: File): JvmPreferenceStore =
        JvmPreferenceStore(File(dir, "config/preferences.json"))

    private class RecordingRunner : LibraryUpdateRunner {
        val calls = AtomicInteger()
        val maxConcurrent = AtomicInteger()
        private val concurrent = AtomicInteger()

        /** When set, a check blocks until this completes (used for the stacking test). */
        @Volatile
        var gate: CompletableDeferred<Unit>? = null

        override suspend fun checkLibrary(): LibraryUpdateOutcome {
            calls.incrementAndGet()
            val running = concurrent.incrementAndGet()
            maxConcurrent.accumulateAndGet(running, ::maxOf)
            try {
                gate?.await()
            } finally {
                concurrent.decrementAndGet()
            }
            return LibraryUpdateOutcome(
                mangaChecked = 1,
                mangaUpdated = 0,
                newChapters = 0,
                updatedChapters = 0,
                failed = 0,
                skipped = 0,
                durationMillis = 0,
            )
        }
    }

    private companion object {
        const val MINUTE = 60_000L
        const val HOUR = 60L * MINUTE
    }
}

