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
import androidx.compose.ui.unit.dp
import app.shiori.ui.data.DemoCatalogue
import app.shiori.ui.data.DemoLibraryStore
import app.shiori.ui.data.HistoryStore
import app.shiori.ui.data.InMemoryMangaDetailStore
import app.shiori.ui.data.UpdatesStore
import app.shiori.ui.model.HistoryEntry
import app.shiori.ui.model.MangaSummary
import app.shiori.ui.model.ShioriBuildInfo
import app.shiori.ui.model.UpdateEntry
import app.shiori.ui.navigation.ShioriNavigator
import app.shiori.ui.navigation.ShioriRoute
import app.shiori.ui.platform.LocalWindowSizeClass
import app.shiori.ui.platform.WindowSizeClass
import app.shiori.ui.settings.InMemorySettingsStore
import app.shiori.ui.settings.ShioriSettings
import app.shiori.ui.settings.ThemeMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO

/**
 * T41 evidence — the same real screens at the narrow and wide window sizes of
 * `docs/design/BIGSCREEN-CONTENT-COLUMN.md` §9.3 (pixel regression) and §9.4 (wide windows).
 *
 * This class only *captures*; it asserts nothing about widths, so it can be run before and after
 * the ContentColumn change and the two image sets compared byte-for-byte. The §9.1/§9.2/§9.4
 * assertions live in [T41ContentColumnTest] (they encode the post-change expectations).
 *
 * One screen per test: a `ComposeUiTest` scene takes exactly one `setContent`, and a fresh scene
 * per screenshot is also what keeps the renders independent (no scroll offset or state bleed).
 *
 * Naming: `narrow/<window>-<screen>` (must be identical before/after) and `wide/...` (the "after"
 * side of the fix; the pre-change render is the "before" evidence of the stretched layout).
 */
@OptIn(ExperimentalTestApi::class)
class T41ScreenshotTest {

    private val evidenceDir: File
        get() = File(System.getProperty("shiori.evidenceDir") ?: "build/evidence", "t41").apply { mkdirs() }

    private val buildInfo = ShioriBuildInfo(
        appName = "Shiori",
        version = "1.0.0",
        upstreamBaseCommit = "815e1370eba51eb65cb781f41679e192389a3be0",
        dataDirectory = "C:/Users/test/AppData/Roaming/Shiori",
    )

    /** Same deterministic shelf as `LibraryResponsiveTest`, so the two classes are comparable. */
    private val entries: List<MangaSummary> = (1..24).map { index ->
        MangaSummary(
            sourceId = "100",
            url = "https://ex.test/manga/$index",
            title = "作品 %02d".format(index),
            author = "作者 $index",
            chapterCount = 20 + index,
            unreadCount = index % 4,
            coverSeed = index,
        )
    }

    /** A real demo-catalogue title, resolved once: the detail page needs an existing URL. */
    private val detailUrl: String by lazy {
        runBlocking {
            DemoCatalogue(latencyMillis = 0)
                .popular("demo.mangadex", 1)
                .items
                .first { it.title == "深海图书馆" }
                .url
        }
    }

    /** First cell of the 源目录 grid (`SourceBrowseScreen` loads `popular(..., page = 1)`). */
    private val sourceFirstUrl: String by lazy {
        runBlocking { DemoCatalogue(latencyMillis = 0).popular("demo.mangadex", 1).items.first().url }
    }

    private val detailStore by lazy { InMemoryMangaDetailStore() }

    private val defaultSettings = ShioriSettings(onboardingDone = true, themeMode = ThemeMode.DARK)

    // --- fakes for the two activity tabs (no SQLite in this module) --------------------------

    private class FixedHistoryStore(initial: List<HistoryEntry>) : HistoryStore {
        private val state = MutableStateFlow(initial.sortedByDescending { it.readAt })
        override val entries: StateFlow<List<HistoryEntry>> = state.asStateFlow()
        override suspend fun refresh() = Unit
        override suspend fun delete(historyIds: List<Long>) = Unit
        override suspend fun clearAll() = Unit
    }

