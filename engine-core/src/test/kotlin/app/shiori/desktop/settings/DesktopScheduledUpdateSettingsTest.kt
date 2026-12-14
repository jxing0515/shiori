package app.shiori.desktop.settings

import app.shiori.desktop.data.LibraryUpdateScheduler
import app.shiori.ui.data.LibraryUpdateRunner
import app.shiori.ui.model.LibraryUpdateOutcome
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.core.common.preference.JvmPreferenceStore
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * T13 — the desktop half of the 定时更新 settings UI.
 *
 * [DesktopSettingsStore] implements the engine-side `ScheduledUpdateSettingsController` (T43:
 * `app.shiori.desktop.settings`, which `:desktop` maps onto the UI controller the settings page
 * reads through `LocalShioriSettingsStore`); the scheduler in the composition root builds its own
 * [ScheduledUpdateSettings] over the same preference store. These tests prove that the two
 * instances share state, so the page's switch/interval take effect immediately (no restart), the
 * scheduler-written `nextRunAt` reaches the page, and the default (t12: off) creates no schedule.
 *
 * Time is virtual (`runTest` + `testScheduler.currentTime`), so "48 hours later" costs no wall time.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DesktopScheduledUpdateSettingsTest {

    @Test
    fun `default off shows no next run and schedules nothing`(@TempDir dir: File) = runTest {
        val preferences = prefStore(dir)
        val store = store(preferences)
        val runner = RecordingRunner()
        val scheduler = scheduler(ScheduledUpdateSettings(preferences), runner)
        scheduler.start()
        runCurrent()

        assertEquals(
            ScheduledUpdateSettingsState(enabled = false, intervalHours = 24, nextRunAt = null),
            store.scheduledUpdateState.value,
            "t12 default: off, 24 h, nothing scheduled",
        )

        advanceTimeBy(48 * HOUR)
        runCurrent()

        assertEquals(0, runner.calls.get(), "a default-off schedule must not run")
        assertNull(store.scheduledUpdateState.value.nextRunAt)
        scheduler.stop()
    }

    @Test
    fun `enabling from the settings store wakes the scheduler and the next run reaches the page`(
        @TempDir dir: File,
    ) = runTest {
        val preferences = prefStore(dir)
        val store = store(preferences)
        val schedulerSettings = ScheduledUpdateSettings(preferences)
        val runner = RecordingRunner()
        val scheduler = scheduler(schedulerSettings, runner)
        scheduler.start()
        runCurrent()

        assertEquals(ScheduledUpdateSettings.INTERVAL_HOURS_OPTIONS, store.intervalHoursOptions)

        store.setEnabled(true)
        runCurrent()

        assertEquals(
            STARTUP_DELAY,
            store.scheduledUpdateState.value.nextRunAt,
            "the scheduler planned the first run (startup delay) and the page sees it",
        )
        assertEquals(
            STARTUP_DELAY,
            schedulerSettings.snapshot().nextRunAt,
            "the two ScheduledUpdateSettings instances share state per preference store",
        )

        advanceTimeBy(STARTUP_DELAY + 1)
        runCurrent()
        assertEquals(1, runner.calls.get(), "the enabled schedule ran")
        assertEquals(STARTUP_DELAY + 24 * HOUR, store.scheduledUpdateState.value.nextRunAt)

        // Interval change applies without a restart: the scheduler re-plans from "now".
        val replannedAt = testScheduler.currentTime
        store.setIntervalHours(12)
        runCurrent()
        assertEquals(12, store.scheduledUpdateState.value.intervalHours)
        assertEquals(
            replannedAt + STARTUP_DELAY,
            store.scheduledUpdateState.value.nextRunAt,
            "a changed interval re-plans the next run",
        )
        advanceTimeBy(STARTUP_DELAY + 1)
        runCurrent()
        assertEquals(2, runner.calls.get())
        assertEquals(
            replannedAt + STARTUP_DELAY + 12 * HOUR,
            store.scheduledUpdateState.value.nextRunAt,
            "subsequent runs use the new interval",
        )

        scheduler.stop()
    }

    @Test
    fun `disabling clears the schedule and stops future runs`(@TempDir dir: File) = runTest {
        val preferences = prefStore(dir)
        val store = store(preferences)
        val schedulerSettings = ScheduledUpdateSettings(preferences)
        val runner = RecordingRunner()
        val scheduler = scheduler(schedulerSettings, runner)
        scheduler.start()
        runCurrent()

        store.setEnabled(true)
        runCurrent()
        advanceTimeBy(STARTUP_DELAY + 1)
        runCurrent()
        assertEquals(1, runner.calls.get())

        store.setEnabled(false)
        runCurrent()
        assertEquals(false, store.scheduledUpdateState.value.enabled)
        assertNull(store.scheduledUpdateState.value.nextRunAt, "关闭后不显示伪造的下次时间")
        assertEquals(0L, schedulerSettings.snapshot().nextRunAt, "the persisted schedule is cleared")

        advanceTimeBy(48 * HOUR)
        runCurrent()
        assertEquals(1, runner.calls.get(), "a disabled schedule never runs again")

        scheduler.stop()
    }

    @Test
    fun `the switch and interval are persisted for the next process`(@TempDir dir: File) = runTest {
        val preferences = prefStore(dir)
        val store = store(preferences)
        runCurrent()

        store.setEnabled(true)
        store.setIntervalHours(48)
        runCurrent()

        // A fresh store over the same preferences file (what a restart uses) reads them back.
        val reopened = ScheduledUpdateSettings(JvmPreferenceStore(File(dir, "config/preferences.json")))
        assertEquals(true, reopened.snapshot().enabled)
        assertEquals(48, reopened.snapshot().intervalHours)
        assertEquals(
            48,
            store.scheduledUpdateState.value.intervalHours,
            "the page shows the newly selected interval",
        )
    }

    // --- helpers -----------------------------------------------------------------------------

    private fun prefStore(dir: File): JvmPreferenceStore =
        JvmPreferenceStore(File(dir, "config/preferences.json"))

    private fun TestScope.store(preferences: JvmPreferenceStore): DesktopSettingsStore =
        DesktopSettingsStore(preferences = preferences, downloadEngine = null, scope = backgroundScope)

    private fun TestScope.scheduler(
        settings: ScheduledUpdateSettings,
        runner: LibraryUpdateRunner,
    ): LibraryUpdateScheduler = LibraryUpdateScheduler(
        settings = settings,
        runner = runner,
        scope = backgroundScope,
        clock = { testScheduler.currentTime },
        startupDelayMillis = STARTUP_DELAY,
    )

    private class RecordingRunner : LibraryUpdateRunner {
        val calls = AtomicInteger()

        override suspend fun checkLibrary(): LibraryUpdateOutcome {
            calls.incrementAndGet()
            return LibraryUpdateOutcome(
                mangaChecked = 0,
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
        const val STARTUP_DELAY = 60_000L
        const val HOUR = 60L * 60L * 1000L
    }
}
