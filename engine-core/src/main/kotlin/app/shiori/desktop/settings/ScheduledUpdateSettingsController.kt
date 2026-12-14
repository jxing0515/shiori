package app.shiori.desktop.settings

import kotlinx.coroutines.flow.StateFlow

/**
 * T43 — engine-side seam for the 定时更新 (scheduled update check) controls on the 库 settings page.
 *
 * History: this used to be declared **inside `:ui-shiori`** (`app.shiori.ui.screens.settings`,
 * next to the Compose section that renders it) and `DesktopSettingsStore` implemented it directly.
 * That made the settings implementation — one of the 19 seams and a required part of the engine
 * object graph — depend on the UI module, which `:engine-core` must not do (no Compose on the
 * engine classpath). The types therefore live here, next to the store and the persisted schedule,
 * and `:desktop` adapts them for the Compose section in `ShioriWindow.kt`.
 *
 * UI behaviour is unchanged: the section still appears when the installed `SettingsStore` also
 * implements the UI-side controller, the values are the same three fields, and the setters
 * delegate to the same [ScheduledUpdateSettings] persistence the scheduler reads. The mapping is
 * one-directional and lossless (three fields, same semantics).
 *
 * The UI **does not** compute the next run time or start a coroutine: [ScheduledUpdateSettingsState.nextRunAt]
 * comes straight from the scheduler's persisted schedule (mirrored by the store).
 */
interface ScheduledUpdateSettingsController {
    /** Live schedule: enabled, interval and the store-provided next-run timestamp. */
    val scheduledUpdateState: StateFlow<ScheduledUpdateSettingsState>

    /** Interval choices in hours (Komikku's 12/24/48/72/168). */
    val intervalHoursOptions: List<Int>

    fun setEnabled(enabled: Boolean)

    fun setIntervalHours(hours: Int)
}

/** Engine view of the schedule. [nextRunAt] is `null` when nothing is scheduled ("未开启"). */
data class ScheduledUpdateSettingsState(
    val enabled: Boolean = false,
    val intervalHours: Int = DEFAULT_SCHEDULED_UPDATE_INTERVAL_HOURS,
    val nextRunAt: Long? = null,
)

/** Fallback shown before the store has read the persisted interval. */
private const val DEFAULT_SCHEDULED_UPDATE_INTERVAL_HOURS: Int = 24