    private class FixedUpdatesStore(initial: List<UpdateEntry>) : UpdatesStore {
        private val state = MutableStateFlow(initial.sortedByDescending { it.latestUpload })
        override val entries: StateFlow<List<UpdateEntry>> = state.asStateFlow()
        override suspend fun refresh() = Unit
    }

    private fun historyRows(): List<HistoryEntry> = listOf(
        HistoryEntry(
            id = 1,
            mangaId = 1,
            sourceId = "demo.mangadex",
            mangaUrl = "https://ex.test/manga/1",
            title = "深海图书馆",
            chapterName = "第 12 话 · 潮水的书签",
            readAt = 1_700_000_000_000L,
            coverSeed = 1,
        ),
        HistoryEntry(
            id = 2,
            mangaId = 2,
            sourceId = "demo.mangadex",
            mangaUrl = "https://ex.test/manga/2",
            title = "夜色目录",
            chapterName = "第 3 话 · 纸上的月亮",
            readAt = 1_699_000_000_000L,
            coverSeed = 2,
            read = true,
        ),
    )

    private fun updateRows(): List<UpdateEntry> = listOf(
        UpdateEntry(
            mangaId = 1,
            sourceId = "demo.mangadex",
            mangaUrl = "https://ex.test/manga/1",
            title = "深海图书馆",
            latestUpload = 1_700_000_000_000L,
            unreadCount = 3,
            chapterCount = 24,
            coverSeed = 1,
        ),
        UpdateEntry(
            mangaId = 2,
            sourceId = "demo.mangadex",
            mangaUrl = "https://ex.test/manga/2",
            title = "夜色目录",
            latestUpload = 1_699_000_000_000L,
            unreadCount = 0,
            chapterCount = 12,
            lastReadAt = 1_698_000_000_000L,
            coverSeed = 2,
        ),
    )

    // --- harness ---------------------------------------------------------------------------

