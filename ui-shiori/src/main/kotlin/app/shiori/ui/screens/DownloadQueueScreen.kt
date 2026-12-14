package app.shiori.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.shiori.ui.ShioriTestTags
import app.shiori.ui.components.ShioriEmptyState
import app.shiori.ui.components.ShioriTopBar
import app.shiori.ui.data.Downloads
import app.shiori.ui.model.DownloadQueueItem
import app.shiori.ui.model.DownloadQueueState
import app.shiori.ui.model.DownloadStateUi
import app.shiori.ui.model.DownloadedChapterUi
import app.shiori.ui.model.DownloadedLibraryUi
import app.shiori.ui.model.DownloadedMangaUi
import app.shiori.ui.platform.LocalShioriNotifier
import app.shiori.ui.components.ContentColumn
import app.shiori.ui.components.ContentColumnSpec
import app.shiori.ui.components.ContentColumnWidth
import app.shiori.ui.components.ProvideContentColumn
import app.shiori.ui.platform.LocalShioriStrings
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import tachiyomi.presentation.core.components.ListGroupHeader
import tachiyomi.presentation.core.components.Pill
import tachiyomi.presentation.core.components.ScrollbarLazyColumn
import tachiyomi.presentation.core.components.material.padding

/**
 * 下载队列 — T17 port of upstream `DownloadQueueScreen` (chapter list + global controls) plus an
 * upstream-adjacent "已下载" management section (grouped by manga, disk usage, single delete).
 *
 * Everything is driven by [Downloads.state] (a StateFlow): status transitions, page progress,
 * pause/resume and the downloaded-library aggregate appear without polling or a refresh button.
 * Filesystem aggregation lives in the data layer (`DownloadEngine.downloadedLibrary()`); this
 * screen only formats it.
 */
