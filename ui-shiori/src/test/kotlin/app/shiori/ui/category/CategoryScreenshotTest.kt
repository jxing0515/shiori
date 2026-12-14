package app.shiori.ui.category

import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.runComposeUiTest
import app.shiori.ui.data.DemoCatalogue
import app.shiori.ui.data.InMemoryCategoryStore
import app.shiori.ui.data.InMemorySortTagStore
import app.shiori.ui.model.CategoryManga
import app.shiori.ui.screens.category.CategoryDetailScreen
import app.shiori.ui.screens.category.CategoryListScreen
import app.shiori.ui.screens.category.SortTagScreen
import app.shiori.ui.screens.category.SourceCategoryScreen
import app.shiori.ui.theme.ShioriTheme
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO

/**
 * Renders the four T14 screens through the real Compose tree and writes PNGs to
 * `docs/evidence/` (`t14-*.png`) — screenshot evidence without a human at the window.
 */
@OptIn(ExperimentalTestApi::class)
class CategoryScreenshotTest {

    private val evidenceDir: File
        get() = File(System.getProperty("shiori.evidenceDir") ?: "build/evidence").apply { mkdirs() }

    private val shelf = listOf(
        CategoryManga(1L, "海贼王", 111L, "/one-piece", inCategory = true, author = "尾田荣一郎", unreadCount = 3),
        CategoryManga(2L, "深海图书馆", 111L, "/deep-sea", inCategory = true, author = "测试作者", unreadCount = 0),
        CategoryManga(3L, "来自异世界的她", 222L, "/another-world", inCategory = false, author = "某作者", unreadCount = 1),
    )

    @Test
    fun categoryListScreenshot() = runComposeUiTest {
        val store = InMemoryCategoryStore(initialShelf = shelf)
        setContent {
            ShioriTheme {
                CategoryListScreen(
                    store = store,
                    onBack = {},
                    onOpenCategory = {},
                    onOpenSortTags = {},
                    onOpenSourceCategories = {},
                )
            }
        }
        waitForIdle()
        capture("t14-01-category-list")
    }

    @Test
    fun categoryDetailScreenshot() = runComposeUiTest {
        val store = InMemoryCategoryStore(initialShelf = shelf)
        setContent {
            ShioriTheme {
                CategoryDetailScreen(
                    store = store,
                    categoryId = 1L,
                    categoryName = "在看",
                    onBack = {},
                    onOpenManga = { _, _ -> },
                )
            }
        }
        waitForIdle()
        capture("t14-02-category-detail")
    }

    @Test
    fun sortTagsScreenshot() = runComposeUiTest {
        val store = InMemorySortTagStore(initial = listOf("优先", "在追", "完结"))
        setContent { ShioriTheme { SortTagScreen(store = store, onBack = {}) } }
        waitForIdle()
        capture("t14-03-sort-tags")
    }

    @Test
    fun bySourceScreenshot() = runComposeUiTest {
        val store = InMemoryCategoryStore(initialShelf = shelf)
        setContent {
            ShioriTheme {
                SourceCategoryScreen(
                    catalogue = DemoCatalogue(latencyMillis = 0),
                    store = store,
                    onBack = {},
                    onOpenManga = { _, _ -> },
                )
            }
        }
        waitForIdle()
        capture("t14-04-by-source")
    }

    private fun ComposeUiTest.capture(name: String) {
        val image = onRoot().captureToImage().toAwtImage()
        ImageIO.write(image, "png", File(evidenceDir, "$name.png"))
    }
}
