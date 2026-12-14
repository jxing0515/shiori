package app.shiori.ui

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runComposeUiTest
import app.shiori.ui.data.DemoCatalogue
import app.shiori.ui.data.DemoLibraryStore
import app.shiori.ui.model.ShioriBuildInfo
import app.shiori.ui.navigation.ShioriNavigator
import app.shiori.ui.navigation.ShioriRoute
import app.shiori.ui.theme.ShioriTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Acceptance evidence for T4, driven through the real Compose tree (not by calling functions).
 *
 * Covered:
 *  1. 进入源 -> 搜索 -> 看到结果列表 -> 打开详情 -> 看到章节列表  (the task's acceptance path)
 *  2. 加入书架 -> 书架显示该作品
 *  3. UI 进程 classpath 上没有 android.* 类（ADR-0001 D4 硬约束）
 */
@OptIn(ExperimentalTestApi::class)
class ShioriFlowTest {

    private val buildInfo = ShioriBuildInfo(
        appName = "Shiori",
        version = "1.0.0",
        upstreamBaseCommit = "815e1370eba51eb65cb781f41679e192389a3be0",
        dataDirectory = "C:/Users/test/AppData/Roaming/Shiori",
        portedFiles = listOf("ActionButton", "Pill"),
        adaptedFiles = listOf("util/Scrollbar"),
    )

    @Test
    fun enterSourceSearchOpenDetailAndSeeChapterList() = runComposeUiTest {
        val catalogue = DemoCatalogue(latencyMillis = 0)
        val mangaUrl = runBlocking {
            catalogue.popular("demo.mangadex", 1).items.first { it.title == "深海图书馆" }.url
        }
        val chapters = runBlocking {
            catalogue.details("demo.mangadex", mangaUrl).chapters
        }
        assertTrue("demo chapters should exist", chapters.isNotEmpty())

        setContent {
            ShioriTheme {
                ShioriApp(
                    catalogue = catalogue,
                    libraryStore = DemoLibraryStore(),
                    buildInfo = buildInfo,
                )
            }
        }

        // Shell: app name + rail are on screen (visible product name is Shiori).
        onNodeWithTag(ShioriTestTags.NAV_RAIL).assertIsDisplayed()
        assertTrue(onAllNodesWithText("Shiori").fetchSemanticsNodes().isNotEmpty())

        // 1. 浏览 tab -> 源列表
        onNodeWithTag(ShioriTestTags.railItem("browse")).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.source("demo.mangadex")).fetchSemanticsNodes().isNotEmpty()
        }

        // 2. 进入源
        onNodeWithTag(ShioriTestTags.source("demo.mangadex")).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithText("深海图书馆").fetchSemanticsNodes().isNotEmpty()
        }

        // 3. 源内搜索
        onNodeWithContentDescription("搜索").performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.SEARCH_FIELD).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag(ShioriTestTags.SEARCH_FIELD).performTextInput("深海")
        onNodeWithTag(ShioriTestTags.SEARCH_FIELD).performKeyInput { pressKey(Key.Enter) }
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.SEARCH_RESULTS).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithText("深海图书馆").assertIsDisplayed()

        // 4. 打开详情
        onNodeWithText("深海图书馆").performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.MANGA_SCREEN).fetchSemanticsNodes().isNotEmpty()
        }

        // 5. 章节列表可见（滚动到章节头，再验证真实章节行）
        onNodeWithTag(ShioriTestTags.MANGA_CONTENT).performScrollToNode(
            hasTestTag(ShioriTestTags.CHAPTER_HEADER),
        )
        onNodeWithTag(ShioriTestTags.CHAPTER_HEADER).assertIsDisplayed()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithText(chapters.first().name).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithText(chapters.first().name).assertIsDisplayed()
    }

    @Test
    fun bookmarkAddsMangaToLibraryAndLibraryShowsIt() = runComposeUiTest {
        val catalogue = DemoCatalogue(latencyMillis = 0)
        val library = DemoLibraryStore()
        val manga = runBlocking {
            catalogue.popular("demo.mangadex", 1).items.first { it.title == "深海图书馆" }
        }

        setContent {
            ShioriTheme {
                ShioriApp(
                    catalogue = catalogue,
                    libraryStore = library,
                    buildInfo = buildInfo,
                    navigator = ShioriNavigator(
                        ShioriRoute.Manga(manga.sourceId, manga.url),
                    ),
                )
            }
        }

        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.BOOKMARK_TOGGLE).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag(ShioriTestTags.BOOKMARK_TOGGLE).performClick()
        waitUntil(timeoutMillis = 5_000) { library.entries.value.isNotEmpty() }
        assertEquals(1, library.entries.value.size)

        onNodeWithTag(ShioriTestTags.railItem("library")).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithText("1 部作品").fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithText("1 部作品").assertIsDisplayed()
        assertTrue(onAllNodesWithText("深海图书馆").fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun uiClasspathCarriesNoAndroidRuntimeClasses() {
        // ADR-0001 D4 principle 1: an `android.*` class on the UI classpath is an architecture
        // violation. If a dependency ever drags one in, this test fails before the app ships.
        val loader = javaClass.classLoader
        assertNull(
            "android.content.Context leaked onto the UI classpath",
            loader.getResource("android/content/Context.class"),
        )
        assertNull(
            "android.view.View leaked onto the UI classpath",
            loader.getResource("android/view/View.class"),
        )
        assertNull(
            "android.os.Build leaked onto the UI classpath",
            loader.getResource("android/os/Build.class"),
        )
    }
}
