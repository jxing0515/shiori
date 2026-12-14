package app.shiori.ui.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.ScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.NavigateBefore
import androidx.compose.material.icons.automirrored.outlined.NavigateNext
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Book
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.ViewAgenda
import androidx.compose.material.icons.outlined.ViewCarousel
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.shiori.ui.ShioriTestTags
import app.shiori.ui.platform.LocalShioriStrings
import tachiyomi.presentation.core.components.material.padding

/**
 * Single-page viewer: one page fills the screen, paging by tap / keys / wheel.
 *
 * Upstream equivalent: `PagerViewer` with SSIV pages; the tap thirds come from Komikku's
 * `RightAndLeftNavigation` (left third = previous, right third = next, centre = toggle HUD).
 * The halves swap for [ReadingDirection.RIGHT_TO_LEFT] exactly like upstream's inverted regions.
 */
@Composable
internal fun SinglePageViewer(
    page: ReaderPage?,
    zoom: ReaderZoomState,
    direction: ReadingDirection,
    tapZone: app.shiori.ui.settings.TapZoneMode,
    onTapPrev: () -> Unit,
    onTapNext: () -> Unit,
    onTapCenter: () -> Unit,
    onZoom: (Float) -> Unit,
    onWheelNext: () -> Unit,
    onWheelPrev: () -> Unit,
    onPageStateChange: (Int, ReaderPageLoadState) -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .testTag(ShioriTestTags.READER_SURFACE)
            .clipToBounds()
            .pointerInput(direction, tapZone, onTapPrev, onTapNext, onTapCenter) {
                detectTapGestures { offset ->
                    val half = size.width / 2f
                    val third = size.width / 3f
                    val goPrevSide = direction == ReadingDirection.LEFT_TO_RIGHT
                    when (tapZone) {
                        app.shiori.ui.settings.TapZoneMode.THIRDS -> when {
                            offset.x < third -> if (goPrevSide) onTapPrev() else onTapNext()
                            offset.x > third * 2 -> if (goPrevSide) onTapNext() else onTapPrev()
                            else -> onTapCenter()
                        }

                        app.shiori.ui.settings.TapZoneMode.HALVES -> {
                            if (offset.x < half) {
                                if (goPrevSide) onTapPrev() else onTapNext()
                            } else {
                                if (goPrevSide) onTapNext() else onTapPrev()
                            }
                        }

                        app.shiori.ui.settings.TapZoneMode.DISABLED -> onTapCenter()
                    }
                }
            }
            .pointerInput(zoom.isZoomed) {
                if (zoom.isZoomed) {
                    detectDragGestures { change, dragAmount ->
                        change.consume()
                        zoom.pan(dragAmount)
                    }
                }
            }
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        if (event.type != PointerEventType.Scroll) continue
                        val change = event.changes.firstOrNull() ?: continue
                        val scrolledDown = change.scrollDelta.y > 0f
                        if (event.keyboardModifiers.isCtrlPressed) {
                            onZoom(if (scrolledDown) 0.9f else 1.1f)
                        } else if (scrolledDown) {
                            onWheelNext()
                        } else {
                            onWheelPrev()
                        }
                        change.consume()
                    }
                }
            },
    ) {
        if (page != null) {
            ReaderPageImage(
                page = page,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer(
                        scaleX = zoom.scale,
                        scaleY = zoom.scale,
                        translationX = zoom.offset.x,
                        translationY = zoom.offset.y,
                    ),
                onStateChange = { state -> onPageStateChange(page.index, state) },
            )
        }
    }
}

/**
 * Continuous (webtoon) viewer: one vertically scrolling strip, upstream `WebtoonViewer`.
 *
 * Zoom widens the strip beyond the window; the surplus is reachable by dragging horizontally,
 * the same way a zoomed webtoon keeps full-width pages instead of cropping them.
 */
