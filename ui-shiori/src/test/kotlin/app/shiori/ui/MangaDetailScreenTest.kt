package app.shiori.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.runComposeUiTest
import app.shiori.ui.data.Catalogue
import app.shiori.ui.data.DemoLibraryStore
import app.shiori.ui.data.Downloads
import app.shiori.ui.data.InMemoryMangaDetailStore
import app.shiori.ui.model.CataloguePage
import app.shiori.ui.model.ChapterItem
import app.shiori.ui.model.ChapterReadFilter
import app.shiori.ui.model.ChapterSortMode
import app.shiori.ui.model.DownloadQueueState
import app.shiori.ui.model.LibraryRemoval
import app.shiori.ui.model.MangaDetails
import app.shiori.ui.model.MangaEdit
import app.shiori.ui.model.MangaStatus
import app.shiori.ui.model.MangaSummary
import app.shiori.ui.model.SourceRef
import app.shiori.ui.model.withEdit
import app.shiori.ui.platform.HostCapabilities
import app.shiori.ui.platform.LocalShioriHost
import app.shiori.ui.screens.MangaScreen
import app.shiori.ui.theme.ShioriTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T24 — the manga detail page's action surface, driven through the real Compose tree.
 *
 * The screen talks to three seams, and these tests assert against all of them:
 *  - the [Catalogue] (what the source returns),
 *  - the [InMemoryMangaDetailStore] (what was written: overrides, chapter flags, read flags,
 *    removal choices),
 *  - the [Downloads] seam (what was queued).
 *
 * The fake catalogue mimics the production `ProgressAwareCatalogue`: it applies the store's edit and
 * chapter view on every `details()` call and overlays the persisted read flags. That is what makes
 * the remount test meaningful — after the screen is recreated the override must still show up,
 * because it was written to the store and not to the screen's state.
 */
@OptIn(ExperimentalTestApi::class)
class MangaDetailScreenTest {

    private val sourceManga = MangaSummary(
        sourceId = SOURCE_ID,
        url = MANGA_URL,
        title = "源标题",
        author = "源作者",
        artist = "源作画",
        description = "源简介",
        genres = listOf("奇幻", "冒险"),
        status = MangaStatus.ONGOING,
        thumbnailUrl = "https://ex.test/cover.jpg",
    )

    private val sourceChapters = listOf(
        chapter("ch1", "第 1 话", number = 1f, uploadedAt = 1_000L, read = false),
        chapter("ch2", "第 2 话", number = 2f, uploadedAt = 2_000L, read = true),
        chapter("ch3", "第 3 话", number = 3f, uploadedAt = 3_000L, read = false),
    )

    private fun chapter(url: String, name: String, number: Float, uploadedAt: Long, read: Boolean) =
        ChapterItem(
            url = "$MANGA_URL/$url",
            name = name,
            chapterNumber = number,
            uploadedAt = uploadedAt,
            read = read,
            pageCount = 12,
        )

    private fun urlOf(chapter: ChapterItem) = chapter.url

    /** Production-equivalent decoration: applies the persisted override/flags/read state. */
    private class DetailCatalogue(
        private val store: InMemoryMangaDetailStore,
        private val source: MangaSummary,
        private val chapters: List<ChapterItem>,
    ) : Catalogue {
        override val description: String = "test catalogue"
        override val isDemo: Boolean = true

        override suspend fun sources(): List<SourceRef> = emptyList()

        override suspend fun popular(sourceId: String, page: Int) = emptyPage()

        override suspend fun latest(sourceId: String, page: Int) = emptyPage()

        override suspend fun search(sourceId: String, query: String, page: Int) = emptyPage()

        override suspend fun details(sourceId: String, mangaUrl: String): MangaDetails {
            val edit = store.edit(sourceId, mangaUrl)
            val view = store.chapterView(sourceId, mangaUrl)
            val withReadState = chapters.map { item ->
                store.readState(sourceId, mangaUrl, item.url)?.let { item.copy(read = it) } ?: item
            }
            return MangaDetails(
                manga = source.withEdit(edit),
                chapters = withReadState,
                edit = edit,
                sourceManga = source,
                chapterView = view,
            )
        }

        private fun emptyPage() = CataloguePage(emptyList(), hasNextPage = false)
    }

