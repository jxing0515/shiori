package app.shiori.ui.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.shiori.ui.ShioriTestTags
import app.shiori.ui.data.Catalogue
import app.shiori.ui.model.MangaDetails
import app.shiori.ui.platform.LocalShioriStrings
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private const val PROGRESS_SAVE_DEBOUNCE_MS = 350L
private const val RESTORED_HINT_MS = 2_500L

/**
 * The Shiori desktop reader (T5) — the desktop replacement for Android's
 * `ReaderActivity` + SubsamplingScaleImageView + ViewPager.
 *
 * Kept interaction semantics (see docs/adr/ADR-0004-reader.md):
 *  - tap thirds / mouse wheel / arrow keys page through the chapter, and the halves swap for RTL
 *    (upstream `RightAndLeftNavigation` + `R2LPagerViewer` inversion);
 *  - paging past the last page moves to the next chapter, before the first page to the previous
 *    one (upstream: the pager's chapter transition page);
 *  - the reading position is written continuously (debounced) and once more on exit through
 *    [ReaderProgressStore], so reopening the chapter resumes where the reader left off;
 *  - [ReadingMode.SINGLE_PAGE] <-> [ReadingMode.CONTINUOUS] can be switched at any time, and the
 *    continuous viewer keeps the current page under the viewport;
 *  - zoom works in both viewers (single page: image scale + drag pan; continuous: strip width).
 *
 * The page list comes from [ChapterPageSource] and the chapter order from the same [Catalogue]
 * the detail screen uses, so this screen never talks to a source or the network itself.
 */
