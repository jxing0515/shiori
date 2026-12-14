package app.shiori.ui

import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import app.shiori.ui.data.Catalogue
import app.shiori.ui.data.CatalogueDiagnostics
import app.shiori.ui.data.DemoLibraryStore
import app.shiori.ui.data.ExtensionDiagnostics
import app.shiori.ui.model.BrowseOrder
import app.shiori.ui.model.CataloguePage
import app.shiori.ui.model.MangaDetails
import app.shiori.ui.model.MangaSummary
import app.shiori.ui.model.SourceRef
import app.shiori.ui.model.ShioriBuildInfo
import app.shiori.ui.navigation.ShioriNavigator
import app.shiori.ui.navigation.ShioriRoute
import app.shiori.ui.settings.InMemorySettingsStore
import app.shiori.ui.settings.ShioriSettings
import app.shiori.ui.theme.ShioriTheme
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO

/**
 * T30 honesty evidence: the browse screen before/after moving extension diagnostics into
 * 设置 → 高级 → 扩展诊断.
 *
 * The "before" picture (t30-01-browse-before.png, captured from the pre-T30 build) is the
 * complaint: the browse page printed a full exception stack, 24 duplicate file names and the
 * internal filter note straight to the user. The "after" pictures prove the page now shows one
 * summary line, and that the same facts are complete on the diagnostics page.
 */
@OptIn(ExperimentalTestApi::class)
class T30HonestyScreenshotTest {

    private val evidenceDir: File
        get() = File(
            System.getProperty("shiori.evidenceDir") ?: "build/evidence",
            "t30-honesty",
        ).apply { mkdirs() }

    private val buildInfo = ShioriBuildInfo(
        appName = "Shiori",
        version = "1.0.0",
        upstreamBaseCommit = "815e1370eba51eb65cb781f41679e192389a3be0",
        dataDirectory = "C:/Users/test/AppData/Roaming/Shiori",
    )

    private val noisyFailures = listOf(
        "tachiyomi-zh.copymanga-v1.4.8.apk: java.lang.NoSuchMethodException: " +
            "eu.kanade.tachiyomi.extension.zh.copymanga.CopyManga.<init>() " +
            "at java.base/java.lang.Class.getConstructor0(Class.java:3585) " +
            "at app.shiori.sourcehost.native.ExtensionLoader.instantiate(ExtensionLoader.kt:214)",
    )

    private val noisyDuplicates = (1..24).map {
        "tachiyomi-all.mangadex-v1.4.$it.apk（已被更高版本覆盖）"
    }

    private val diagnostics = ExtensionDiagnostics(
        availableSources = 29,
        failures = noisyFailures,
        duplicates = noisyDuplicates,
        filterFailures = emptyList(),
        extensionDirectory = "D:/Shiori/data/extensions",
        extensionStatus = "扩展安装：设置 → 扩展 可安装 .apk/.jar（扩展目录：D:/Shiori/data/extensions）",
        summary = "29 个源可用 · 1 个扩展不可用 · 24 个重复版本已跳过",
    )

    private fun ComposeUiTest.setApp(initial: ShioriRoute = ShioriRoute.Browse) {
        setContent {
            ShioriTheme {
                ShioriApp(
                    catalogue = NoisyCatalogue(diagnostics),
                    libraryStore = DemoLibraryStore(),
                    buildInfo = buildInfo,
                    navigator = ShioriNavigator(initial),
                    settingsStore = InMemorySettingsStore(ShioriSettings(onboardingDone = true)),
                )
            }
        }
        waitForIdle()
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

    @Test
    fun captureBrowseSummaryLine() = runComposeUiTest {
        setApp()
        waitUntil(timeoutMillis = 10_000) {
            onAllNodesWithTag(ShioriTestTags.SOURCE_STATUS_SUMMARY).fetchSemanticsNodes().isNotEmpty()
        }
        // Only the summary line: no raw exception, no duplicate file list.
        assertTrue(
            "browse must not print the host exception",
            onAllNodesWithText("NoSuchMethodException", substring = true)
                .fetchSemanticsNodes().isEmpty(),
        )
        assertTrue(
            "browse must not print the duplicate file list",
            onAllNodesWithText("tachiyomi-all.mangadex-v1.4.24.apk", substring = true)
                .fetchSemanticsNodes().isEmpty(),
        )
        assertTrue(
            "browse must not claim filters are not forwarded",
            onAllNodesWithText("筛选器暂未转发", substring = true)
                .fetchSemanticsNodes().isEmpty(),
        )
        capture("t30-02-browse-after")
    }

    @Test
    fun captureExtensionDiagnosticsPage() = runComposeUiTest {
        setApp()
        waitUntil(timeoutMillis = 10_000) {
            onAllNodesWithTag(ShioriTestTags.SOURCE_STATUS_DETAILS).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag(ShioriTestTags.SOURCE_STATUS_DETAILS).performClick()
        waitUntil(timeoutMillis = 10_000) {
            onAllNodesWithTag(ShioriTestTags.EXTENSION_DIAGNOSTICS_CONTENT)
                .fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(
            "diagnostics must show the full failure text",
            onAllNodesWithText("NoSuchMethodException", substring = true)
                .fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue(
            "diagnostics must show all duplicate versions",
            onAllNodesWithText("tachiyomi-all.mangadex-v1.4.24.apk", substring = true)
                .fetchSemanticsNodes().isNotEmpty(),
        )
        capture("t30-03-extension-diagnostics")
    }

    /** Catalogue with a noisy extension host: one summary line plus the full diagnostics. */
    private class NoisyCatalogue(private val snapshot: ExtensionDiagnostics) : Catalogue,
        CatalogueDiagnostics {

        override val description: String = "扩展宿主 · AndroidCompat 轻量加载器（无 Suwayomi 服务）"
        override val isDemo: Boolean = false
        override val diagnostics: ExtensionDiagnostics? = snapshot

        override suspend fun refreshDiagnostics(): ExtensionDiagnostics = snapshot

        override suspend fun sources(): List<SourceRef> = listOf(
            SourceRef(id = "1", name = "测试源", lang = "zh", extension = "测试扩展"),
        )

        override suspend fun popular(sourceId: String, page: Int): CataloguePage =
            CataloguePage(items = emptyList(), hasNextPage = false)

        override suspend fun latest(sourceId: String, page: Int): CataloguePage =
            CataloguePage(items = emptyList(), hasNextPage = false)

        override suspend fun search(sourceId: String, query: String, page: Int): CataloguePage =
            CataloguePage(items = emptyList(), hasNextPage = false)

        override suspend fun details(sourceId: String, mangaUrl: String): MangaDetails =
            MangaDetails(
                manga = MangaSummary(sourceId = sourceId, url = mangaUrl, title = "测试漫画"),
                chapters = emptyList(),
            )

        override suspend fun page(sourceId: String, order: BrowseOrder, page: Int): CataloguePage =
            CataloguePage(items = emptyList(), hasNextPage = false)
    }
}
