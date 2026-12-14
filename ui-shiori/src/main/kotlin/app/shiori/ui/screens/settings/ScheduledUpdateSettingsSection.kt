package app.shiori.ui.screens.settings

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import app.shiori.ui.settings.LocalShioriSettingsStore
import kotlinx.coroutines.flow.StateFlow
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * T13 — the 定时更新检查 controls on the 库 settings page.
 *
 * The scheduler itself lives in `:desktop` (`LibraryUpdateScheduler`) and every value is persisted
 * by `ScheduledUpdateSettings`. The UI only needs a tiny seam for it, which cannot live on
 * `SettingsStore` (that interface is shared by every settings page and outside this task's scope):
 * the desktop settings store additionally implements this companion capability, and the library
 * page reads it through `LocalShioriSettingsStore`. When no controller is installed (previews and
 * unit tests that use `InMemorySettingsStore`) the section is absent, so every existing screen
 * renders exactly as before.
 *
 * The UI deliberately does **not** compute the next run time or start any coroutine: [nextRunAt]
 * comes straight from the desktop store (which mirrors the scheduler's persisted schedule), and
 * the two setters delegate to `ScheduledUpdateSettings.setEnabled` / `setIntervalHours`.
 */
interface ScheduledUpdateSettingsController {
    /** Live schedule: enabled, interval and the store-provided next-run timestamp. */
    val scheduledUpdateState: StateFlow<ScheduledUpdateSettingsState>

    /** Interval choices in hours, provided by the store (Komikku's 12/24/48/72/168). */
    val intervalHoursOptions: List<Int>

    fun setEnabled(enabled: Boolean)

    fun setIntervalHours(hours: Int)
}

/** UI view of the schedule. [nextRunAt] is `null` when nothing is scheduled ("未开启"). */
data class ScheduledUpdateSettingsState(
    val enabled: Boolean = false,
    val intervalHours: Int = DEFAULT_SCHEDULED_UPDATE_INTERVAL_HOURS,
    val nextRunAt: Long? = null,
)

/** Used only by previews/tests that render the section without a real store. */
val SCHEDULED_UPDATE_INTERVAL_HOURS: List<Int> = listOf(12, 24, 48, 72, 168)

/** Fallback shown when the section is rendered without a controller for the selected value. */
private const val DEFAULT_SCHEDULED_UPDATE_INTERVAL_HOURS: Int = 24

/**
 * 定时更新 section, embedded in the 库 settings page (single column and two-pane right column).
 *
 * Renders nothing when the installed settings store is not a [ScheduledUpdateSettingsController],
 * which keeps previews/fakes/tests that only implement `SettingsStore` unchanged.
 */
@Composable
fun ColumnScope.ScheduledUpdateSettingsContent() {
    val controller = LocalShioriSettingsStore.current as? ScheduledUpdateSettingsController
        ?: return
    val state by controller.scheduledUpdateState.collectAsState()

    SettingsSection(title = "定时更新")
    SettingsSwitchRow(
        title = "自动检查更新",
        summary = "按设定间隔在后台检查书架更新；关闭时不发起任何后台检查。",
        checked = state.enabled,
        onCheckedChange = controller::setEnabled,
        switchTag = SCHEDULED_UPDATE_SWITCH_TAG,
    )
    SettingsChoiceRow(
        title = "检查间隔",
        summary = "开启后按此间隔检查；档位与 Komikku 的库更新设置一致。",
        options = controller.intervalHoursOptions.map { hours -> hours to "$hours 小时" },
        selected = state.intervalHours,
        onSelect = controller::setIntervalHours,
        testPrefix = SCHEDULED_UPDATE_INTERVAL_TAG_PREFIX,
    )
    SettingsRow(
        title = "下次检查",
        summary = if (state.enabled) {
            "由定时器在后台写入，显示的是即将执行的时间。"
        } else {
            "打开上面的开关后才会开始排期。"
        },
        value = nextRunLabel(state),
    )
}

/**
 * "未开启" while the switch is off, "正在安排…" for the brief moment between enabling and the
 * scheduler persisting the first run, and the store-provided timestamp afterwards. No fabricated
 * time is ever shown.
 */
private fun nextRunLabel(state: ScheduledUpdateSettingsState): String = when {
    !state.enabled -> "未开启"
    state.nextRunAt == null -> "正在安排…"
    else -> formatNextRun(state.nextRunAt)
}

/** Renders the epoch millis the store hands over; computing the schedule is not the UI's job. */
private fun formatNextRun(epochMillis: Long): String =
    Instant.ofEpochMilli(epochMillis)
        .atZone(ZoneId.systemDefault())
        .format(NEXT_RUN_FORMAT)

private val NEXT_RUN_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

/**
 * Test tags for the new controls. `ShioriTestTags` lives outside this task's scope, so the two
 * strings are local to the section; the choice-row option tags reuse the shared
 * `ShioriTestTags.settingsOption` helper via `SettingsChoiceRow`.
 */
internal const val SCHEDULED_UPDATE_SWITCH_TAG: String = "settings-scheduled-update-switch"
internal const val SCHEDULED_UPDATE_INTERVAL_TAG_PREFIX: String = "scheduled-update-interval"
