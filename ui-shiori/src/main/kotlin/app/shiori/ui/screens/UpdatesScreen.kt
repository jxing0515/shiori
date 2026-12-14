package app.shiori.ui.screens

import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.shiori.ui.ShioriTestTags
import app.shiori.ui.components.ShioriEmptyState
import app.shiori.ui.components.ShioriTopBar
import app.shiori.ui.components.UpdateRow
import app.shiori.ui.components.dayLabelOf
import app.shiori.ui.data.LibraryUpdateErrorStore
import app.shiori.ui.data.LibraryUpdateRunner
import app.shiori.ui.data.UpdatesReportState
import app.shiori.ui.data.UpdatesStore
import app.shiori.ui.model.LibraryUpdateOutcome
import app.shiori.ui.model.UpdateEntry
import app.shiori.ui.platform.LocalShioriNotifier
import app.shiori.ui.components.ContentColumn
import app.shiori.ui.components.ContentColumnSpec
import app.shiori.ui.components.ContentColumnWidth
import app.shiori.ui.components.ProvideContentColumn
import app.shiori.ui.platform.LocalShioriStrings
import kotlinx.coroutines.launch
import tachiyomi.presentation.core.components.ListGroupHeader
import tachiyomi.presentation.core.components.ScrollbarLazyColumn
import tachiyomi.presentation.core.components.material.PullRefresh
import tachiyomi.presentation.core.components.material.padding

/**
 * 更新 — T10 port of upstream `UpdatesTab` / `UpdateScreen`, extended in T26.
 *
 * Three layers, matching the data available on the desktop:
 *  - the list is "what changed on my shelf", one row per manga, newest chapter timestamp first,
 *    grouped by day (今天 / 昨天 / date) like upstream's date headers, with an unread counter;
 *  - "检查更新" runs T11's one-shot `LibraryUpdateChecker` through [LibraryUpdateRunner] and then
 *    refreshes the list. The waiting state is explicit (button disabled + progress line) because a
 *    serial check takes a while.
 *
 * T26 adds the two pieces upstream has and Shiori was missing:
 *  - a **closable summary** of the finished check (新增 N 章 · 失败 M 本 · 跳过 K 本) with a
 *    "查看失败项" jump. It lives in [UpdatesReportState] (owned by the app shell), so closing it
 *    also survives a tab switch — it only comes back after the *next* check;
 *  - a persistent **failure entry** ("N 本漫画更新失败") whenever [LibraryUpdateErrorStore] has
 *    rows, which is how the user reaches 更新失败列表 even after closing the summary.
 */
