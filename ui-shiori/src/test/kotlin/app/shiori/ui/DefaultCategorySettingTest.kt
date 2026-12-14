package app.shiori.desktop.data

import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import app.shiori.ui.ShioriTestTags
import app.shiori.ui.model.ShioriCategory
import app.shiori.ui.screens.settings.LibrarySettingsScreen
import app.shiori.ui.settings.InMemorySettingsStore
import app.shiori.ui.settings.LocalShioriSettingsStore
import app.shiori.ui.settings.ShioriSettings
import app.shiori.ui.theme.ShioriTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO

/**
 * T21 acceptance for the default-category setting.
 *
 * T15 left this as an explanatory note because the write path was missing. Now it is a real
 * inline choice (like the other settings) and the chosen id is persisted through `SettingsStore`,
 * which the desktop implementation backs with the upstream `default_category` key.
 */
@OptIn(ExperimentalTestApi::class)
class DefaultCategorySettingTest {

    private val evidenceDir: File
        get() = File(System.getProperty("shiori.evidenceDir") ?: "build/evidence", "t21").apply { mkdirs() }

    private val categories = listOf(
        ShioriCategory(id = 5, name = "Action", order = 0),
        ShioriCategory(id = 9, name = "Drama", order = 1),
    )

    @Test
    fun `default category is a real control and selecting one updates the store`() = runComposeUiTest {
        val store = InMemorySettingsStore()
        setContent {
            androidx.compose.runtime.CompositionLocalProvider(
                LocalShioriSettingsStore provides store,
            ) {
                ShioriTheme {
                    LibrarySettingsScreen(onBack = {}, categories = categories)
                }
            }
        }

        onNodeWithTag(ShioriTestTags.settingsChoice("default-category")).assertIsDisplayed()
        assertTrue(
            "the row starts on \"不自动分类\"",
            onAllNodesWithText("不自动分类").fetchSemanticsNodes().isNotEmpty(),
        )

        onNodeWithTag(ShioriTestTags.settingsChoice("default-category")).performClick()
        onNodeWithTag(ShioriTestTags.settingsOption("default-category", "Action")).performClick()

        assertEquals(5L, store.settings.value.defaultCategoryId)
        assertTrue(
            "the chosen category is shown as the current value",
            onAllNodesWithText("Action").fetchSemanticsNodes().isNotEmpty(),
        )

        capture("t21-settings-default-category")
    }

    @Test
    fun `choosing none clears the default category`() = runComposeUiTest {
        val store = InMemorySettingsStore(ShioriSettings(defaultCategoryId = 9L))
        setContent {
            androidx.compose.runtime.CompositionLocalProvider(
                LocalShioriSettingsStore provides store,
            ) {
                ShioriTheme {
                    LibrarySettingsScreen(onBack = {}, categories = categories)
                }
            }
        }

        onNodeWithTag(ShioriTestTags.settingsChoice("default-category")).performClick()
        onNodeWithTag(ShioriTestTags.settingsOption("default-category", "不自动分类")).performClick()

        assertNull(store.settings.value.defaultCategoryId)
    }

    private fun ComposeUiTest.capture(name: String) {
        val image = onRoot().captureToImage().toAwtImage()
        ImageIO.write(image, "png", File(evidenceDir, "$name.png"))
    }
}