    private fun ComposeUiTest.renderApp(
        route: ShioriRoute,
        windowWidth: Int,
        settings: ShioriSettings = defaultSettings,
    ) {
        setContent {
            CompositionLocalProvider(
                LocalWindowSizeClass provides WindowSizeClass.fromWidth(windowWidth.dp),
            ) {
                // The shell applies the theme itself (`appSettings.themeMode`), so the mode is
                // declared through the settings store — that keeps a render independent of the
                // host OS colour scheme.
                ShioriApp(
                    catalogue = DemoCatalogue(latencyMillis = 0),
                    libraryStore = DemoLibraryStore(entries),
                    buildInfo = buildInfo,
                    navigator = ShioriNavigator(route),
                    settingsStore = InMemorySettingsStore(settings),
                    historyStore = FixedHistoryStore(historyRows()),
                    updatesStore = FixedUpdatesStore(updateRows()),
                    detailStore = detailStore,
                )
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.awaitTag(tag: String) {
        waitUntil(timeoutMillis = 10_000) {
            onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
        waitForIdle()
    }

    private fun ComposeUiTest.capture(name: String) {
        waitForIdle()
        repeat(3) {
            mainClock.advanceTimeByFrame()
            waitForIdle()
        }
        val image = onRoot().captureToImage().toAwtImage()
        val out = File(evidenceDir, "$name.png")
        out.parentFile?.mkdirs()
        ImageIO.write(image, "png", out)
    }

    private fun ComposeUiTest.shot(
        prefix: String,
        window: String,
        screen: String,
        route: ShioriRoute,
        width: Int,
        awaitTag: String,
        settings: ShioriSettings = defaultSettings,
    ) {
        renderApp(route, width, settings)
        awaitTag(awaitTag)
        capture("$prefix/$window-$screen")
    }

    // --- §9.3 narrow windows: these must stay pixel-identical before/after ------------------

    @Test
    fun narrow640x480() = runSkikoComposeUiTest(size = Size(640f, 480f)) {
        shot("narrow", "640x480", "library", ShioriRoute.Library, 640, ShioriTestTags.LIBRARY_GRID)
    }

    @Test
    fun narrow640x480More() = runSkikoComposeUiTest(size = Size(640f, 480f)) {
        shot("narrow", "640x480", "more", ShioriRoute.More, 640, ShioriTestTags.MORE_SCREEN)
    }

    @Test
    fun narrow640x480Settings() = runSkikoComposeUiTest(size = Size(640f, 480f)) {
        shot("narrow", "640x480", "settings", ShioriRoute.Settings, 640, ShioriTestTags.SETTINGS_SCREEN)
    }

    @Test
    fun narrow640x480Onboarding() = runSkikoComposeUiTest(size = Size(640f, 480f)) {
        shot(
            "narrow",
            "640x480",
            "onboarding",
            ShioriRoute.Library,
            640,
            ShioriTestTags.ONBOARDING_SCREEN,
            settings = ShioriSettings(onboardingDone = false, themeMode = ThemeMode.DARK),
        )
    }

    @Test
    fun narrow800x600Library() = runSkikoComposeUiTest(size = Size(800f, 600f)) {
        shot("narrow", "800x600", "library", ShioriRoute.Library, 800, ShioriTestTags.LIBRARY_GRID)
    }

    @Test
    fun narrow800x900Library() = runSkikoComposeUiTest(size = Size(800f, 900f)) {
        // Same window as the T28 baseline capture (`t28-01-library-800.png`): byte equality there
        // is the cross-check that this harness renders exactly what the existing suite renders.
        shot("narrow", "800x900", "library", ShioriRoute.Library, 800, ShioriTestTags.LIBRARY_GRID)
    }

    @Test
    fun narrow800x600Updates() = runSkikoComposeUiTest(size = Size(800f, 600f)) {
        shot("narrow", "800x600", "updates", ShioriRoute.Updates, 800, ShioriTestTags.UPDATES_LIST)
    }

    @Test
    fun narrow800x600History() = runSkikoComposeUiTest(size = Size(800f, 600f)) {
        shot("narrow", "800x600", "history", ShioriRoute.History, 800, ShioriTestTags.HISTORY_LIST)
    }

    @Test
    fun narrow800x600Browse() = runSkikoComposeUiTest(size = Size(800f, 600f)) {
        shot("narrow", "800x600", "browse", ShioriRoute.Browse, 800, ShioriTestTags.BROWSE_SOURCES)
    }

    @Test
    fun narrow800x600SourceGrid() = runSkikoComposeUiTest(size = Size(800f, 600f)) {
        renderApp(ShioriRoute.SourceBrowse("demo.mangadex"), 800)
        awaitTag(ShioriTestTags.manga(sourceFirstUrl))
        capture("narrow/800x600-source-grid")
    }

    @Test
    fun narrow900x700Library() = runSkikoComposeUiTest(size = Size(900f, 700f)) {
        shot("narrow", "900x700", "library", ShioriRoute.Library, 900, ShioriTestTags.LIBRARY_GRID)
    }

    @Test
    fun narrow900x700Detail() = runSkikoComposeUiTest(size = Size(900f, 700f)) {
        renderApp(ShioriRoute.Manga("demo.mangadex", detailUrl), 900)
        awaitTag(ShioriTestTags.MANGA_MENU)
        capture("narrow/900x700-detail")
    }

    @Test
    fun narrow900x700Settings() = runSkikoComposeUiTest(size = Size(900f, 700f)) {
        shot("narrow", "900x700", "settings", ShioriRoute.Settings, 900, ShioriTestTags.SETTINGS_SCREEN)
    }

    @Test
    fun narrow920x700More() = runSkikoComposeUiTest(size = Size(920f, 700f)) {
        shot("narrow", "920x700", "more", ShioriRoute.More, 920, ShioriTestTags.MORE_SCREEN)
    }

    @Test
    fun narrow920x700Settings() = runSkikoComposeUiTest(size = Size(920f, 700f)) {
        shot("narrow", "920x700", "settings", ShioriRoute.Settings, 920, ShioriTestTags.SETTINGS_SCREEN)
    }

    // --- §9.4 wide windows: the "after" evidence (content column capped, shelf 7 columns) ---

    @Test
    fun wide1400x900Library() = runSkikoComposeUiTest(size = Size(1400f, 900f)) {
        shot("wide", "1400x900", "library", ShioriRoute.Library, 1400, ShioriTestTags.LIBRARY_GRID)
    }

    @Test
    fun wide1400x900More() = runSkikoComposeUiTest(size = Size(1400f, 900f)) {
        shot("wide", "1400x900", "more", ShioriRoute.More, 1400, ShioriTestTags.MORE_SCREEN)
    }

    @Test
    fun wide1400x900Settings() = runSkikoComposeUiTest(size = Size(1400f, 900f)) {
        shot("wide", "1400x900", "settings", ShioriRoute.Settings, 1400, ShioriTestTags.SETTINGS_DETAIL_PANE)
    }

    @Test
    fun wide1400x900Detail() = runSkikoComposeUiTest(size = Size(1400f, 900f)) {
        renderApp(ShioriRoute.Manga("demo.mangadex", detailUrl), 1400)
        awaitTag(ShioriTestTags.MANGA_MENU)
        capture("wide/1400x900-detail")
    }

    @Test
    fun wide1900x1040Library() = runSkikoComposeUiTest(size = Size(1900f, 1040f)) {
        shot("wide", "1900x1040", "library", ShioriRoute.Library, 1900, ShioriTestTags.LIBRARY_GRID)
    }

    @Test
    fun wide1900x1040More() = runSkikoComposeUiTest(size = Size(1900f, 1040f)) {
        shot("wide", "1900x1040", "more", ShioriRoute.More, 1900, ShioriTestTags.MORE_SCREEN)
    }

    @Test
    fun wide1900x1040Settings() = runSkikoComposeUiTest(size = Size(1900f, 1040f)) {
        shot("wide", "1900x1040", "settings", ShioriRoute.Settings, 1900, ShioriTestTags.SETTINGS_DETAIL_PANE)
    }

    @Test
    fun wide1900x1040Onboarding() = runSkikoComposeUiTest(size = Size(1900f, 1040f)) {
        shot(
            "wide",
            "1900x1040",
            "onboarding",
            ShioriRoute.Library,
            1900,
            ShioriTestTags.ONBOARDING_SCREEN,
            settings = ShioriSettings(onboardingDone = false, themeMode = ThemeMode.DARK),
        )
    }

    @Test
    fun wide2560x1440Library() = runSkikoComposeUiTest(size = Size(2560f, 1440f)) {
        shot("wide", "2560x1440", "library", ShioriRoute.Library, 2560, ShioriTestTags.LIBRARY_GRID)
    }

    @Test
    fun wide2560x1440More() = runSkikoComposeUiTest(size = Size(2560f, 1440f)) {
        shot("wide", "2560x1440", "more", ShioriRoute.More, 2560, ShioriTestTags.MORE_SCREEN)
    }

    @Test
    fun wide2560x1440Settings() = runSkikoComposeUiTest(size = Size(2560f, 1440f)) {
        shot("wide", "2560x1440", "settings", ShioriRoute.Settings, 2560, ShioriTestTags.SETTINGS_DETAIL_PANE)
    }

    @Test
    fun wide2560x1440Detail() = runSkikoComposeUiTest(size = Size(2560f, 1440f)) {
        renderApp(ShioriRoute.Manga("demo.mangadex", detailUrl), 2560)
        awaitTag(ShioriTestTags.MANGA_MENU)
        capture("wide/2560x1440-detail")
    }

    @Test
    fun wide2560x1440Onboarding() = runSkikoComposeUiTest(size = Size(2560f, 1440f)) {
        shot(
            "wide",
            "2560x1440",
            "onboarding",
            ShioriRoute.Library,
            2560,
            ShioriTestTags.ONBOARDING_SCREEN,
            settings = ShioriSettings(onboardingDone = false, themeMode = ThemeMode.DARK),
        )
    }

    @Test
    fun wide2560x1440SourceGrid() = runSkikoComposeUiTest(size = Size(2560f, 1440f)) {
        renderApp(ShioriRoute.SourceBrowse("demo.mangadex"), 2560)
        awaitTag(ShioriTestTags.manga(sourceFirstUrl))
        capture("wide/2560x1440-source-grid")
    }
}