    private class RecordingDownloads : Downloads {
        val enqueued = mutableListOf<String>()
        private val queue = MutableStateFlow(DownloadQueueState())
        override val state = queue

        override suspend fun enqueueChapter(details: MangaDetails, chapter: ChapterItem): Boolean {
            enqueued += chapter.url
            return true
        }

        override suspend fun downloadedChapterUrls(sourceId: String, mangaUrl: String): Set<String> =
            emptySet()

        override suspend fun pause() = Unit
        override suspend fun resume() = Unit
        override suspend fun cancel(chapterId: Long) = Unit
        override suspend fun retry(chapterId: Long) = Unit
        override suspend fun remove(chapterId: Long) = Unit
        override suspend fun cancelAll() = Unit
        override suspend fun removeCompleted() = Unit
        override suspend fun refreshDownloaded() = Unit
        override suspend fun setConcurrency(concurrency: Int) = Unit
    }

    private class RecordingHost : HostCapabilities {
        val clipboard = mutableListOf<String>()
        override fun openUri(uri: String) = Unit
        override fun openDirectory(path: String) = Unit
        override fun copyToClipboard(text: String) {
            clipboard += text
        }
    }

    private fun ComposeUiTest.setDetailContent(
        store: InMemoryMangaDetailStore,
        library: DemoLibraryStore = DemoLibraryStore(),
        downloads: Downloads = Downloads.Unavailable,
        host: HostCapabilities = HostCapabilities.NoOp,
        onOpenChapter: (MangaDetails, ChapterItem) -> Unit = { _, _ -> },
        onBack: () -> Unit = {},
        remount: MutableIntState? = null,
    ) {
        val catalogue = DetailCatalogue(store, sourceManga, sourceChapters)
        setContent {
            CompositionLocalProvider(LocalShioriHost provides host) {
                ShioriTheme {
                    key(remount?.intValue ?: 0) {
                        MangaScreen(
                            catalogue = catalogue,
                            libraryStore = library,
                            sourceId = SOURCE_ID,
                            mangaUrl = MANGA_URL,
                            onBack = onBack,
                            onOpenChapter = onOpenChapter,
                            downloads = downloads,
                            detailStore = store,
                        )
                    }
                }
            }
        }
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.MANGA_SCREEN).fetchSemanticsNodes().isNotEmpty()
        }
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithText(sourceManga.title).fetchSemanticsNodes().isNotEmpty()
        }
    }

    /** Lazy items below the fold are not composed: scroll the real list to the node first. */
    private fun ComposeUiTest.scrollTo(tag: String) {
        onNodeWithTag(ShioriTestTags.MANGA_CONTENT).performScrollToNode(hasTestTag(tag))
    }

    private fun ComposeUiTest.scrollToChapter(chapter: ChapterItem) {
        scrollTo(ShioriTestTags.chapter(urlOf(chapter)))
    }

    private fun ComposeUiTest.clickStartReading() {
        onNodeWithTag(ShioriTestTags.MANGA_CONTENT).performScrollToNode(hasText("开始阅读"))
        onNode(hasText("开始阅读")).performClick()
    }

    private fun ComposeUiTest.openMenu(tag: String) {
        onNodeWithTag(ShioriTestTags.MANGA_MENU).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag(tag).performClick()
    }

    // --- edit ---------------------------------------------------------------------------

    @Test
    fun editWritesOnlyOverridesAndShowsThemInsteadOfTheSourceValues() = runComposeUiTest {
        val store = InMemoryMangaDetailStore()
        setDetailContent(store)

        openMenu(ShioriTestTags.MANGA_MENU_EDIT)
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.MANGA_EDIT_DIALOG).fetchSemanticsNodes().isNotEmpty()
        }

        // The source's own values are visible as the dialog's hints.
        onNodeWithTag(ShioriTestTags.MANGA_EDIT_SOURCE_HINT).assertIsDisplayed()
        assertTrue(
            "the dialog must show the source title, not only the effective one",
            onAllNodesWithText("来源：源标题").fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue(
            "the dialog must show the source author as a hint",
            onAllNodesWithText("来源：源作者").fetchSemanticsNodes().isNotEmpty(),
        )

        onNodeWithTag(ShioriTestTags.MANGA_EDIT_TITLE).performTextClearance()
        onNodeWithTag(ShioriTestTags.MANGA_EDIT_TITLE).performTextInput("自定义标题")
        onNodeWithTag(ShioriTestTags.MANGA_EDIT_SAVE).performClick()

        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithText("自定义标题").fetchSemanticsNodes().isNotEmpty()
        }
        val edit = store.edit(SOURCE_ID, MANGA_URL)
        assertEquals("自定义标题", edit.title)
        // Only the edited field is overridden; nothing else was copied into the override record.
        assertEquals(null, edit.author)
        assertEquals(null, edit.description)
        // And the source record itself is untouched.
        assertEquals("源标题", sourceManga.title)
        assertEquals("源作者", sourceManga.author)

        // Reset: "恢复源数据" fills the fields from the source and saving drops the override.
        openMenu(ShioriTestTags.MANGA_MENU_EDIT)
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.MANGA_EDIT_RESET).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag(ShioriTestTags.MANGA_EDIT_RESET).performClick()
        onNodeWithTag(ShioriTestTags.MANGA_EDIT_SAVE).performClick()
        waitUntil(timeoutMillis = 5_000) { store.edit(SOURCE_ID, MANGA_URL).isEmpty }
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithText("源标题").fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun editSurvivesLeavingAndReopeningTheScreen() = runComposeUiTest {
        val store = InMemoryMangaDetailStore()
        val remount = mutableIntStateOf(0)
        setDetailContent(store, remount = remount)

        openMenu(ShioriTestTags.MANGA_MENU_EDIT)
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.MANGA_EDIT_TITLE).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag(ShioriTestTags.MANGA_EDIT_TITLE).performTextClearance()
        onNodeWithTag(ShioriTestTags.MANGA_EDIT_TITLE).performTextInput("自定义标题")
        onNodeWithTag(ShioriTestTags.MANGA_EDIT_SAVE).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithText("自定义标题").fetchSemanticsNodes().isNotEmpty()
        }

        // Recreate the whole screen with fresh state: only the store can carry the override.
        runOnUiThread { remount.intValue += 1 }
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithText("自定义标题").fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(
            "the re-created screen must show the override, not the source title",
            onAllNodesWithText("源标题").fetchSemanticsNodes().isEmpty(),
        )
    }

    // --- delete -------------------------------------------------------------------------

    @Test
    fun removeFromLibrarySendsTheExplicitChapterAndDownloadChoices() = runComposeUiTest {
        val store = InMemoryMangaDetailStore()
        val library = DemoLibraryStore(listOf(sourceManga))
        var backCalled = false
        setDetailContent(store, library = library, onBack = { backCalled = true })

        openMenu(ShioriTestTags.MANGA_MENU_REMOVE)
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.MANGA_DELETE_DIALOG).fetchSemanticsNodes().isNotEmpty()
        }

        onNodeWithTag(ShioriTestTags.MANGA_DELETE_CHAPTERS).performClick()
        // No downloads exist in this fixture, so the download checkbox is disabled by design.
        onNodeWithTag(ShioriTestTags.MANGA_DELETE_CONFIRM).performClick()

        waitUntil(timeoutMillis = 5_000) { backCalled }
        assertEquals(1, store.removalCalls.size)
        assertEquals(
            LibraryRemoval(deleteChapters = true, deleteDownloads = false),
            store.removalCalls.single().removal,
        )
        assertEquals(emptyList<MangaSummary>(), library.entries.value)
    }

    // --- sort / filter ------------------------------------------------------------------

    @Test
    fun sortingReordersTheListAndTheContinueReadingTarget() = runComposeUiTest {
        val store = InMemoryMangaDetailStore()
        var opened: ChapterItem? = null
        setDetailContent(store, onOpenChapter = { _, chapter -> opened = chapter })

        // Default source order: the last unread chapter is ch3.
        clickStartReading()
        waitUntil(timeoutMillis = 5_000) { opened != null }
        assertEquals(urlOf(sourceChapters[2]), opened?.url)

        // Sort by chapter number, then flip the direction by choosing the active mode again.
        scrollTo(ShioriTestTags.CHAPTER_SORT_BUTTON)
        onNodeWithTag(ShioriTestTags.CHAPTER_SORT_BUTTON).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.chapterSortOption("章节号")).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag(ShioriTestTags.chapterSortOption("章节号")).performClick()
        waitUntil(timeoutMillis = 5_000) {
            store.chapterView(SOURCE_ID, MANGA_URL).sort == ChapterSortMode.NUMBER
        }

        onNodeWithTag(ShioriTestTags.CHAPTER_SORT_BUTTON).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.chapterSortOption("章节号")).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag(ShioriTestTags.chapterSortOption("章节号")).performClick()
        waitUntil(timeoutMillis = 5_000) { store.chapterView(SOURCE_ID, MANGA_URL).descending }

        // Descending by chapter number: ch3, ch2, ch1 -> the last unread chapter is now ch1.
        opened = null
        clickStartReading()
        waitUntil(timeoutMillis = 5_000) { opened != null }
        assertEquals(urlOf(sourceChapters[0]), opened?.url)
    }

    @Test
    fun readFilterChangesTheRenderedChapterSet() = runComposeUiTest {
        val store = InMemoryMangaDetailStore()
        var opened: ChapterItem? = null
        setDetailContent(store, onOpenChapter = { _, chapter -> opened = chapter })

        scrollTo(ShioriTestTags.CHAPTER_FILTER_READ)
        onNodeWithTag(ShioriTestTags.CHAPTER_FILTER_READ).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithText("章节（1 / 3）").fetchSemanticsNodes().isNotEmpty()
        }
        waitUntil(timeoutMillis = 5_000) {
            store.chapterView(SOURCE_ID, MANGA_URL).readFilter == ChapterReadFilter.READ
        }

        // Only the read chapter (ch2) remains; "开始阅读" has no unread row to pick.
        clickStartReading()
        waitUntil(timeoutMillis = 5_000) { opened != null }
        assertEquals(urlOf(sourceChapters[1]), opened?.url)

        scrollTo(ShioriTestTags.CHAPTER_FILTER_UNREAD)
        onNodeWithTag(ShioriTestTags.CHAPTER_FILTER_UNREAD).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithText("章节（2 / 3）").fetchSemanticsNodes().isNotEmpty()
        }
    }

    // --- multi-select -------------------------------------------------------------------

    @Test
    fun longPressSelectsChaptersAndBatchActionsReachTheStore() = runComposeUiTest {
        val store = InMemoryMangaDetailStore()
        setDetailContent(store)

        scrollToChapter(sourceChapters[0])
        onNodeWithTag(ShioriTestTags.chapter(urlOf(sourceChapters[0])))
            .performTouchInput { longClick() }
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.CHAPTER_SELECTION_TOOLBAR).fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(
            "the action bar must report the selection count",
            onAllNodesWithText("已选择 1 项").fetchSemanticsNodes().isNotEmpty(),
        )

        // Batch mark read: the store receives the chapter URL, the row repaints as read.
        onNodeWithTag(ShioriTestTags.CHAPTER_BATCH_READ).performClick()
        waitUntil(timeoutMillis = 5_000) { store.readCalls.isNotEmpty() }
        assertEquals(listOf(urlOf(sourceChapters[0])), store.readCalls.single().chapterUrls)
        assertTrue(store.readCalls.single().read)
        waitUntil(timeoutMillis = 5_000) {
            store.readState(SOURCE_ID, MANGA_URL, urlOf(sourceChapters[0])) == true
        }
        // The read icon lives inside the row's merged semantics, so read it from the unmerged tree.
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.chapterState(urlOf(sourceChapters[0])), useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag(ShioriTestTags.chapterState(urlOf(sourceChapters[0])), useUnmergedTree = true)
            .assert(hasContentDescription("已读"))
        // The action bar is gone again (upstream exits action mode after a batch action).
        assertTrue(
            onAllNodesWithTag(ShioriTestTags.CHAPTER_SELECTION_TOOLBAR).fetchSemanticsNodes().isEmpty(),
        )

        // Select everything with the toolbar action, then mark it all unread.
        scrollToChapter(sourceChapters[1])
        onNodeWithTag(ShioriTestTags.chapter(urlOf(sourceChapters[1])))
            .performTouchInput { longClick() }
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.CHAPTER_SELECT_ALL).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag(ShioriTestTags.CHAPTER_SELECT_ALL).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithText("已选择 3 项").fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag(ShioriTestTags.CHAPTER_BATCH_UNREAD).performClick()
        waitUntil(timeoutMillis = 5_000) { store.readCalls.size == 2 }
        val unreadCall = store.readCalls.last()
        assertEquals(3, unreadCall.chapterUrls.size)
        assertTrue(!unreadCall.read)
    }

    @Test
    fun batchDownloadQueuesEverySelectedChapter() = runComposeUiTest {
        val store = InMemoryMangaDetailStore()
        val downloads = RecordingDownloads()
        setDetailContent(store, downloads = downloads)

        scrollToChapter(sourceChapters[0])
        onNodeWithTag(ShioriTestTags.chapter(urlOf(sourceChapters[0])))
            .performTouchInput { longClick() }
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.CHAPTER_SELECT_ALL).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag(ShioriTestTags.CHAPTER_SELECT_ALL).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithText("已选择 3 项").fetchSemanticsNodes().isNotEmpty()
        }

        onNodeWithTag(ShioriTestTags.CHAPTER_BATCH_DOWNLOAD).performClick()
        waitUntil(timeoutMillis = 5_000) { downloads.enqueued.size == 3 }
        assertEquals(
            sourceChapters.map { urlOf(it) }.toSet(),
            downloads.enqueued.toSet(),
        )
    }

    // --- tracking / share ---------------------------------------------------------------

    @Test
    fun trackingEntryOpensAnHonestNotConnectedExplanation() = runComposeUiTest {
        val store = InMemoryMangaDetailStore()
        setDetailContent(store)

        // The row is part of the detail body (status + "设置跟踪").
        scrollTo(ShioriTestTags.MANGA_TRACKING_ENTRY)
        onNodeWithTag(ShioriTestTags.MANGA_TRACKING_ENTRY).assertIsDisplayed()
        assertTrue(onAllNodesWithText("跟踪服务尚未接入").fetchSemanticsNodes().isNotEmpty())

        onNodeWithTag(ShioriTestTags.MANGA_TRACKING_SETTINGS).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.MANGA_TRACKING_DIALOG).fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(
            "the explanation must name the missing services",
            onAllNodesWithText("MyAnimeList", substring = true).fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue(
            "the explanation must say that progress is stored locally",
            onAllNodesWithText("只保存在本地数据库", substring = true).fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue(
            "the explanation must state that signing in is not possible",
            onAllNodesWithText("无法登录", substring = true).fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue(
            "a tracking dialog must not pretend to be a login screen",
            onAllNodesWithText("密码", substring = true).fetchSemanticsNodes().isEmpty(),
        )
        onNodeWithTag(ShioriTestTags.MANGA_TRACKING_DIALOG_OK).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.MANGA_TRACKING_DIALOG).fetchSemanticsNodes().isEmpty()
        }
    }

    @Test
    fun shareCopiesTheMangaLink() = runComposeUiTest {
        val store = InMemoryMangaDetailStore()
        val host = RecordingHost()
        setDetailContent(store, host = host)

        openMenu(ShioriTestTags.MANGA_MENU_SHARE)
        waitUntil(timeoutMillis = 5_000) { host.clipboard.isNotEmpty() }
        assertEquals(MANGA_URL, host.clipboard.single())
    }

    private companion object {
        const val SOURCE_ID = "100"
        const val MANGA_URL = "https://ex.test/manga/1"
    }
}

