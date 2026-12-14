package app.shiori.ui.screens.manga

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import app.shiori.ui.ShioriTestTags
import app.shiori.ui.model.ChapterReadFilter
import app.shiori.ui.model.ChapterSortMode
import app.shiori.ui.model.ChapterView
import app.shiori.ui.platform.LocalShioriStrings
import tachiyomi.presentation.core.components.material.padding

/**
 * T24 — chapter sorting / filtering controls.
 *
 * Upstream puts these in `ChapterSettingsDialog` (a `TabbedDialog` with `SortItem`/`TriStateItem`
 * from the app module). Those widgets depend on app-module components and moko resources, so this
 * is a screen-layer rebuild, not a verbatim port — but the semantics are upstream's:
 *
 *  - sorting mode is one of 来源顺序 / 章节号 / 上传时间 / 标题, and picking the active mode flips
 *    the direction (upstream `SortItem` behaviour);
 *  - the read filter is the three states of upstream's `unreadFilter` (`TriState`) expressed as
 *    chips instead of a cycling checkbox.
 *
 * Both are handed to the caller as a whole [ChapterView]; the screen applies it to the real list
 * and the desktop store persists it in `manga.chapter_flags`.
 */
@Composable
fun ChapterViewBar(
    view: ChapterView,
    total: Int,
    visible: Int,
    unread: Int,
    onViewChange: (ChapterView) -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalShioriStrings.current
    var sortExpanded by remember { mutableStateOf(false) }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = MaterialTheme.padding.small),
            horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.extraSmall),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                TextButton(
                    onClick = { sortExpanded = true },
                    modifier = Modifier.testTag(ShioriTestTags.CHAPTER_SORT_BUTTON),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.Sort,
                        contentDescription = null,
                        modifier = Modifier.padding(end = MaterialTheme.padding.extraSmall),
                    )
                    Icon(
                        imageVector = if (view.descending) Icons.Outlined.ArrowDownward else Icons.Outlined.ArrowUpward,
                        contentDescription = if (view.descending) {
                            strings.chapterSortDescending
                        } else {
                            strings.chapterSortAscending
                        },
                        modifier = Modifier.padding(end = MaterialTheme.padding.extraSmall),
                    )
                    Text("${strings.chapterSort}：${view.sort.label}")
                }
                DropdownMenu(expanded = sortExpanded, onDismissRequest = { sortExpanded = false }) {
                    ChapterSortMode.entries.forEach { mode ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = mode.label + if (view.sort == mode) {
                                        if (view.descending) " ↓" else " ↑"
                                    } else {
                                        ""
                                    },
                                )
                            },
                            onClick = {
                                sortExpanded = false
                                onViewChange(
                                    if (view.sort == mode) {
                                        view.copy(descending = !view.descending)
                                    } else {
                                        view.copy(sort = mode)
                                    },
                                )
                            },
                            modifier = Modifier.testTag(ShioriTestTags.chapterSortOption(mode.label)),
                        )
                    }
                }
            }

            ChapterReadFilter.entries.forEach { filter ->
                FilterChip(
                    selected = view.readFilter == filter,
                    onClick = { onViewChange(view.copy(readFilter = filter)) },
                    label = { Text(filter.label) },
                    modifier = Modifier.testTag(
                        when (filter) {
                            ChapterReadFilter.ALL -> ShioriTestTags.CHAPTER_FILTER_ALL
                            ChapterReadFilter.UNREAD -> ShioriTestTags.CHAPTER_FILTER_UNREAD
                            ChapterReadFilter.READ -> ShioriTestTags.CHAPTER_FILTER_READ
                        },
                    ),
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .testTag(ShioriTestTags.CHAPTER_VIEW_SUMMARY)
                .padding(horizontal = MaterialTheme.padding.medium),
            horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
        ) {
            Text(
                text = view.summary,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (unread != total || view.readFilter != ChapterReadFilter.ALL) {
                Text(
                    text = strings.chapterUnreadSummary(unread),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