@Composable
internal fun ContinuousViewer(
    pages: List<ReaderPage>,
    listState: LazyListState,
    zoomScale: Float,
    hasNextChapter: Boolean,
    onNextChapter: () -> Unit,
    onPageStateChange: (Int, ReaderPageLoadState) -> Unit,
    modifier: Modifier = Modifier,
) {
    val hScroll = rememberScrollState()
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val columnWidth = maxWidth * zoomScale
        Row(
            modifier = Modifier
                .fillMaxSize()
                .horizontalScroll(hScroll),
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .width(columnWidth)
                    .fillMaxHeight()
                    .testTag(ShioriTestTags.READER_CONTINUOUS),
            ) {
                items(pages, key = { page -> "page-${page.index}-${page.url}" }) { page ->
                    ReaderPageImage(
                        page = page,
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(page.aspectRatio),
                        onStateChange = { state -> onPageStateChange(page.index, state) },
                    )
                }
                item(key = "chapter-end") {
                    ChapterEndCard(
                        hasNextChapter = hasNextChapter,
                        onNextChapter = onNextChapter,
                    )
                }
            }
        }
    }
}

@Composable
private fun ChapterEndCard(hasNextChapter: Boolean, onNextChapter: () -> Unit) {
    val strings = LocalShioriStrings.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(ShioriTestTags.READER_CHAPTER_END)
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = strings.chapterEnd,
            style = MaterialTheme.typography.titleMedium,
            color = Color.White,
        )
        if (hasNextChapter) {
            OutlinedButton(onClick = onNextChapter) {
                Icon(Icons.Outlined.Book, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(strings.continueToNextChapter)
            }
        }
    }
}

/**
 * Reader chrome (upstream: `ReaderNavigationOverlayView` + the bottom reader bar).
 *
 * Everything is a real control so the acceptance can drive it: back, mode, direction, zoom,
 * page slider, previous/next page, previous/next chapter.
 */