@Composable
fun UpdatesScreen(
    updatesStore: UpdatesStore?,
    updateRunner: LibraryUpdateRunner?,
    onOpenManga: (UpdateEntry) -> Unit,
    modifier: Modifier = Modifier,
    /** T26: persisted failure rows (upstream `library_update_error`). */
    errorStore: LibraryUpdateErrorStore? = null,
    /** T26: the last check's summary; hoisted by `ShioriApp` so it survives tab switches. */
    reportState: UpdatesReportState = remember { UpdatesReportState() },
    /** T26: opens 更新失败列表. */
    onOpenUpdateErrors: () -> Unit = {},
) {
    val strings = LocalShioriStrings.current
    val notifier = LocalShioriNotifier.current
    val scope = rememberCoroutineScope()

    var entries by remember(updatesStore) { mutableStateOf<List<UpdateEntry>>(emptyList()) }
    var refreshing by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    var lastError by remember { mutableStateOf<String?>(null) }

    val failures by (errorStore ?: LibraryUpdateErrorStore.Unavailable).errors.collectAsState()

    fun refreshList() {
        val store = updatesStore ?: return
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

    fun checkForUpdates() {
        val runner = updateRunner ?: return
        if (checking) return
        checking = true
        lastError = null
        scope.launch {
            try {
                val outcome = runner.checkLibrary()
                reportState.record(outcome)
                runCatching { updatesStore?.refresh() }
                runCatching { errorStore?.refresh() }
                notifier.notify(
                    strings.updatesCheckResult(outcome.newChapters, outcome.failed, outcome.skipped),
                )
            } catch (t: Throwable) {
                lastError = t.message ?: t::class.simpleName ?: "unknown"
                notifier.notify(strings.updatesCheckFailed(lastError.orEmpty()))
            } finally {
                checking = false
            }
        }
    }

    LaunchedEffect(updatesStore) {
        val store = updatesStore ?: return@LaunchedEffect
        try {
            store.refresh()
        } catch (_: Throwable) {
            // Empty list is the honest state when the shelf cannot be read.
        }
        store.entries.collect { entries = it }
    }

    LaunchedEffect(errorStore) {
        runCatching { errorStore?.refresh() }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .testTag(ShioriTestTags.UPDATES_SCREEN),
    ) {
        ProvideContentColumn(ContentColumnSpec(ContentColumnWidth.Lists)) {
            ShioriTopBar(
                title = strings.updatesTitle,
                actions = {
                    IconButton(
                        onClick = { checkForUpdates() },
                        enabled = updateRunner != null && !checking,
                        modifier = Modifier.testTag(ShioriTestTags.UPDATES_CHECK),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Sync,
                            contentDescription = strings.checkUpdates,
                        )
                    }
                    IconButton(
                        onClick = { refreshList() },
                        modifier = Modifier.testTag(ShioriTestTags.UPDATES_REFRESH),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = strings.refresh,
                        )
                    }
                },
            )

            ContentColumn {
                Column(modifier = Modifier.fillMaxSize()) {
                    if (checking) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = MaterialTheme.padding.medium, vertical = MaterialTheme.padding.small)
                                .testTag(ShioriTestTags.UPDATES_CHECKING),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp))
                            Text(
                                text = strings.checkingUpdates,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }

                    // T26: closable summary of the last check.
                    reportState.visibleReport?.let { outcome ->
                        UpdateSummaryCard(
                            outcome = outcome,
                            onDismiss = { reportState.dismiss() },
                            onViewErrors = onOpenUpdateErrors,
                        )
                    }

                    // T26: the persistent way into the failure list (survives dismissing the summary).
                    if (failures.isNotEmpty()) {
                        UpdateErrorsEntry(
                            count = failures.size,
                            onClick = onOpenUpdateErrors,
                        )
                    }

                    lastError?.takeIf { !checking }?.let { error ->
                        Text(
                            text = strings.updatesCheckFailed(error),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = MaterialTheme.padding.medium, vertical = MaterialTheme.padding.small),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }

                    if (entries.isEmpty()) {
                        ShioriEmptyState(
                            message = strings.updatesEmpty,
                            modifier = Modifier
                                .fillMaxSize()
                                .testTag(ShioriTestTags.UPDATES_EMPTY),
                            hint = strings.updatesEmptyHint,
                        )
                    } else {
                        PullRefresh(
                            refreshing = refreshing,
                            enabled = !checking,
                            onRefresh = { refreshList() },
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            val listState = rememberLazyListState()
                            ScrollbarLazyColumn(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .testTag(ShioriTestTags.UPDATES_LIST),
                                state = listState,
                                contentPadding = PaddingValues(vertical = MaterialTheme.padding.small),
                            ) {
                                entries
                                    .sortedByDescending { it.latestUpload }
                                    .groupBy { dayLabelOf(it.latestUpload, strings) }
                                    .forEach { (day, dayEntries) ->
                                        item(key = "day-$day") {
                                            ListGroupHeader(text = day, count = dayEntries.size)
                                        }
                                        items(dayEntries, key = { it.key }) { entry ->
                                            UpdateRow(
                                                entry = entry,
                                                onClick = { onOpenManga(entry) },
                                            )
                                        }
                                    }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * T26 — the finished check's summary, closable, with a jump to the failure list.
 *
 * Mirrors upstream's "library update summary" snackbar content (new chapters / failed mangas) but
 * stays on screen until dismissed, so a partial failure cannot scroll away before the user sees it.
 */
@Composable
private fun UpdateSummaryCard(
    outcome: LibraryUpdateOutcome,
    onDismiss: () -> Unit,
    onViewErrors: () -> Unit,
) {
    val strings = LocalShioriStrings.current
    val container = if (outcome.hasFailures) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.colorScheme.secondaryContainer
    }
    val content = if (outcome.hasFailures) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onSecondaryContainer
    }
    val counts = buildList {
        add(strings.updatesSummaryNewChapters(outcome.newChapters))
        if (outcome.failed > 0) add(strings.updatesSummaryFailed(outcome.failed))
        if (outcome.skipped > 0) add(strings.updatesSummarySkipped(outcome.skipped))
    }.joinToString(" · ")

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = MaterialTheme.padding.medium, vertical = MaterialTheme.padding.small)
            .testTag(ShioriTestTags.UPDATES_SUMMARY),
        color = container,
        contentColor = content,
        shape = RoundedCornerShape(8.dp),
    ) {
        Row(
            modifier = Modifier.padding(
                start = MaterialTheme.padding.medium,
                end = MaterialTheme.padding.extraSmall,
                top = MaterialTheme.padding.small,
                bottom = MaterialTheme.padding.small,
            ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
        ) {
            Icon(
                imageVector = Icons.Outlined.WarningAmber,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = strings.updatesSummaryTitle,
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    text = counts,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (outcome.failed > 0) {
                Text(
                    text = strings.updatesSummaryViewErrors,
                    modifier = Modifier
                        .testTag(ShioriTestTags.UPDATES_SUMMARY_VIEW_ERRORS)
                        .clickable(onClick = onViewErrors)
                        .padding(horizontal = MaterialTheme.padding.small, vertical = MaterialTheme.padding.extraSmall),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.testTag(ShioriTestTags.UPDATES_SUMMARY_DISMISS),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = strings.updatesSummaryDismiss,
                )
            }
        }
    }
}

/** T26 — "N 本漫画更新失败 · 查看失败项", the persistent entry to 更新失败列表. */
@Composable
private fun UpdateErrorsEntry(
    count: Int,
    onClick: () -> Unit,
) {
    val strings = LocalShioriStrings.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(ShioriTestTags.UPDATES_ERRORS_ENTRY)
            .clickable(onClick = onClick)
            .background(MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f))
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
        Text(
            text = strings.updatesErrorsEntry(count),
            modifier = Modifier.weight(1f),
            color = MaterialTheme.colorScheme.onErrorContainer,
            style = MaterialTheme.typography.bodySmall,
        )
        Text(
            text = strings.updatesErrorsEntryAction,
            color = MaterialTheme.colorScheme.primary,
            style = MaterialTheme.typography.labelLarge,
        )
    }
}
