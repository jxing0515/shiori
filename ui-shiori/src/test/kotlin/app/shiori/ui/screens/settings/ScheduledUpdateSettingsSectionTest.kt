package app.shiori.ui.screens.settings

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.runComposeUiTest
import app.shiori.ui.ShioriTestTags
import app.shiori.ui.platform.LocalWindowSizeClass
import app.shiori.ui.platform.WindowSizeClass
import app.shiori.ui.settings.InMemorySettingsStore
import app.shiori.ui.settings.LocalShioriSettingsStore
import app.shiori.ui.settings.SettingsStore
import app.shiori.ui.settings.ShioriSettings
import app.shiori.ui.theme.ShioriTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * T13 — 设置 → 库 → 定时更新 controls.
 *
 * The page reads the desktop capability through `LocalShioriSettingsStore` (the production desktop
 * store implements it). These tests install a recording fake controller and assert the exact UI
 * contract: default off shows 未开启 (never a fabricated time), the switch and interval delegate to
 * the controller, the interval choices are the store-provided Komikku hours, and a store-provided
 * next-run timestamp is rendered as-is. No scheduling logic runs in the UI.
 */
@OptIn(ExperimentalTestApi::class)
class ScheduledUpdateSettingsSectionTest {

    private class FakeController(initial: ScheduledUpdateSettingsState) : ScheduledUpdateSettingsController {
        private val mutableState = MutableStateFlow(initial)
        override val scheduledUpdateState: StateFlow<ScheduledUpdateSettingsState> = mutableState
        override val intervalHoursOptions: List<Int> = listOf(12, 24, 48, 72, 168)
        val calls = mutableListOf<String>()

        override fun setEnabled(enabled: Boolean) {
            calls += "enabled=$enabled"
            // A real store keeps nextRunAt unchanged on enable; the scheduler fills it in. Use the
            // same "planned" value here so the UI-side rendering of a store-provided time is
            // exercised without any computation in the screen.
            mutableState.value = mutableState.value.copy(
                enabled = enabled,
                nextRunAt = if (enabled) PLANNED_EPOCH_MILLIS else null,
            )
        }

        override fun setIntervalHours(hours: Int) {
            calls += "interval=$hours"
            mutableState.value = mutableState.value.copy(intervalHours = hours)
        }
    }

    /** Existing test store + the scheduled-update capability, composed by delegation. */
    private class FakeSettingsStore(
        controller: ScheduledUpdateSettingsController,
    ) : SettingsStore by InMemorySettingsStore(ShioriSettings(onboardingDone = true)),
        ScheduledUpdateSettingsController by controller

    private fun ComposeUiTest.setPage(store: SettingsStore) {
        setContent {
            CompositionLocalProvider(
                LocalWindowSizeClass provides WindowSizeClass.EXPANDED,
                LocalShioriSettingsStore provides store,
            ) {
                ShioriTheme {
                    LibrarySettingsScreen(onBack = {})
                }
            }
        }
        waitForIdle()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.SETTINGS_LIBRARY_SCREEN).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun `default off keeps the switch off and shows 未开启`() = runComposeUiTest {
        val controller = FakeController(ScheduledUpdateSettingsState())
        setPage(FakeSettingsStore(controller))

        onNodeWithText("自动检查更新").performScrollTo().assertIsDisplayed()
        onNodeWithTag(SCHEDULED_UPDATE_SWITCH_TAG).performScrollTo().assertIsOff()
        onNodeWithText("未开启").performScrollTo().assertIsDisplayed()
        // The interval row renders its selected value (24 h default) without scheduling anything.
        onNodeWithText("24 小时").assertIsDisplayed()
        assertTrue(controller.calls.isEmpty())
    }

    @Test
    fun `toggling the switch delegates to the store and shows the store-provided next run`() = runComposeUiTest {
        val controller = FakeController(ScheduledUpdateSettingsState())
        setPage(FakeSettingsStore(controller))

        onNodeWithTag(SCHEDULED_UPDATE_SWITCH_TAG).performScrollTo().performClick()
        waitForIdle()

        assertEquals(listOf("enabled=true"), controller.calls)
        onNodeWithTag(SCHEDULED_UPDATE_SWITCH_TAG).assertIsOn()
        onNodeWithText(formatEpoch(PLANNED_EPOCH_MILLIS)).performScrollTo().assertIsDisplayed()
        assertTrue(
            "no fabricated 未开启 once the store provides a time",
            onAllNodesWithText("未开启").fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun `interval row renders the store-provided Komikku options and delegates the selection`() = runComposeUiTest {
        val controller = FakeController(ScheduledUpdateSettingsState())
        setPage(FakeSettingsStore(controller))

        onNodeWithTag(ShioriTestTags.settingsChoice(SCHEDULED_UPDATE_INTERVAL_TAG_PREFIX))
            .performScrollTo()
            .performClick()
        waitForIdle()

        controller.intervalHoursOptions.forEach { hours ->
            onNodeWithTag(
                ShioriTestTags.settingsOption(SCHEDULED_UPDATE_INTERVAL_TAG_PREFIX, "$hours 小时"),
            ).assertExists()
        }

        onNodeWithTag(
            ShioriTestTags.settingsOption(SCHEDULED_UPDATE_INTERVAL_TAG_PREFIX, "48 小时"),
        ).performClick()
        waitForIdle()

        assertEquals(listOf("interval=48"), controller.calls)
        onNodeWithText("48 小时").assertIsDisplayed()
    }

    @Test
    fun `an enabled schedule renders the timestamp without inventing one`() = runComposeUiTest {
        val controller = FakeController(
            ScheduledUpdateSettingsState(
                enabled = true,
                intervalHours = 48,
                nextRunAt = PLANNED_EPOCH_MILLIS,
            ),
        )
        setPage(FakeSettingsStore(controller))

        onNodeWithTag(SCHEDULED_UPDATE_SWITCH_TAG).performScrollTo().assertIsOn()
        onNodeWithText("48 小时").assertIsDisplayed()
        onNodeWithText(formatEpoch(PLANNED_EPOCH_MILLIS)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `a store without the scheduled-update capability keeps the page unchanged`() = runComposeUiTest {
        setPage(InMemorySettingsStore(ShioriSettings(onboardingDone = true)))

        assertTrue(
            "the section must not appear for stores that cannot schedule updates",
            onAllNodesWithText("自动检查更新").fetchSemanticsNodes().isEmpty(),
        )
        assertTrue(onAllNodesWithText("未开启").fetchSemanticsNodes().isEmpty())
    }

    private companion object {
        /** Fixed epoch so the rendering assertion is deterministic (no clock in the test). */
        const val PLANNED_EPOCH_MILLIS = 1_795_676_797_855L

        fun formatEpoch(epochMillis: Long): String =
            Instant.ofEpochMilli(epochMillis)
                .atZone(ZoneId.systemDefault())
                .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
    }
}