@Composable
fun ReaderScreen(
    sourceId: String,
    mangaUrl: String,
    chapterUrl: String,
    catalogue: Catalogue,
    pageSource: ChapterPageSource,
    progressStore: ReaderProgressStore,
    onBack: () -> Unit,
    onSwitchChapter: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalShioriStrings.current

    var details by remember(sourceId, mangaUrl) { mutableStateOf<MangaDetails?>(null) }
    var pages by remember(chapterUrl) { mutableStateOf<List<ReaderPage>>(emptyList()) }
    var pagesFailure by remember(chapterUrl) { mutableStateOf<String?>(null) }
    var loadingPages by remember(chapterUrl) { mutableStateOf(true) }
    var settings by remember { mutableStateOf(ReaderSettings()) }
    var pageIndex by remember(chapterUrl) { mutableIntStateOf(0) }
    var hudVisible by remember { mutableStateOf(true) }
    var reloadKey by remember(chapterUrl) { mutableIntStateOf(0) }
    var resumedPage by remember(chapterUrl) { mutableStateOf<Int?>(null) }
    val pageStates = remember(chapterUrl) { mutableStateMapOf<Int, ReaderPageLoadState>() }
    // T15: the settings page controls the zoom ceiling; recreating the state when it changes is
    // fine because it only happens while the reader is (re)entering.
    val zoom = remember(chapterUrl, settings.maxZoom) {
        ReaderZoomState(maxScale = settings.maxZoom)
    }
    val focusRequester = remember { FocusRequester() }
    val listState = rememberLazyListState()

    val chapters = details?.chapters.orEmpty()
    val chapterIndex = chapters.indexOfFirst { it.url == chapterUrl }
    val chapter = chapters.getOrNull(chapterIndex)
    val nextChapter = chapters.getOrNull(chapterIndex + 1)
    val prevChapter = chapters.getOrNull(chapterIndex - 1)
    val currentPage = pages.getOrNull(pageIndex)
    val decodedCount = pageStates.values.count { it == ReaderPageLoadState.READY }
    // The page the reader is currently on has finished decoding (test synchronization + a
    // precise "is what I see actually the page I am on" marker for screenshots).
    val currentPageReady = currentPage != null &&
        pageStates[currentPage.index] == ReaderPageLoadState.READY

    // --- data ------------------------------------------------------------------------
    LaunchedEffect(catalogue, sourceId, mangaUrl) {
        runCatching { catalogue.details(sourceId, mangaUrl) }.onSuccess { details = it }
    }

    LaunchedEffect(progressStore) {
        settings = progressStore.loadSettings()
    }

    LaunchedEffect(pageSource, chapterUrl, reloadKey) {
        loadingPages = true
        pagesFailure = null
        val resume = progressStore.loadProgress(sourceId, mangaUrl, chapterUrl)?.pageIndex ?: 0
        try {
            val loaded = pageSource.pages(sourceId, mangaUrl, chapterUrl)
            pages = loaded
            pageIndex = resume.coerceIn(0, (loaded.size - 1).coerceAtLeast(0))
            resumedPage = resume.takeIf { it > 0 && loaded.isNotEmpty() }
        } catch (t: Throwable) {
            pages = emptyList()
            pagesFailure = t.message ?: t::class.simpleName ?: "unknown"
        } finally {
            loadingPages = false
        }
    }

    // Keep the continuous viewer on the current page when the mode flips or the position jumps.
    LaunchedEffect(settings.mode, pageIndex, pages.size) {
        if (settings.mode == ReadingMode.CONTINUOUS && pages.isNotEmpty() &&
            listState.firstVisibleItemIndex != pageIndex
        ) {
            listState.scrollToItem(pageIndex.coerceIn(0, pages.lastIndex))
        }
    }

    // Continuous mode: scrolling is paging.
    LaunchedEffect(listState, pages.size, settings.mode) {
        if (settings.mode != ReadingMode.CONTINUOUS || pages.isEmpty()) return@LaunchedEffect
        snapshotFlow { listState.firstVisibleItemIndex }.collect { visible ->
            val target = visible.coerceIn(0, pages.lastIndex)
            if (target != pageIndex) pageIndex = target
        }
    }

    // --- progress writes --------------------------------------------------------------
    LaunchedEffect(pageIndex, pages.size, chapterUrl) {
        if (pages.isEmpty()) return@LaunchedEffect
        delay(PROGRESS_SAVE_DEBOUNCE_MS)
        progressStore.saveProgress(
            ReaderProgress(sourceId, mangaUrl, chapterUrl, pageIndex, pages.size),
        )
    }

    LaunchedEffect(settings.mode, settings.direction) {
        progressStore.saveSettings(settings)
    }

    // On exit (back button, chapter switch, window close) write the exact final position.
    // Compose cancels this effect's body; `finally` runs inside a non-cancellable block so the
    // database write is not dropped halfway.
    LaunchedEffect(chapterUrl, progressStore) {
        try {
            awaitCancellation()
        } finally {
            withContext(NonCancellable) {
                val total = pages.size
                if (total > 0) {
                    runCatching {
                        progressStore.saveProgress(
                            ReaderProgress(sourceId, mangaUrl, chapterUrl, pageIndex, total),
                        )
                        progressStore.saveSettings(settings.copy(zoom = zoom.scale))
                    }
                }
            }
        }
    }

    // --- actions ------------------------------------------------------------------------
    fun goToPage(target: Int) {
        if (pages.isEmpty()) return
        val clamped = target.coerceIn(0, pages.lastIndex)
        if (clamped != pageIndex) {
            pageIndex = clamped
            if (settings.mode == ReadingMode.SINGLE_PAGE) zoom.reset()
        }
    }

    /** Page-intrinsic paging (HUD buttons never cross the chapter boundary). */
    fun nextPageInChapter() = goToPage(pageIndex + 1)

    fun prevPageInChapter() = goToPage(pageIndex - 1)

    /** Region/wheel/key paging: crossing the boundary flips the chapter, like upstream. */
    fun goNext() {
        if (pageIndex < pages.lastIndex) {
            goToPage(pageIndex + 1)
        } else {
            nextChapter?.let { onSwitchChapter(it.url) }
        }
    }

    fun goPrev() {
        if (pageIndex > 0) {
            goToPage(pageIndex - 1)
        } else {
            prevChapter?.let { onSwitchChapter(it.url) }
        }
    }

    fun switchToNextChapter() {
        nextChapter?.let { onSwitchChapter(it.url) }
    }

    fun switchToPrevChapter() {
        prevChapter?.let { onSwitchChapter(it.url) }
    }

    fun toggleMode() {
        settings = settings.copy(mode = settings.mode.next)
        zoom.reset()
    }

    fun toggleDirection() {
        settings = settings.copy(
            direction = if (settings.direction == ReadingDirection.LEFT_TO_RIGHT) {
                ReadingDirection.RIGHT_TO_LEFT
            } else {
                ReadingDirection.LEFT_TO_RIGHT
            },
        )
    }

    fun zoomBy(factor: Float) {
        zoom.zoomBy(factor)
        settings = settings.copy(zoom = zoom.scale)
    }

    fun resetZoom() {
        zoom.reset()
        settings = settings.copy(zoom = 1f)
    }

    fun handleKey(event: KeyEvent): Boolean {
        if (event.type != KeyEventType.KeyDown) return false
        return when (event.key) {
            Key.Escape -> {
                onBack()
                true
            }

            Key.DirectionRight, Key.PageDown, Key.Spacebar -> {
                goNext()
                true
            }

            Key.DirectionLeft, Key.PageUp -> {
                goPrev()
                true
            }

            // Up/down only page in the pager; the webtoon scrolls natively.
            Key.DirectionDown -> {
                if (settings.mode == ReadingMode.SINGLE_PAGE) {
                    goNext()
                    true
                } else {
                    false
                }
            }

            Key.DirectionUp -> {
                if (settings.mode == ReadingMode.SINGLE_PAGE) {
                    goPrev()
                    true
                } else {
                    false
                }
            }

            Key.MoveHome -> {
                goToPage(0)
                true
            }

            Key.MoveEnd -> {
                goToPage(pages.lastIndex)
                true
            }

            Key.F -> {
                toggleMode()
                true
            }

            Key.R -> {
                toggleDirection()
                true
            }

            Key.H -> {
                hudVisible = !hudVisible
                true
            }

            Key.Equals, Key.NumPadAdd -> {
                zoomBy(1.1f)
                true
            }

            Key.Minus, Key.NumPadSubtract -> {
                zoomBy(0.9f)
                true
            }

            Key.Zero, Key.NumPad0 -> {
                resetZoom()
                true
            }

            Key.LeftBracket -> {
                switchToPrevChapter()
                true
            }

            Key.RightBracket -> {
                switchToNextChapter()
                true
            }

            else -> false
        }
    }

    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    // --- composition ---------------------------------------------------------------------
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF121212))
            .testTag(ShioriTestTags.READER_SCREEN)
            .focusRequester(focusRequester)
            .focusable()
            .onPreviewKeyEvent { handleKey(it) },
    ) {
        val failure = pagesFailure
        when {
            failure != null -> ReaderFailure(
                message = failure,
                onRetry = { reloadKey += 1 },
                onBack = onBack,
            )

            loadingPages -> ReaderLoading()

            pages.isEmpty() -> ReaderEmpty(onBack = onBack)

            settings.mode == ReadingMode.CONTINUOUS -> ContinuousViewer(
                pages = pages,
                listState = listState,
                zoomScale = zoom.scale,
                hasNextChapter = nextChapter != null,
                onNextChapter = ::switchToNextChapter,
                onPageStateChange = { index, state -> pageStates[index] = state },
            )

            else -> SinglePageViewer(
                page = currentPage,
                zoom = zoom,
                direction = settings.direction,
                tapZone = settings.tapZone,
                onTapPrev = ::goPrev,
                onTapNext = ::goNext,
                onTapCenter = { hudVisible = !hudVisible },
                onZoom = ::zoomBy,
                onWheelNext = ::goNext,
                onWheelPrev = ::goPrev,
                onPageStateChange = { index, state -> pageStates[index] = state },
            )
        }

        if (hudVisible) {
            ReaderHud(
                title = details?.manga?.title ?: strings.readerTitle,
                chapterName = chapter?.name ?: chapterUrl,
                pageIndex = pageIndex,
                pageCount = pages.size,
                decodedCount = decodedCount,
                mode = settings.mode,
                direction = settings.direction,
                zoomScale = zoom.scale,
                sourceDescription = pageSource.description,
                onBack = onBack,
                onPrevPage = ::prevPageInChapter,
                onNextPage = ::nextPageInChapter,
                onPrevChapter = ::switchToPrevChapter,
                onNextChapter = ::switchToNextChapter,
                onToggleMode = ::toggleMode,
                onToggleDirection = ::toggleDirection,
                onZoomIn = { zoomBy(1.1f) },
                onZoomOut = { zoomBy(0.9f) },
                onZoomReset = ::resetZoom,
                onSeek = ::goToPage,
            )
        }

        val restored = resumedPage
        if (restored != null) {
            LaunchedEffect(chapterUrl) {
                delay(RESTORED_HINT_MS)
                resumedPage = null
            }
            Text(
                text = strings.readerRestored(restored + 1),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 140.dp)
                    .background(Color.Black.copy(alpha = 0.7f))
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .testTag(ShioriTestTags.READER_RESTORED),
                color = Color.White,
                style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
            )
        }

        // Zero-size marker: present only while the current page's pixels are on screen. Tests wait
        // on it instead of a timer, and screenshots are guaranteed to contain real page content.
        if (currentPageReady) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .size(1.dp)
                    .testTag(ShioriTestTags.READER_PAGE_READY),
            )
        }
    }
}