@Composable
fun DownloadQueueScreen(
    downloads: Downloads,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalShioriStrings.current
    val notifier = LocalShioriNotifier.current
    val scope = rememberCoroutineScope()
    val queue by downloads.state.collectAsState()

    // The aggregate includes real disk usage; refresh when the screen opens and whenever the
    // controller has not refreshed yet. (The controller also refreshes on completion changes.)
    LaunchedEffect(downloads) { downloads.refreshDownloaded() }

    fun launchAction(action: suspend () -> Unit) {
        scope.launch {
            runCatching { action() }
                .onFailure { notifier.notify(strings.downloadActionFailed(it.message ?: "unknown")) }
        }
    }

    fun launchAction(action: suspend () -> Unit, onSuccess: () -> Unit) {
        scope.launch {
            runCatching { action() }
                .onSuccess { onSuccess() }
                .onFailure { notifier.notify(strings.downloadActionFailed(it.message ?: "unknown")) }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .testTag(ShioriTestTags.DOWNLOADS_SCREEN),
    ) {
        ProvideContentColumn(ContentColumnSpec(ContentColumnWidth.Lists)) {
            ShioriTopBar(
                title = strings.downloadQueueTitle,
                onBack = onBack,
                actions = {
                    if (queue.active > 0) {
                        IconButton(
                            onClick = {
                                launchAction({ downloads.cancelAll() }) { notifier.notify(strings.downloadCancelAll) }
                            },
                            modifier = Modifier.testTag(ShioriTestTags.DOWNLOADS_CANCEL_ALL),
                        ) {
                            Icon(Icons.Outlined.Cancel, contentDescription = strings.downloadCancelAll)
                        }
                    }
                    if (queue.completed > 0) {
                        IconButton(
                            onClick = {
                                launchAction({ downloads.removeCompleted() }) {
                                    notifier.notify(strings.downloadClearedNotice(queue.completed))
                                }
                            },
                            modifier = Modifier.testTag(ShioriTestTags.DOWNLOADS_CLEAR_COMPLETED),
                        ) {
                            Icon(Icons.Outlined.Delete, contentDescription = strings.downloadClearCompleted)
                        }
                    }
                },
            )

            // T41: the scrolling body is the constrained part; the top bar only indents its content.
            ContentColumn {
                if (queue.total == 0 && queue.downloaded.isEmpty) {
                    ShioriEmptyState(
                        message = strings.downloadQueueEmpty,
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag(ShioriTestTags.DOWNLOADS_EMPTY),
                        hint = strings.downloadQueueEmptyHint,
                    )
                } else {
                    ScrollbarLazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag(ShioriTestTags.DOWNLOADS_LIST),
                    contentPadding = PaddingValues(bottom = MaterialTheme.padding.large),
                ) {
                    item(key = "summary") {
                        QueueSummary(
                            queue = queue,
                            onTogglePause = {
                                launchAction {
                                    if (queue.paused) downloads.resume() else downloads.pause()
                                }
                                notifier.notify(
                                    if (queue.paused) strings.downloadResumed else strings.downloadPaused,
                                )
                            },
                        )
                    }

                    if (queue.total > 0) {
                        item(key = "queue-header") {
                            ListGroupHeader(
                                text = strings.downloadQueueSummary(queue.completed, queue.total),
                            )
                        }
                        items(queue.items.size, key = { index -> "queue-${queue.items[index].chapterId}" }) { index ->
                            val item = queue.items[index]
                            QueueRow(
                                item = item,
                                onCancel = { launchAction { downloads.cancel(item.chapterId) } },
                                onRetry = { launchAction { downloads.retry(item.chapterId) } },
                                onRemove = { launchAction { downloads.remove(item.chapterId) } },
                            )
                        }
                    }

                    if (!queue.downloaded.isEmpty) {
                        item(key = "downloaded-header") {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(
                                        horizontal = MaterialTheme.padding.medium,
                                        vertical = MaterialTheme.padding.small,
                                    )
                                    .testTag(ShioriTestTags.DOWNLOADS_DOWNLOADED_SECTION),
                            ) {
                                Text(
                                    text = strings.downloadDownloadedSection,
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                Text(
                                    text = strings.downloadDownloadedSummary(
                                        queue.downloaded.chapterCount,
                                        formatBytes(queue.downloaded.totalBytes),
                                    ),
                                    modifier = Modifier.testTag(ShioriTestTags.DOWNLOADS_DISK_USAGE),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            }
                        }
                        items(queue.downloaded.groups.size, key = { index -> "group-${queue.downloaded.groups[index].mangaId}" }) { index ->
                            val group = queue.downloaded.groups[index]
                            DownloadedGroup(
                                group = group,
                                onRemove = { chapterId -> launchAction { downloads.remove(chapterId) } },
                            )
                        }
                    }
                    }
                }
            }
        }
    }
}

@Composable
private fun QueueSummary(
    queue: DownloadQueueState,
    onTogglePause: () -> Unit,
) {
    val strings = LocalShioriStrings.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                horizontal = MaterialTheme.padding.medium,
                vertical = MaterialTheme.padding.small,
            )
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(MaterialTheme.padding.medium)
            .testTag(ShioriTestTags.DOWNLOADS_SUMMARY),
        verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = strings.downloadQueueSummary(queue.completed, queue.total),
                style = MaterialTheme.typography.titleSmall,
            )
            Box(modifier = Modifier.weight(1f))
            Pill(
                text = strings.downloadConcurrencyValue(queue.concurrency),
                style = MaterialTheme.typography.labelSmall,
            )
            if (queue.errors > 0) {
                Pill(
                    text = strings.downloadQueueErrors(queue.errors),
                    color = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
        LinearProgressIndicator(
            progress = { queue.overallProgress },
            modifier = Modifier
                .fillMaxWidth()
                .testTag(ShioriTestTags.DOWNLOADS_PROGRESS),
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = if (queue.paused) strings.downloadPaused else strings.downloadQueueActive(queue.active),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
            Box(modifier = Modifier.weight(1f))
            IconButton(
                onClick = onTogglePause,
                modifier = Modifier.testTag(
                    if (queue.paused) ShioriTestTags.DOWNLOADS_RESUME else ShioriTestTags.DOWNLOADS_PAUSE,
                ),
            ) {
                Icon(
                    imageVector = if (queue.paused) Icons.Filled.PlayArrow else Icons.Outlined.Pause,
                    contentDescription = if (queue.paused) strings.downloadResume else strings.downloadPause,
                )
            }
        }
    }
}

