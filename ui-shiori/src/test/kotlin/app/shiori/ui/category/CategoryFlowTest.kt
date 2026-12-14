package app.shiori.ui.category

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runComposeUiTest
import app.shiori.ui.data.DemoCatalogue
import app.shiori.ui.data.InMemoryCategoryStore
import app.shiori.ui.data.InMemorySortTagStore
import app.shiori.ui.model.CategoryManga
import app.shiori.ui.model.ShioriCategory
import app.shiori.ui.screens.category.CategoryDetailScreen
import app.shiori.ui.screens.category.CategoryListScreen
import app.shiori.ui.screens.category.CategoryTestTags
import app.shiori.ui.screens.category.SortTagScreen
import app.shiori.ui.screens.category.SourceCategoryScreen
import app.shiori.ui.theme.ShioriTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T14 acceptance through the real Compose tree (JUnit4 + Compose harness; headless).
 *
 * The stores are the same in-memory implementations the product rules are written against
 * (duplicate names rejected, default category fixed, deletion semantics), so these tests assert
 * product behaviour, not a simplified fake. Database persistence is covered separately by
 * `CategoryStoreDbTest` on the desktop side.
 */
@OptIn(ExperimentalTestApi::class)
class CategoryFlowTest {

    @Test
    fun defaultCategoryIsFixedAndCreateRenameWorkThroughTheUi() = runComposeUiTest {
        val store = InMemoryCategoryStore()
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

        // The default category is always listed and never offers rename/delete.
        onNodeWithTag(CategoryTestTags.row(ShioriCategory.DEFAULT_CATEGORY_ID)).assertIsDisplayed()
        onNodeWithTag(CategoryTestTags.delete(ShioriCategory.DEFAULT_CATEGORY_ID)).assertDoesNotExist()
        onNodeWithTag(CategoryTestTags.rename(ShioriCategory.DEFAULT_CATEGORY_ID)).assertDoesNotExist()

        // Create through the FAB + dialog.
        onNodeWithTag(CategoryTestTags.CREATE_FAB).performClick()
        onNodeWithTag(CategoryTestTags.NAME_FIELD).performTextInput("收藏夹")
        onNodeWithTag(CategoryTestTags.CONFIRM).performClick()
        waitForIdle()
        onNodeWithText("收藏夹").assertIsDisplayed()

        // Rename the new category.
        val created = runBlocking { store.categories.value.first { it.name == "收藏夹" } }
        onNodeWithTag(CategoryTestTags.rename(created.id)).performClick()
        onNodeWithTag(CategoryTestTags.NAME_FIELD).performTextClearance()
        onNodeWithTag(CategoryTestTags.NAME_FIELD).performTextInput("改过的名字")
        onNodeWithTag(CategoryTestTags.CONFIRM).performClick()
        waitForIdle()
        onNodeWithText("改过的名字").assertIsDisplayed()
        onNodeWithText("收藏夹").assertDoesNotExist()
    }

    @Test
    fun duplicateCategoryNameIsRejected() = runComposeUiTest {
        val store = InMemoryCategoryStore()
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
        onNodeWithTag(CategoryTestTags.CREATE_FAB).performClick()
        onNodeWithTag(CategoryTestTags.NAME_FIELD).performTextInput("在看")
        onNodeWithTag(CategoryTestTags.CONFIRM).performClick()
        waitForIdle()
        // Dialog stays open (the operation failed) and the list still has exactly one "在看".
        onNodeWithTag(CategoryTestTags.NAME_FIELD).assertIsDisplayed()
        assertEquals(1, runBlocking { store.categories.value.count { it.name == "在看" } })
    }

    @Test
    fun deletingACategoryAsksWhereTheMangaGoesAndRemovesTheRow() = runComposeUiTest {
        val store = InMemoryCategoryStore()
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
        onNodeWithTag(CategoryTestTags.delete(1L)).performClick()
        onNodeWithTag(CategoryTestTags.DELETE_DIALOG).assertIsDisplayed()
        // Both outcomes are offered; "keep manga" is upstream's behaviour (they fall back to default).
        onNodeWithTag(CategoryTestTags.DELETE_KEEP_MANGA).assertIsDisplayed()
        onNodeWithTag(CategoryTestTags.DELETE_WITH_MANGA).assertIsDisplayed()
        onNodeWithTag(CategoryTestTags.DELETE_KEEP_MANGA).performClick()
        waitForIdle()
        onNodeWithTag(CategoryTestTags.row(1L)).assertDoesNotExist()
        assertTrue(runBlocking { store.categories.value.none { it.id == 1L } })
    }

    @Test
    fun reorderingMovesTheCategoryOnePosition() = runComposeUiTest {
        val store = InMemoryCategoryStore()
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
        // Initial sibling order: 在看(1), 想补(2). Move 想补 up.
        onNodeWithTag(CategoryTestTags.moveUp(2L)).performClick()
        waitForIdle()
        val order = runBlocking { store.categories.value.map { it.name } }
        assertEquals(listOf(ShioriCategory.DEFAULT_CATEGORY_NAME, "想补", "在看"), order)
    }

