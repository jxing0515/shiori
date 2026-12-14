package app.shiori.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.runSkikoComposeUiTest
import app.shiori.ui.data.DemoCatalogue
import app.shiori.ui.data.DemoLibraryStore
import app.shiori.ui.model.MangaSummary
import app.shiori.ui.model.ShioriBuildInfo
import app.shiori.ui.navigation.ShioriNavigator
import app.shiori.ui.navigation.ShioriRoute
import app.shiori.ui.platform.LocalWindowSizeClass
import app.shiori.ui.platform.WindowSizeClass
import app.shiori.ui.settings.InMemorySettingsStore
import app.shiori.ui.settings.ShioriSettings
import app.shiori.ui.settings.ThemeMode
import app.shiori.ui.theme.ShioriTheme
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO

/**
 * T34 evidence: the same shelf with every card marker on vs. every marker off, plus one Compact
 * window to show the documented degradation (language code instead of an icon, one category).
 */
@OptIn(ExperimentalTestApi::class)
class T34ScreenshotTest {

    private val evidenceDir: File
        get() = File(
            System.getProperty("shiori.evidenceDir") ?: "build/evidence",
            "t34",
        ).apply { mkdirs() }

    private val buildInfo = ShioriBuildInfo(
        appName = "Shiori",
        version = "1.0.0",
        upstreamBaseCommit = "815e1370eba51eb65cb781f41679e192389a3be0",
        dataDirectory = "C:/Users/test/AppData/Roaming/Shiori",
    )

    private val titles = listOf(
        "深海图书馆" to "demo.copy",
        "第七次列车" to "demo.mangadex",
        "猫在图书馆上班" to "demo.copy",
        "雾港的守夜人" to "demo.mangadex",
        "春日部的旧书店" to "demo.copy",
        "最后一班电车" to "demo.mangadex",
        "云端邮差" to "demo.copy",
        "琥珀色的夏天" to "demo.mangadex",
        "无人的电影院" to "demo.copy",
    )

    private val entries: List<MangaSummary> = titles.mapIndexed { index, (title, sourceId) ->
        MangaSummary(
            sourceId = sourceId,
            url = "https://demo.test/manga/${index + 1}",
            title = title,
            author = "作者 %02d".format(index + 1),
            chapterCount = 12 + index,
            unreadCount = index % 4,
            downloadCount = if (index % 3 == 0) 2 else 0,
            isLocal = index == 2,
            categories = listOf(if (index % 2 == 0) "Action" else "Comedy", "Drama"),
            lastUpdate = 1_795_400_000_000L - index * 86_400_000L,
            dateAdded = 1_700_000_000_000L + index * 86_400_000L,
            coverSeed = title.hashCode(),
        )
    }

    private val allOn = ShioriSettings(
        onboardingDone = true,
        libraryColumns = 3,
        libraryDownloadBadge = true,
        showUnreadBadges = true,
        libraryLocalBadge = true,
        libraryLanguageBadge = true,
        libraryLanguageIcon = true,
        librarySourceBadge = true,
        libraryContinueReadingButton = true,
        libraryCategoryLabels = true,
    )

    private val allOff = ShioriSettings(
        onboardingDone = true,
        libraryColumns = 3,
        libraryDownloadBadge = false,
        showUnreadBadges = false,
        libraryLocalBadge = false,
        libraryLanguageBadge = false,
        libraryLanguageIcon = false,
        librarySourceBadge = false,
        libraryContinueReadingButton = false,
        libraryCategoryLabels = false,
    )

    private fun ComposeUiTest.openShelf(settings: ShioriSettings, tier: WindowSizeClass) {
        setContent {
            CompositionLocalProvider(LocalWindowSizeClass provides tier) {
                ShioriTheme(themeMode = ThemeMode.LIGHT) {
                    ShioriApp(
                        catalogue = DemoCatalogue(latencyMillis = 0),
                        libraryStore = DemoLibraryStore(entries),
                        buildInfo = buildInfo,
                        navigator = ShioriNavigator(ShioriRoute.Library),
                        settingsStore = InMemorySettingsStore(settings),
                    )
                }
            }
        }
        waitUntil(timeoutMillis = 10_000) {
            onAllNodesWithTag(ShioriTestTags.manga(entries.first().url))
                .fetchSemanticsNodes().isNotEmpty()
        }
        waitForIdle()
    }

    @Test
    fun captureAllMarkersOn() = runSkikoComposeUiTest(size = Size(1400f, 1000f)) {
        openShelf(allOn, WindowSizeClass.EXPANDED)
        capture("t34-01-markers-all-on")
    }

    @Test
    fun captureAllMarkersOff() = runSkikoComposeUiTest(size = Size(1400f, 1000f)) {
        openShelf(allOff, WindowSizeClass.EXPANDED)
        capture("t34-02-markers-all-off")
    }

    @Test
    fun captureCompactDegradation() = runSkikoComposeUiTest(size = Size(720f, 1000f)) {
        openShelf(allOn, WindowSizeClass.COMPACT)
        capture("t34-03-markers-compact")
    }

    private fun ComposeUiTest.capture(name: String) {
        waitForIdle()
        repeat(3) {
            mainClock.advanceTimeByFrame()
            waitForIdle()
        }
        ImageIO.write(
            onRoot().captureToImage().toAwtImage(),
            "png",
            File(evidenceDir, "$name.png"),
        )
    }
}