@Composable
private fun QueueRow(
    item: DownloadQueueItem,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    onRemove: () -> Unit,
) {
    val strings = LocalShioriStrings.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(ShioriTestTags.downloadRow(item.chapterId))
            .padding(horizontal = MaterialTheme.padding.medium, vertical = MaterialTheme.padding.small),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.chapterName,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = "${item.mangaTitle} · ${stateLabel(item)}" +
                        if (item.totalPages > 0) {
                            " · " + strings.downloadQueuePages(item.downloadedPages, item.totalPages)
                        } else {
                            ""
                        },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = if (item.isError) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            when {
                item.isActive -> IconButton(
                    onClick = onCancel,
                    modifier = Modifier.testTag(ShioriTestTags.downloadCancel(item.chapterId)),
                ) {
                    Icon(Icons.Outlined.Close, contentDescription = strings.downloadCancel)
                }

                item.isComplete -> IconButton(
                    onClick = onRemove,
                    modifier = Modifier.testTag(ShioriTestTags.downloadRemove(item.chapterId)),
                ) {
                    Icon(Icons.Outlined.Delete, contentDescription = strings.downloadRemove)
                }

                else -> {
                    IconButton(
                        onClick = onRetry,
                        modifier = Modifier.testTag(ShioriTestTags.downloadRetry(item.chapterId)),
                    ) {
                        Icon(Icons.Outlined.Refresh, contentDescription = strings.downloadRetry)
                    }
                    IconButton(
                        onClick = onRemove,
                        modifier = Modifier.testTag(ShioriTestTags.downloadRemove(item.chapterId)),
                    ) {
                        Icon(Icons.Outlined.Delete, contentDescription = strings.downloadRemove)
                    }
                }
            }
        }
        if (item.isActive) {
            LinearProgressIndicator(
                progress = { item.progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(ShioriTestTags.downloadProgress(item.chapterId)),
            )
        }
        item.errorMessage?.takeIf { item.isError }?.let { message ->
            Text(
                text = "${errorLabel(item)}：$message",
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
}

@Composable
private fun DownloadedGroup(
    group: DownloadedMangaUi,
    onRemove: (Long) -> Unit,
) {
    val strings = LocalShioriStrings.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(ShioriTestTags.downloadGroup(group.mangaId))
            .padding(horizontal = MaterialTheme.padding.medium, vertical = MaterialTheme.padding.extraSmall),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Outlined.Download,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = group.mangaTitle,
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 6.dp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleSmall,
            )
            Text(
                text = strings.downloadGroupSummary(group.chapters.size, formatBytes(group.totalBytes)),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelSmall,
            )
        }
        group.chapters.forEach { chapter ->
            DownloadedChapterRow(chapter = chapter, onRemove = { onRemove(chapter.chapterId) })
        }
    }
}

@Composable
private fun DownloadedChapterRow(
    chapter: DownloadedChapterUi,
    onRemove: () -> Unit,
) {
    val strings = LocalShioriStrings.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 22.dp, top = 2.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = chapter.chapterName,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodySmall,
        )
        Text(
            text = strings.downloadChapterPagesSummary(chapter.pageCount, formatBytes(chapter.bytes)),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.labelSmall,
        )
        IconButton(
            onClick = onRemove,
            modifier = Modifier.testTag(ShioriTestTags.downloadGroupRemove(chapter.chapterId)),
        ) {
            Icon(Icons.Outlined.Delete, contentDescription = strings.downloadRemove)
        }
    }
}

@Composable
private fun stateLabel(item: DownloadQueueItem): String {
    val strings = LocalShioriStrings.current
    return when (item.state) {
        DownloadStateUi.QUEUING -> strings.downloadStateQueuing
        DownloadStateUi.DOWNLOADING -> strings.downloadStateDownloading
        DownloadStateUi.COMPLETED -> strings.downloadStateCompleted
        DownloadStateUi.ERROR -> strings.downloadStateError
        DownloadStateUi.CANCELED -> strings.downloadStateCanceled
    }
}

@Composable
private fun errorLabel(item: DownloadQueueItem): String {
    val strings = LocalShioriStrings.current
    return when (item.errorKind) {
        "NETWORK" -> strings.downloadErrorNetwork
        "SOURCE_UNAVAILABLE" -> strings.downloadErrorSource
        "STORAGE" -> strings.downloadErrorStorage
        else -> strings.downloadErrorUnknown
    }
}

/** Byte formatting for queue/downloaded sizes (UI-local; no dependency on other screens). */
private fun formatBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> "%.1f MB".format(bytes / (1024f * 1024f))
    bytes >= 1024L -> "%.1f KB".format(bytes / 1024f)
    else -> "$bytes B"
}