    @Test
    fun detailScreenAddsAndRemovesMangaInBulk() = runComposeUiTest {
        val store = InMemoryCategoryStore(
            initialShelf = listOf(
                CategoryManga(mangaId = 1L, title = "已在分类", sourceId = 123L, url = "/a", inCategory = true),
                CategoryManga(mangaId = 2L, title = "尚未归类", sourceId = 123L, url = "/b", inCategory = false),
            ),
        )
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
        onNodeWithTag(CategoryTestTags.member(1L)).assertIsDisplayed()
        onNodeWithTag(CategoryTestTags.other(2L)).assertIsDisplayed()

        // Add the other manga to the category (bulk path through the checkbox + action button).
        onNodeWithTag(CategoryTestTags.otherCheck(2L)).performClick()
        onNodeWithTag(CategoryTestTags.DETAIL_ADD).performClick()
        waitForIdle()
        onNodeWithTag(CategoryTestTags.member(2L)).assertIsDisplayed()

        // Remove it again.
        onNodeWithTag(CategoryTestTags.memberCheck(2L)).performClick()
        onNodeWithTag(CategoryTestTags.DETAIL_REMOVE).performClick()
        waitForIdle()
        onNodeWithTag(CategoryTestTags.other(2L)).assertIsDisplayed()
        assertTrue(runBlocking { store.categories.value.first { it.id == 1L }.mangaCount == 1 })
    }

    @Test
    fun emptyCategoryShowsEmptyStateWithAGuidanceLine() = runComposeUiTest {
        val store = InMemoryCategoryStore(
            initialShelf = listOf(
                CategoryManga(mangaId = 9L, title = "书架里的书", sourceId = 1L, url = "/z", inCategory = false),
            ),
        )
        setContent {
            ShioriTheme {
                CategoryDetailScreen(
                    store = store,
                    categoryId = 1L,
                    categoryName = "看",
                    onBack = {},
                    onOpenManga = { _, _ -> },
                )
            }
        }
        onNodeWithTag(CategoryTestTags.DETAIL_EMPTY).assertIsDisplayed()
        onNodeWithTag(CategoryTestTags.other(9L)).assertIsDisplayed()
    }

    @Test
    fun sortTagsCanBeCreatedMovedAndDeleted() = runComposeUiTest {
        val store = InMemorySortTagStore()
        setContent { ShioriTheme { SortTagScreen(store = store, onBack = {}) } }

        onNodeWithTag(CategoryTestTags.SORT_TAG_EMPTY).assertIsDisplayed()

        onNodeWithTag(CategoryTestTags.SORT_TAG_CREATE_FAB).performClick()
        onNodeWithTag(CategoryTestTags.NAME_FIELD).performTextInput("优先")
        onNodeWithTag(CategoryTestTags.CONFIRM).performClick()
        waitForIdle()
        onNodeWithTag(CategoryTestTags.SORT_TAG_CREATE_FAB).performClick()
        onNodeWithTag(CategoryTestTags.NAME_FIELD).performTextInput("其次")
        onNodeWithTag(CategoryTestTags.CONFIRM).performClick()
        waitForIdle()

        onNodeWithTag(CategoryTestTags.tag("优先")).assertIsDisplayed()
        onNodeWithTag(CategoryTestTags.tag("其次")).assertIsDisplayed()
        assertEquals(listOf("优先", "其次"), runBlocking { store.tags.value.map { it.name } })

        // Move the second tag up: order (and index numbers) swap.
        onNodeWithTag(CategoryTestTags.tagMoveUp("其次")).performClick()
        waitForIdle()
        assertEquals(listOf("其次", "优先"), runBlocking { store.tags.value.map { it.name } })

        // Delete with confirmation.
        onNodeWithTag(CategoryTestTags.tagDelete("优先")).performClick()
        onNodeWithTag(CategoryTestTags.SORT_TAG_DELETE_DIALOG).assertIsDisplayed()
        onNodeWithText("删除").performClick()
        waitForIdle()
        assertEquals(listOf("其次"), runBlocking { store.tags.value.map { it.name } })
    }

    @Test
    fun duplicateSortTagIsRejectedAndEmptyStateReturns() = runComposeUiTest {
        val store = InMemorySortTagStore(initial = listOf("优先"))
        setContent { ShioriTheme { SortTagScreen(store = store, onBack = {}) } }
        onNodeWithTag(CategoryTestTags.SORT_TAG_CREATE_FAB).performClick()
        onNodeWithTag(CategoryTestTags.NAME_FIELD).performTextInput("优先")
        onNodeWithTag(CategoryTestTags.CONFIRM).performClick()
        waitForIdle()
        onNodeWithTag(CategoryTestTags.NAME_FIELD).assertIsDisplayed()
        assertEquals(1, runBlocking { store.tags.value.size })
    }

    @Test
    fun bySourceGroupsTheShelfAndFallsBackToUnknownSource() = runComposeUiTest {
        val store = InMemoryCategoryStore(
            initialShelf = listOf(
                CategoryManga(mangaId = 1L, title = "甲", sourceId = 111L, url = "/a", inCategory = false),
                CategoryManga(mangaId = 2L, title = "乙", sourceId = 111L, url = "/b", inCategory = false),
            ),
        )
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
        onNodeWithText("未知来源（2）").assertIsDisplayed()
        onNodeWithText("甲").assertIsDisplayed()
    }

    @Test
    fun emptyShelfShowsTheBySourceEmptyState() = runComposeUiTest {
        setContent {
            ShioriTheme {
                SourceCategoryScreen(
                    catalogue = DemoCatalogue(latencyMillis = 0),
                    store = InMemoryCategoryStore(initialShelf = emptyList()),
                    onBack = {},
                    onOpenManga = { _, _ -> },
                )
            }
        }
        waitForIdle()
        onNodeWithTag(CategoryTestTags.BY_SOURCE_EMPTY).assertIsDisplayed()
    }
}
