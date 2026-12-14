package app.shiori.ui

import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import app.shiori.ui.data.DemoCatalogue
import app.shiori.ui.data.DemoLibraryStore
import app.shiori.ui.model.ShioriBuildInfo
import app.shiori.ui.settings.InMemorySettingsStore
import app.shiori.ui.settings.ShioriSettings
import app.shiori.ui.theme.ShioriTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T26 — first-run onboarding.
 *
 * The three acceptance points:
 *  1. it appears on the first launch (settings flag absent → `onboardingDone = false`);
 *  2. both "跳过" and "开始使用" persist the flag, so re-composing the app (a restart, simulated by
 *     remounting the shell with the same settings store) does not show it again;
 *  3. 设置 → 高级 → 重新显示引导 brings it back on demand.
 *
 * The content itself is checked for honesty: the language row states the i18n limitation and the
 * backup row does not offer a button that cannot work.
 */
@OptIn(ExperimentalTestApi::class)
class OnboardingTest {

    private val buildInfo = ShioriBuildInfo(
        version = "1.0.0",
        upstreamBaseCommit = "test",
        dataDirectory = "C:/Users/test/AppData/Roaming/Shiori",
    )

    private fun androidx.compose.ui.test.ComposeUiTest.setApp(
        store: InMemorySettingsStore,
        remount: androidx.compose.runtime.MutableIntState,
    ) {
        setContent {
            ShioriTheme {
                key(remount.intValue) {
                    app.shiori.ui.ShioriApp(
                        catalogue = DemoCatalogue(latencyMillis = 0),
                        libraryStore = DemoLibraryStore(),
                        buildInfo = buildInfo,
                        settingsStore = store,
                    )
                }
            }
        }
    }

    private fun androidx.compose.ui.test.ComposeUiTest.waitForOnboarding() {
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.ONBOARDING_SCREEN).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun androidx.compose.ui.test.ComposeUiTest.waitForShell() {
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.NAV_RAIL).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun onboardingAppearsOnceSkipPersistsAndSettingsCanReopenIt() = runComposeUiTest {
        val store = InMemorySettingsStore(ShioriSettings(onboardingDone = false))
        val remount = mutableIntStateOf(0)
        setApp(store, remount)

        waitForOnboarding()
        assertTrue(
            "the navigation rail must not be usable before onboarding is done",
            onAllNodesWithTag(ShioriTestTags.NAV_RAIL).fetchSemanticsNodes().isEmpty(),
        )

        // Content: real data directory, honest limitation for language, no fake backup button.
        onNodeWithTag(ShioriTestTags.ONBOARDING_DATA_DIR).assertIsDisplayed()
        assertTrue(
            onAllNodesWithText(buildInfo.dataDirectory).fetchSemanticsNodes().isNotEmpty(),
        )
        onNodeWithTag(ShioriTestTags.ONBOARDING_LANGUAGE).assertIsDisplayed()
        assertTrue(
            onAllNodesWithText("简体中文（固定）").fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue(
            "language must be stated as a limitation, not offered as a picker",
            onAllNodesWithText("多语言尚未接入", substring = true).fetchSemanticsNodes().isNotEmpty(),
        )
        onNodeWithTag(ShioriTestTags.ONBOARDING_BACKUP).assertIsDisplayed()
        assertTrue(
            "the backup section must not promise an import that does not work",
            onAllNodesWithText("点了不生效", substring = true).fetchSemanticsNodes().isNotEmpty(),
        )

        // Skip persists, and the app shell is shown immediately.
        onNodeWithText("跳过").performClick()
        waitForShell()
        assertEquals(true, store.settings.value.onboardingDone)
        assertEquals(listOf(true), store.onboardingChanges)

        // Remount = next launch with the persisted flag: the guide must not appear again.
        runOnUiThread { remount.intValue += 1 }
        waitForShell()
        assertTrue(
            "onboarding must appear only once",
            onAllNodesWithTag(ShioriTestTags.ONBOARDING_SCREEN).fetchSemanticsNodes().isEmpty(),
        )

        // Settings → 高级 → 重新显示引导 brings it back on demand.
        onNodeWithTag(ShioriTestTags.railItem("more")).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.MORE_SETTINGS_ENTRY).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag(ShioriTestTags.MORE_SETTINGS_ENTRY).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.SETTINGS_SCREEN).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag(ShioriTestTags.SETTINGS_ROW_ADVANCED).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.SETTINGS_ADVANCED_SCREEN).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag(ShioriTestTags.SETTINGS_SHOW_ONBOARDING).performClick()
        waitForOnboarding()
        assertEquals(false, store.settings.value.onboardingDone)

        // "开始使用" persists too.
        onNodeWithText("开始使用").performClick()
        waitForShell()
        assertEquals(true, store.settings.value.onboardingDone)
    }
}
