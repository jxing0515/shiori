package app.shiori.ui

import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.runComposeUiTest
import app.shiori.ui.data.StatisticsStore
import app.shiori.ui.model.StatisticsCategorySlice
import app.shiori.ui.model.StatisticsSourceSlice
import app.shiori.ui.model.StatisticsSummary
import app.shiori.ui.screens.StatisticsScreen
import app.shiori.ui.screens.formatReadDuration
import app.shiori.ui.theme.ShioriTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tachiyomi.presentation.core.components.material.padding
import java.io.File
import javax.imageio.ImageIO

/**
 * T16 acceptance for the statistics screen.
 *
 * - every displayed number comes from [StatisticsStore] (the same contract the desktop host
 *   implements over `StatisticsRepository.snapshot()`), no recomputation in the screen;
 * - an empty library renders the friendly empty state, not a row of zeroes;
 * - read duration is humanised (minutes/hours), never milliseconds;
 * - both states produce screenshot evidence in `docs/evidence/`.
 */
@OptIn(ExperimentalTestApi::class)
class StatisticsScreenTest {

    private val evidenceDir: File
        get() = File(System.getProperty("shiori.evidenceDir") ?: "build/evidence").apply { mkdirs() }

    private class FakeStatisticsStore(private val summary: StatisticsSummary) : StatisticsStore {
        override suspend fun snapshot(): StatisticsSummary = summary
    }

    private val populated = StatisticsSummary(
        libraryMangaCount = 3,
        chapterCount = 337,
        readChapterCount = 120,
        unreadChapterCount = 217,
        bookmarkedChapterCount = 8,
        historyEntryCount = 42,
        readDurationMillis = 5L * 3_600_000L + 25L * 60_000L,
        bySource = listOf(
            StatisticsSourceSlice(sourceId = "100", sourceName = "CopyManga", mangaCount = 2),
            StatisticsSourceSlice(sourceId = "200", sourceName = "MangaDex", mangaCount = 1),
        ),
        byCategory = listOf(
            StatisticsCategorySlice(categoryId = 7, categoryName = "Action", mangaCount = 2),
            StatisticsCategorySlice(categoryId = 8, categoryName = "Drama", mangaCount = 1),
        ),
    )

    @Test
    fun `renders every number exactly as the store returned it`() = runComposeUiTest {
        setContent {
            ShioriTheme {
                StatisticsScreen(statisticsStore = FakeStatisticsStore(populated))
            }
        }
        waitForIdle()

        onNodeWithTag(ShioriTestTags.STATISTICS_CONTENT).assertIsDisplayed()

        // Library counters, one by one.
        onNodeWithText("3").assertIsDisplayed()
        onNodeWithText("337").assertIsDisplayed()
        onNodeWithText("120").assertIsDisplayed()
        onNodeWithText("217").assertIsDisplayed()
        onNodeWithText("8").assertIsDisplayed()
        onNodeWithText("42").assertIsDisplayed()

        // Human readable duration, not the raw millisecond value.
        onNodeWithText("5 小时 25 分钟").assertIsDisplayed()
        assertTrue(
            onAllNodesWithText("18600000").fetchSemanticsNodes().isEmpty(),
        )

        // Distributions are rendered (and sorted by count in the store).
        onNodeWithTag(ShioriTestTags.statisticsSourceRow("100")).assertIsDisplayed()
        onNodeWithTag(ShioriTestTags.statisticsSourceRow("200")).assertIsDisplayed()
        onNodeWithTag(ShioriTestTags.statisticsCategoryRow(7)).assertIsDisplayed()
        onNodeWithTag(ShioriTestTags.statisticsCategoryRow(8)).assertIsDisplayed()

        capture("t16-01-statistics-populated")
    }

    @Test
    fun `empty library shows a friendly empty state instead of zeroes`() = runComposeUiTest {
        setContent {
            ShioriTheme {
                StatisticsScreen(statisticsStore = FakeStatisticsStore(StatisticsSummary.EMPTY))
            }
        }
        waitForIdle()

        onNodeWithTag(ShioriTestTags.STATISTICS_EMPTY).assertIsDisplayed()
        onNodeWithTag(ShioriTestTags.STATISTICS_CONTENT).assertDoesNotExist()
        assertTrue(
            "empty state must not render a wall of zeroes",
            onAllNodesWithText("0").fetchSemanticsNodes().isEmpty(),
        )

        capture("t16-02-statistics-empty")
    }

    @Test
    fun `read duration is formatted in human units`() {
        val strings = app.shiori.ui.platform.ShioriStringsDefault
        assertEquals("0 分钟", formatReadDuration(0L, strings))
        assertEquals("不到 1 分钟", formatReadDuration(30_000L, strings))
        assertEquals("1 分钟", formatReadDuration(60_000L, strings))
        assertEquals("59 分钟", formatReadDuration(59L * 60_000L, strings))
        assertEquals("1 小时", formatReadDuration(60L * 60_000L, strings))
        assertEquals("2 小时 5 分钟", formatReadDuration(125L * 60_000L, strings))
    }

    private fun androidx.compose.ui.test.ComposeUiTest.capture(name: String) {
        val image = onRoot().captureToImage().toAwtImage()
        ImageIO.write(image, "png", File(evidenceDir, "$name.png"))
    }
}
