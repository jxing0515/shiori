package app.shiori.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.shiori.ui.ShioriTestTags
import app.shiori.ui.components.ShioriEmptyState
import app.shiori.ui.components.ShioriTopBar
import app.shiori.ui.components.formatDate
import app.shiori.ui.data.LibraryUpdateErrorStore
import app.shiori.ui.model.LibraryUpdateFailure
import app.shiori.ui.model.LibraryUpdateFailureReason
import app.shiori.ui.platform.LocalShioriNotifier
import app.shiori.ui.components.ContentColumn
import app.shiori.ui.components.ContentColumnSpec
import app.shiori.ui.components.ContentColumnWidth
import app.shiori.ui.components.ProvideContentColumn
import app.shiori.ui.platform.LocalShioriStrings
import kotlinx.coroutines.launch
import tachiyomi.presentation.core.components.ListGroupHeader
import tachiyomi.presentation.core.components.ScrollbarLazyColumn
import tachiyomi.presentation.core.components.material.padding

/**
 * T26 — 更新失败列表 (upstream `LibraryUpdateErrorScreen` + `LibraryUpdateErrorWithRelations`).
 *
 * Rebuilt at the screen layer: upstream's version is app-module Compose that depends on `AppBar`,
 * `FastScrollLazyColumn`, `MangaCover`, `SwipeToDismissBox` and a selection/migrate action mode.
 * Kept here are the semantics that matter for "why did my update fail?":
 *
 *  - rows grouped by failure reason (upstream groups by the stored error message; the message text
 *    here is `源不可用：…` / `网络错误：…` / `已从源下架：…`, so the groups are the same thing);
 *  - each row shows the manga title, the source name and the reason detail;
 *  - tapping a row opens the manga detail; a row can be deleted, and the whole list can be cleared.
 *
 * Data comes from the tables upstream already uses (`library_update_error` +
 * `library_update_error_message`), so a check's failures survive a restart until the next
 * successful re-check clears that manga.
 */
@Composable
fun LibraryUpdateErrorsScreen(
    errorStore: LibraryUpdateErrorStore?,
    onBack: () -> Unit,
    onOpenManga: (sourceId: String, mangaUrl: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalShioriStrings.current
    val notifier = LocalShioriNotifier.current
    val scope = rememberCoroutineScope()
    val store = errorStore ?: LibraryUpdateErrorStore.Unavailable
    val failures by store.errors.collectAsState()

    LaunchedEffect(errorStore) {
        runCatching { errorStore?.refresh() }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .testTag(ShioriTestTags.LIBUPDATE_ERRORS_SCREEN),
    ) {
        ProvideContentColumn(ContentColumnSpec(ContentColumnWidth.Lists)) {
            ShioriTopBar(
                title = strings.updateErrorsTitle(failures.size),
                onBack = onBack,
                actions = {
                    IconButton(
                        onClick = {
                            scope.launch {
                                runCatching { store.clear() }
                                notifier.notify(strings.updateErrorsCleared)
                            }
                        },
                        enabled = failures.isNotEmpty(),
                        modifier = Modifier.testTag(ShioriTestTags.LIBUPDATE_ERRORS_CLEAR),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.DeleteSweep,
                            contentDescription = strings.updateErrorsClear,
                        )
                    }
                },
            )

            // T41: the scrolling body is the constrained part; the top bar only indents its content.
            ContentColumn {
                if (failures.isEmpty()) {
                    ShioriEmptyState(
                        message = strings.updateErrorsEmpty,
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag(ShioriTestTags.LIBUPDATE_ERRORS_EMPTY),
                        hint = strings.updateErrorsEmptyHint,
                    )
                } else {
                    val listState = rememberLazyListState()
                    ScrollbarLazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag(ShioriTestTags.LIBUPDATE_ERRORS_LIST),
                        state = listState,
                        contentPadding = PaddingValues(vertical = MaterialTheme.padding.small),
                    ) {
                        // Grouped by reason in a stable order, newest check first inside a group.
                        LibraryUpdateFailureReason.entries.forEach { reason ->
                            val grouped = failures
                                .filter { it.reason == reason }
                                .sortedByDescending { it.lastUpdate }
                            if (grouped.isEmpty()) return@forEach
                            item(key = "error-group-${reason.name}") {
                                ListGroupHeader(
                                    text = "${reason.label} · ${strings.updateErrorsGroupCount(grouped.size)}",
                                    modifier = Modifier.testTag(ShioriTestTags.libUpdateErrorGroup(reason.label)),
                                )
                            }
                            items(grouped, key = { it.key }) { failure ->
                                LibraryUpdateErrorRow(
                                    failure = failure,
                                    onClick = {
                                        val url = failure.mangaUrl
                                        if (url.isNullOrBlank()) {
                                            notifier.notify(strings.updateErrorsMissingUrl)
                                        } else {
                                            onOpenManga(failure.sourceId, url)
                                        }
                                    },
                                    onDelete = {
                                        scope.launch { runCatching { store.delete(listOf(failure.errorId)) } }
                                    },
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
private fun LibraryUpdateErrorRow(
    failure: LibraryUpdateFailure,
    onClick: () -> Unit,
    onDelete: () -> Unit,
) {
    val strings = LocalShioriStrings.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(ShioriTestTags.libUpdateErrorRow(failure.errorId))
            .clickable(onClick = onClick)
            .padding(horizontal = MaterialTheme.padding.medium, vertical = MaterialTheme.padding.small),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
    ) {
        Icon(
            imageVector = Icons.Outlined.WarningAmber,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier.size(18.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = failure.mangaTitle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = buildString {
                    append(strings.updateErrorsSourceLine(failure.sourceName))
                    if (failure.lastUpdate > 0L) {
                        append(" · ")
                        append(strings.updateErrorsDate(formatDate(failure.lastUpdate)))
                    }
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
            if (failure.detail.isNotBlank()) {
                Text(
                    text = failure.detail,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
        IconButton(
            onClick = onDelete,
            modifier = Modifier.testTag(ShioriTestTags.libUpdateErrorDelete(failure.errorId)),
        ) {
            Icon(
                imageVector = Icons.Outlined.DeleteOutline,
                contentDescription = strings.updateErrorsDelete,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
