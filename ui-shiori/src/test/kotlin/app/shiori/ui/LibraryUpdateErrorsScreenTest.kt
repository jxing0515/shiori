package app.shiori.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import app.shiori.ui.data.InMemoryLibraryUpdateErrorStore
import app.shiori.ui.model.LibraryUpdateFailure
import app.shiori.ui.model.LibraryUpdateFailureReason
import app.shiori.ui.platform.HostCapabilities
import app.shiori.ui.platform.LocalShioriHost
import app.shiori.ui.screens.LibraryUpdateErrorsScreen
import app.shiori.ui.theme.ShioriTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T26 — 更新失败列表 through the real Compose tree.
 *
 * Proves what the acceptance asks for: rows show the manga, its **source name** and a **reason**
 * (源不可用 / 网络 / 已下架), grouped by reason; a row opens the manga; delete and clear reach the
 * seam; the empty state is the shared one.
 */
@OptIn(ExperimentalTestApi::class)
class LibraryUpdateErrorsScreenTest {

    private val gone = LibraryUpdateFailure(
        errorId = 1,
        mangaId = 11,
        mangaTitle = "已下架作品",
        mangaUrl = "https://ex.test/gone",
        sourceId = "100",
        sourceName = "测试源",
        reason = LibraryUpdateFailureReason.MANGA_GONE,
        message = "已从源下架：manga not found (HTTP 404)",
        lastUpdate = 1_700_000_000_000L,
    )

    private val network = LibraryUpdateFailure(
        errorId = 2,
        mangaId = 12,
        mangaTitle = "网络失败作品",
        mangaUrl = "https://ex.test/net",
        sourceId = "100",
        sourceName = "测试源",
        reason = LibraryUpdateFailureReason.NETWORK,
        message = "网络错误：connect to host failed: timeout",
        lastUpdate = 1_700_000_100_000L,
    )

    private val unavailable = LibraryUpdateFailure(
        errorId = 3,
        mangaId = 13,
        mangaTitle = "源缺失作品",
        mangaUrl = null,
        sourceId = "200",
        sourceName = "200",
        reason = LibraryUpdateFailureReason.SOURCE_UNAVAILABLE,
        message = "源不可用：source 200 is not installed",
        lastUpdate = 1_700_000_200_000L,
    )

    private fun androidx.compose.ui.test.ComposeUiTest.setScreen(
        store: InMemoryLibraryUpdateErrorStore,
        onOpenManga: (String, String) -> Unit = { _, _ -> },
    ) {
        setContent {
            CompositionLocalProvider(LocalShioriHost provides HostCapabilities.NoOp) {
                ShioriTheme {
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = MaterialTheme.colorScheme.background,
                    ) {
                        LibraryUpdateErrorsScreen(
                            errorStore = store,
                            onBack = {},
                            onOpenManga = onOpenManga,
                        )
                    }
                }
            }
        }
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.LIBUPDATE_ERRORS_SCREEN).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun rendersFailuresWithSourceAndReasonGrouped() = runComposeUiTest {
        val store = InMemoryLibraryUpdateErrorStore(listOf(gone, network, unavailable))
        setScreen(store)

        // Title counts every row.
        assertTrue(onAllNodesWithText("更新失败（3）").fetchSemanticsNodes().isNotEmpty())
        // Group headers are the reasons, in a stable order.
        onNodeWithTag(ShioriTestTags.libUpdateErrorGroup("已从源下架")).assertIsDisplayed()
        onNodeWithTag(ShioriTestTags.libUpdateErrorGroup("网络错误")).assertExists()
        onNodeWithTag(ShioriTestTags.libUpdateErrorGroup("源不可用")).assertExists()
        assertTrue(onAllNodesWithText("已从源下架 · 1 本").fetchSemanticsNodes().isNotEmpty())
        // Each row: title, source name, detail line.
        onNodeWithTag(ShioriTestTags.libUpdateErrorRow(1)).assertIsDisplayed()
        assertTrue(onAllNodesWithText("已下架作品").fetchSemanticsNodes().isNotEmpty())
        assertTrue(onAllNodesWithText("来源：测试源", substring = true).fetchSemanticsNodes().isNotEmpty())
        assertTrue(
            onAllNodesWithText("manga not found (HTTP 404)", substring = true)
                .fetchSemanticsNodes().isNotEmpty(),
        )
        // An unresolved source falls back to the numeric id rather than hiding the row.
        assertTrue(onAllNodesWithText("来源：200", substring = true).fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun tappingARowOpensTheMangaAndMissingUrlIsReported() = runComposeUiTest {
        val store = InMemoryLibraryUpdateErrorStore(listOf(gone, unavailable))
        val opened = mutableListOf<Pair<String, String>>()
        setScreen(store, onOpenManga = { sourceId, url -> opened += sourceId to url })

        onNodeWithTag(ShioriTestTags.libUpdateErrorRow(1)).performClick()
        waitUntil(timeoutMillis = 5_000) { opened.isNotEmpty() }
        assertEquals("100" to "https://ex.test/gone", opened.single())

        // A row whose manga row is gone cannot navigate; it must not pretend to.
        onNodeWithTag(ShioriTestTags.libUpdateErrorRow(3)).performClick()
        assertEquals(1, opened.size)
    }

    @Test
    fun deleteAndClearReachTheStore() = runComposeUiTest {
        val store = InMemoryLibraryUpdateErrorStore(listOf(gone, network, unavailable))
        setScreen(store)

        onNodeWithTag(ShioriTestTags.libUpdateErrorDelete(2)).performClick()
        waitUntil(timeoutMillis = 5_000) { store.deletedIds.isNotEmpty() }
        assertEquals(listOf(listOf(2L)), store.deletedIds)
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.libUpdateErrorRow(2)).fetchSemanticsNodes().isEmpty()
        }

        onNodeWithTag(ShioriTestTags.LIBUPDATE_ERRORS_CLEAR).performClick()
        waitUntil(timeoutMillis = 5_000) { store.clearCalls == 1 }
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.LIBUPDATE_ERRORS_EMPTY).fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(onAllNodesWithText("没有更新失败记录").fetchSemanticsNodes().isNotEmpty())
        assertTrue(
            onAllNodesWithText("源不可用、网络错误或已从源下架的漫画会出现在这里", substring = true)
                .fetchSemanticsNodes().isNotEmpty(),
        )
    }

    @Test
    fun emptyListUsesTheSharedEmptyState() = runComposeUiTest {
        val store = InMemoryLibraryUpdateErrorStore()
        setScreen(store)

        onNodeWithTag(ShioriTestTags.LIBUPDATE_ERRORS_EMPTY).assertIsDisplayed()
        assertTrue(onAllNodesWithText("没有更新失败记录").fetchSemanticsNodes().isNotEmpty())
        assertTrue(onAllNodesWithText("更新失败（0）").fetchSemanticsNodes().isNotEmpty())
    }
}
