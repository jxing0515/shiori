package app.shiori.desktop.settings

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import tachiyomi.core.common.preference.JvmPreferenceStore
import java.util.WeakHashMap

/**
 * T42 — desktop settings for the periodic library update (定时更新检查).
 *
 * Komikku gets this from WorkManager + `LibraryPreferences`:
 *
 *  - the interval is `pref_library_update_interval_key`, an **Int in hours**, where `0` means
 *    "never" (`komikku/domain/src/main/java/tachiyomi/domain/library/service/LibraryPreferences.kt:38`);
 *    `LibraryUpdateJob.setupTask` only enqueues periodic work when it is `> 0`
 *    (`komikku/.../data/library/LibraryUpdateJob.kt:801-802`), and its UI offers the values
 *    12/24/48/72/168 (`.../presentation/more/settings/screen/SettingsLibraryScreen.kt:162-167`);
 *  - the schedule itself (next execution) is persisted by WorkManager, not by the app.
 *
 * The desktop port keeps the same key name and hour unit (so a future settings UI can reuse
 * Komikku's values) and adds the two pieces the desktop has to own:
 *
 * | key | meaning |
 * |---|---|
 * | `pref_library_update_auto_enabled` | explicit switch; Komikku has no separate bool, it encodes "off" as interval 0 |
 * | `pref_library_update_interval_key` | interval in hours, same key/unit as Komikku |
 * | `library_update_next_run_at` | epoch millis of the next scheduled run; without persisting it a restart would reset the countdown |
 * | `library_update_last_run_at` | epoch millis when the last scheduled check finished (diagnostics) |
 *
 * ## Defaults (deliberately aligned with Komikku)
 *
 * `enabled = false`, `intervalHours = 24`. Komikku's default is "never": the interval preference
 * defaults to `0` and only a value `> 0` enqueues periodic work (`LibraryPreferences.kt:38`,
 * `LibraryUpdateJob.kt:801-802`). The desktop port models that same state as an explicit switch, so
 * an installation nobody configured performs **no background network check at all** — the source
 * host is not even asked for its source list.
 *
 * `24` is one of Komikku's interval options and is the value used once the user turns the switch
 * on. PLAN §5 P1's "a 24 h continuous run triggers at least one check" is the acceptance for an
 * **enabled** schedule, not a reason to default it on: turn the switch on and the scheduler
 * produces that behaviour; leave it untouched and nothing runs in the background.
 *
 * Until `:ui-shiori` grew the controls (T13), this could only be set by writing preferences. It is
 * now reachable from 设置 → 库 (`ScheduledUpdateSettingsController` implemented by
 * `DesktopSettingsStore`); [state] is shared between the scheduler's instance and the UI's one, so
 * toggling the switch or changing the interval takes effect immediately, without a restart.
 */