@Composable
internal fun ReaderHud(
    title: String,
    chapterName: String,
    pageIndex: Int,
    pageCount: Int,
    decodedCount: Int,
    mode: ReadingMode,
    direction: ReadingDirection,
    zoomScale: Float,
    sourceDescription: String,
    onBack: () -> Unit,
    onPrevPage: () -> Unit,
    onNextPage: () -> Unit,
    onPrevChapter: () -> Unit,
    onNextChapter: () -> Unit,
    onToggleMode: () -> Unit,
    onToggleDirection: () -> Unit,
    onZoomIn: () -> Unit,
    onZoomOut: () -> Unit,
    onZoomReset: () -> Unit,
    onSeek: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalShioriStrings.current
    Column(
        modifier = modifier
            .fillMaxSize()
            .testTag(ShioriTestTags.READER_HUD),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Surface(
            color = Color.Black.copy(alpha = 0.72f),
            contentColor = Color.White,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = MaterialTheme.padding.small, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
            ) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.testTag(ShioriTestTags.READER_BACK),
                ) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = strings.back)
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = chapterName,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = Color.White.copy(alpha = 0.75f),
                    )
                }
                Text(
                    text = strings.pageIndicator(pageIndex + 1, pageCount.coerceAtLeast(1)),
                    modifier = Modifier.testTag(ShioriTestTags.READER_PAGE_INDICATOR),
                    style = MaterialTheme.typography.labelLarge,
                )
                Text(
                    text = "已解码 $decodedCount/${pageCount.coerceAtLeast(1)}",
                    modifier = Modifier.testTag(ShioriTestTags.READER_PAGE_DECODED),
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.6f),
                )
                IconButton(
                    onClick = onToggleMode,
                    modifier = Modifier.testTag(ShioriTestTags.READER_MODE_TOGGLE),
                ) {
                    Icon(
                        imageVector = if (mode == ReadingMode.SINGLE_PAGE) {
                            Icons.Outlined.ViewAgenda
                        } else {
                            Icons.Outlined.ViewCarousel
                        },
                        contentDescription = strings.readingModeToggle,
                    )
                }
                IconButton(
                    onClick = onToggleDirection,
                    modifier = Modifier.testTag(ShioriTestTags.READER_DIRECTION_TOGGLE),
                ) {
                    Text(
                        text = if (direction == ReadingDirection.LEFT_TO_RIGHT) "LTR" else "RTL",
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
                IconButton(
                    onClick = onZoomOut,
                    modifier = Modifier.testTag(ShioriTestTags.READER_ZOOM_OUT),
                ) {
                    Icon(Icons.Outlined.Remove, contentDescription = strings.zoomOutLabel)
                }
                Text(
                    text = "${(zoomScale * 100).toInt()}%",
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.testTag(ShioriTestTags.READER_ZOOM_LEVEL),
                )
                IconButton(
                    onClick = onZoomIn,
                    modifier = Modifier.testTag(ShioriTestTags.READER_ZOOM_IN),
                ) {
                    Icon(Icons.Outlined.Add, contentDescription = strings.zoomInLabel)
                }
                IconButton(
                    onClick = onZoomReset,
                    modifier = Modifier.testTag(ShioriTestTags.READER_ZOOM_RESET),
                ) {
                    Icon(Icons.Outlined.RestartAlt, contentDescription = strings.zoomResetLabel)
                }
            }
        }

        Surface(
            color = Color.Black.copy(alpha = 0.72f),
            contentColor = Color.White,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = MaterialTheme.padding.medium, vertical = MaterialTheme.padding.small),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
                ) {
                    IconButton(
                        onClick = onPrevChapter,
                        modifier = Modifier.testTag(ShioriTestTags.READER_PREV_CHAPTER),
                    ) {
                        Icon(Icons.Outlined.Book, contentDescription = strings.prevChapter)
                    }
                    IconButton(
                        onClick = onPrevPage,
                        modifier = Modifier.testTag(ShioriTestTags.READER_PREV_PAGE),
                    ) {
                        Icon(
                            Icons.AutoMirrored.Outlined.NavigateBefore,
                            contentDescription = strings.prevPage,
                        )
                    }
                    Slider(
                        value = pageIndex.toFloat().coerceIn(0f, (pageCount - 1).coerceAtLeast(0).toFloat()),
                        onValueChange = { onSeek(it.toInt()) },
                        valueRange = 0f..(pageCount - 1).coerceAtLeast(1).toFloat(),
                        steps = 0,
                        modifier = Modifier
                            .weight(1f)
                            .testTag(ShioriTestTags.READER_SEEK),
                    )
                    IconButton(
                        onClick = onNextPage,
                        modifier = Modifier.testTag(ShioriTestTags.READER_NEXT_PAGE),
                    ) {
                        Icon(
                            Icons.AutoMirrored.Outlined.NavigateNext,
                            contentDescription = strings.nextPage,
                        )
                    }
                    IconButton(
                        onClick = onNextChapter,
                        modifier = Modifier.testTag(ShioriTestTags.READER_NEXT_CHAPTER),
                    ) {
                        Icon(Icons.Outlined.Book, contentDescription = strings.nextChapter)
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = sourceDescription,
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White.copy(alpha = 0.6f),
                    )
                    Text(
                        text = "${if (mode == ReadingMode.SINGLE_PAGE) strings.readingModeSingle else strings.readingModeContinuous} · " +
                            if (direction == ReadingDirection.LEFT_TO_RIGHT) {
                                strings.readingDirectionLtr
                            } else {
                                strings.readingDirectionRtl
                            },
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White.copy(alpha = 0.6f),
                        modifier = Modifier.testTag(ShioriTestTags.READER_MODE_LABEL),
                    )
                    Text(
                        text = strings.readerKeyHints,
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White.copy(alpha = 0.5f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/** Reader-level failure (chapter pages could not be listed). Shows the reason + retry/back. */
@Composable
internal fun ReaderFailure(message: String, onRetry: () -> Unit, onBack: () -> Unit) {
    val strings = LocalShioriStrings.current
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF121212)),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.testTag(ShioriTestTags.READER_ERROR),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(text = strings.loadFailed(message), color = MaterialTheme.colorScheme.error)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = onRetry) { Text(strings.retry) }
                OutlinedButton(onClick = onBack) { Text(strings.back) }
            }
        }
    }
}

/** A chapter with no pages at all (T6 wiring not done yet, or an empty source response). */
@Composable
internal fun ReaderEmpty(onBack: () -> Unit) {
    val strings = LocalShioriStrings.current
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF121212)),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.testTag(ShioriTestTags.READER_EMPTY),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(text = strings.readerNoPages, color = Color.White)
            Text(
                text = strings.readerNoPagesHint,
                color = Color.White.copy(alpha = 0.6f),
                style = MaterialTheme.typography.bodySmall,
            )
            OutlinedButton(onClick = onBack) { Text(strings.back) }
        }
    }
}

/** Loading state while the page list is being fetched. */
@Composable
internal fun ReaderLoading() {
    val strings = LocalShioriStrings.current
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF121212)),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(12.dp))
            Text(text = strings.readerLoadingPages, color = Color.White)
        }
    }
}
