package app.shiori.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.shiori.ui.ShioriTestTags
import app.shiori.ui.components.HistoryRow
import app.shiori.ui.components.ShioriEmptyState
import app.shiori.ui.components.ShioriTopBar
import app.shiori.ui.data.HistoryStore
import app.shiori.ui.model.HistoryEntry
import app.shiori.ui.platform.LocalShioriNotifier
import app.shiori.ui.components.ContentColumn
import app.shiori.ui.components.ContentColumnSpec
import app.shiori.ui.components.ContentColumnWidth
import app.shiori.ui.components.ProvideContentColumn
import app.shiori.ui.platform.LocalShioriStrings
import kotlinx.coroutines.launch
import tachiyomi.presentation.core.components.ScrollbarLazyColumn
import tachiyomi.presentation.core.components.material.PullRefresh
import tachiyomi.presentation.core.components.material.padding

/**
 * 历史 — T10 port of upstream `HistoryScreen` / `HistoryTab`.
 *
 * Interaction parity:
 *  - newest read first (the backing query already orders by `last_read DESC`; the seam keeps it);
 *  - long press enters multi-select, tap toggles while selecting, back/Esc exits selection;
 *  - single entry delete, delete-selected (with confirmation), clear-all (with confirmation);
 *  - empty state with a hint pointing at where history comes from;
 *  - pull-to-refresh (plus an explicit refresh button, since mouse pull is not discoverable).
 */