class ScheduledUpdateSettings(
    private val preferences: JvmPreferenceStore,
) {

    private val enabledPreference = preferences.getBoolean(KEY_ENABLED, DEFAULT_ENABLED)
    private val intervalHoursPreference =
        preferences.getInt(KEY_INTERVAL_HOURS, DEFAULT_INTERVAL_HOURS)
    private val nextRunAtPreference = preferences.getLong(KEY_NEXT_RUN_AT, 0L)
    private val lastRunAtPreference = preferences.getLong(KEY_LAST_RUN_AT, 0L)

    /**
     * One state flow per [JvmPreferenceStore], shared by every [ScheduledUpdateSettings] built over
     * it.
     *
     * The composition root builds one instance for the scheduler, while the settings UI reaches
     * this class through `DesktopSettingsStore` and builds a second one over the same store. They
     * must observe each other: otherwise toggling the switch (UI instance) would not wake the
     * scheduler (root instance), and the scheduler's freshly persisted `nextRunAt` would never
     * reach the screen. Keys are weakly held so short-lived stores (tests) stay collectable.
     */
    private val stateFlow: MutableStateFlow<Schedule> = synchronized(sharedStates) {
        sharedStates[preferences] ?: MutableStateFlow(read()).also { sharedStates[preferences] = it }
    }

    /** Observable schedule (the scheduler waits on this, so changes apply without a restart). */
    val state: StateFlow<Schedule> = stateFlow.asStateFlow()

    fun snapshot(): Schedule = stateFlow.value

    fun setEnabled(enabled: Boolean) {
        enabledPreference.set(enabled)
        if (!enabled) {
            // Turning the switch off clears the persisted schedule, so re-enabling computes a
            // fresh next run instead of firing a stale/overdue one from before.
            nextRunAtPreference.set(0L)
        }
        refresh()
    }

    /** Hours; clamped to [MIN_INTERVAL_HOURS]..[MAX_INTERVAL_HOURS]. Komikku's UI offers a subset. */
    fun setIntervalHours(hours: Int) {
        val clamped = hours.coerceIn(MIN_INTERVAL_HOURS, MAX_INTERVAL_HOURS)
        val changed = clamped != intervalHoursPreference.get()
        intervalHoursPreference.set(clamped)
        if (changed && enabledPreference.get()) {
            // Like WorkManager's UPDATE policy when the interval preference changes: re-plan the
            // pending run instead of keeping the old (possibly far-away) time. The scheduler fills
            // this in from now; an interval change therefore applies without a restart.
            nextRunAtPreference.set(0L)
        }
        refresh()
    }

    /** Epoch millis of the next run; `0` means "not scheduled" (disabled). */
    fun saveNextRunAt(epochMillis: Long) {
        nextRunAtPreference.set(epochMillis.coerceAtLeast(0L))
        refresh()
    }

    fun saveLastRunAt(epochMillis: Long) {
        lastRunAtPreference.set(epochMillis.coerceAtLeast(0L))
        refresh()
    }

    /** Interval in milliseconds (hours → ms), read from the current snapshot. */
    fun intervalMillis(): Long = snapshot().intervalHours.toLong() * HOUR_MILLIS

    private fun read(): Schedule = Schedule(
        enabled = enabledPreference.get(),
        intervalHours = intervalHoursPreference.get()
            .coerceIn(MIN_INTERVAL_HOURS, MAX_INTERVAL_HOURS),
        nextRunAt = nextRunAtPreference.get().coerceAtLeast(0L),
        lastRunAt = lastRunAtPreference.get().coerceAtLeast(0L),
    )

    private fun refresh() {
        stateFlow.value = read()
    }

    /** One immutable view of everything the scheduler needs. */
    data class Schedule(
        val enabled: Boolean,
        val intervalHours: Int,
        val nextRunAt: Long,
        val lastRunAt: Long,
    )

    companion object {
        const val KEY_ENABLED: String = "pref_library_update_auto_enabled"
        const val KEY_INTERVAL_HOURS: String = "pref_library_update_interval_key"
        const val KEY_NEXT_RUN_AT: String = "library_update_next_run_at"
        const val KEY_LAST_RUN_AT: String = "library_update_last_run_at"

        const val MIN_INTERVAL_HOURS: Int = 1
        const val MAX_INTERVAL_HOURS: Int = 168

        /**
         * The intervals the settings UI offers, in hours — Komikku's own library-update choices
         * (`SettingsLibraryScreen.kt:162-167`). [setIntervalHours] still accepts any hour in
         * [MIN_INTERVAL_HOURS]..[MAX_INTERVAL_HOURS] so callers are not locked to this list.
         */
        val INTERVAL_HOURS_OPTIONS: List<Int> = listOf(12, 24, 48, 72, 168)

        /** Off until the user opts in — Komikku's "never" default (interval `0`). */
        const val DEFAULT_ENABLED: Boolean = false

        /** Used once the switch is turned on; one of Komikku's own interval options. */
        const val DEFAULT_INTERVAL_HOURS: Int = 24

        private const val HOUR_MILLIS: Long = 60L * 60L * 1000L

        /** Shared [MutableStateFlow]s, one per preferences store (weak keys, see [stateFlow]). */
        private val sharedStates =
            WeakHashMap<JvmPreferenceStore, MutableStateFlow<Schedule>>()
    }
}