@Composable
fun HistoryScreen(
    historyStore: HistoryStore?,
    selection: HistorySelectionState,
    onOpenManga: (HistoryEntry) -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalShioriStrings.current
    val notifier = LocalShioriNotifier.current
    val scope = rememberCoroutineScope()

    var entries by remember(historyStore) { mutableStateOf<List<HistoryEntry>>(emptyList()) }
    var refreshing by remember { mutableStateOf(false) }
    var confirmDeleteIds by remember { mutableStateOf<List<Long>?>(null) }
    var confirmClearAll by remember { mutableStateOf(false) }

    fun refresh() {
        val store = historyStore ?: return
        scope.launch {
            refreshing = true
            try {
                store.refresh()
            } catch (t: Throwable) {
                notifier.notify(strings.loadFailed(t.message ?: t::class.simpleName ?: "unknown"))
            } finally {
                refreshing = false
            }
        }
    }

    fun deleteEntries(ids: List<Long>) {
        val store = historyStore ?: return
        scope.launch {
            try {
                store.delete(ids)
                notifier.notify(strings.historyDeleted)
            } catch (t: Throwable) {
                notifier.notify(strings.loadFailed(t.message ?: t::class.simpleName ?: "unknown"))
            }
        }
    }

    fun clearEntries() {
        val store = historyStore ?: return
        scope.launch {
            try {
                store.clearAll()
                selection.exit()
                notifier.notify(strings.historyCleared)
            } catch (_: Throwable) {
                notifier.notify(strings.historyClearFailed)
            }
        }
    }

    LaunchedEffect(historyStore) {
        val store = historyStore ?: return@LaunchedEffect
        try {
            store.refresh()
        } catch (_: Throwable) {
            // The list simply stays empty; the screen still renders (no crash on a broken DB).
        }
        store.entries.collect { entries = it }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .testTag(ShioriTestTags.HISTORY_SCREEN),
    ) {
        ProvideContentColumn(ContentColumnSpec(ContentColumnWidth.Lists)) {
            Column(modifier = Modifier.fillMaxSize()) {
                val selecting = selection.selecting
                ShioriTopBar(
                    title = if (selecting) strings.selectedCount(selection.count) else strings.historyTitle,
                    onBack = if (selecting) {
                        { selection.exit() }
                    } else {
                        null
                    },
                    actions = {
                        if (selecting) {
                            IconButton(
                                onClick = { selection.selectAll(entries.map { it.id }) },
                                modifier = Modifier.testTag(ShioriTestTags.HISTORY_SELECT_ALL),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.SelectAll,
                                    contentDescription = strings.selectAll,
                                )
                            }
                            IconButton(
                                onClick = {
                                    if (selection.count > 0) {
                                        confirmDeleteIds = selection.selectedIds.toList()
                                    }
                                },
                                modifier = Modifier.testTag(ShioriTestTags.HISTORY_DELETE_SELECTED),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Delete,
                                    contentDescription = strings.delete,
                                )
                            }
                        } else {
                            IconButton(
                                onClick = { refresh() },
                                modifier = Modifier.testTag(ShioriTestTags.HISTORY_REFRESH),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Refresh,
                                    contentDescription = strings.refresh,
                                )
                            }
                            IconButton(
                                onClick = { confirmClearAll = true },
                                enabled = entries.isNotEmpty(),
                                modifier = Modifier.testTag(ShioriTestTags.HISTORY_CLEAR_ALL),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.DeleteSweep,
                                    contentDescription = strings.clearHistory,
                                )
                            }
                        }
                    },
                )

                ContentColumn {
                    if (entries.isEmpty()) {
                        ShioriEmptyState(
                            message = strings.historyEmpty,
                            modifier = Modifier
                                .fillMaxSize()
                                .testTag(ShioriTestTags.HISTORY_EMPTY),
                            hint = strings.historyEmptyHint,
                        )
                    } else {
                        PullRefresh(
                            refreshing = refreshing,
                            enabled = !selection.selecting,
                            onRefresh = { refresh() },
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            val listState = rememberLazyListState()
                            ScrollbarLazyColumn(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .testTag(ShioriTestTags.HISTORY_LIST),
                                state = listState,
                                contentPadding = PaddingValues(vertical = MaterialTheme.padding.small),
                            ) {
                                item(key = "history-count") {
                                    Text(
                                        text = strings.historyCount(entries.size),
                                        modifier = Modifier.padding(
                                            start = MaterialTheme.padding.medium,
                                            end = MaterialTheme.padding.medium,
                                            bottom = MaterialTheme.padding.extraSmall,
                                        ),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        style = MaterialTheme.typography.labelMedium,
                                    )
                                }
                                items(entries, key = { it.key }) { entry ->
                                    HistoryRow(
                                        entry = entry,
                                        selecting = selection.selecting,
                                        selected = entry.id in selection.selectedIds,
                                        onClick = {
                                            if (selection.selecting) {
                                                selection.toggle(entry.id)
                                            } else {
                                                onOpenManga(entry)
                                            }
                                        },
                                        onLongClick = {
                                            if (selection.selecting) {
                                                selection.toggle(entry.id)
                                            } else {
                                                selection.enter(entry.id)
                                            }
                                        },
                                        onDelete = { deleteEntries(listOf(entry.id)) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Rendered as a sibling of the screen content (not inside the column) so the scrim
        // really covers the window and its buttons are inside the window bounds.
        confirmDeleteIds?.let { ids ->
            ConfirmationDialog(
                title = strings.delete,
                message = strings.deleteSelectedConfirm(ids.size),
                confirmLabel = strings.delete,
                onConfirm = {
                    confirmDeleteIds = null
                    selection.exit()
                    deleteEntries(ids)
                },
                onDismiss = { confirmDeleteIds = null },
            )
        }
        if (confirmClearAll) {
            ConfirmationDialog(
                title = strings.clearHistory,
                message = strings.clearHistoryConfirm,
                confirmLabel = strings.clear,
                onConfirm = {
                    confirmClearAll = false
                    clearEntries()
                },
                onDismiss = { confirmClearAll = false },
            )
        }
    }
}

/**
 * In-window confirmation (a scrim + card) instead of a `Dialog` window.
 *
 * Modal content in the same composition is easier to see and to drive from the keyboard
 * shortcuts the shell owns, and it keeps the UI tests deterministic.
 */
@Composable
private fun ConfirmationDialog(
    title: String,
    message: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val strings = LocalShioriStrings.current
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.55f))
            .clickable(onClick = onDismiss)
            .testTag(ShioriTestTags.HISTORY_CONFIRM_DIALOG),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier
                .padding(MaterialTheme.padding.large)
                .clip(RoundedCornerShape(16.dp)),
            tonalElevation = 6.dp,
        ) {
            Column(
                modifier = Modifier.padding(MaterialTheme.padding.large),
                verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
            ) {
                Text(text = title, style = MaterialTheme.typography.titleMedium)
                Text(
                    text = message,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag(ShioriTestTags.HISTORY_CONFIRM_CANCEL),
                    ) {
                        Text(strings.cancel)
                    }
                    TextButton(
                        onClick = onConfirm,
                        modifier = Modifier.testTag(ShioriTestTags.HISTORY_CONFIRM_ACTION),
                    ) {
                        Text(confirmLabel)
                    }
                }
            }
        }
    }
}
