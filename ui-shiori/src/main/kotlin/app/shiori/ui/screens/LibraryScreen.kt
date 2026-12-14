package app.shiori.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.shiori.ui.ShioriTestTags
import app.shiori.ui.components.ContentColumn
import app.shiori.ui.components.ContentColumnMath
import app.shiori.ui.components.ContentColumnSpec
import app.shiori.ui.components.ContentColumnWidth
import app.shiori.ui.components.LibraryBadgeOptions
import app.shiori.ui.components.LibraryComfortableGridItem
import app.shiori.ui.components.LibraryCompactGridItem
import app.shiori.ui.components.LibraryCoverOnlyGridItem
import app.shiori.ui.components.LibraryItemSource
import app.shiori.ui.components.LibraryListRow
import app.shiori.ui.components.LocalContentColumn
import app.shiori.ui.components.ProvideContentColumn
import app.shiori.ui.components.ShioriEmptyState
import app.shiori.ui.components.ShioriTopBar
import app.shiori.ui.model.LibraryBadgeField
import app.shiori.ui.model.LibraryDisplayMode
import app.shiori.ui.model.MangaSummary
import app.shiori.ui.model.SourceRef
import app.shiori.ui.platform.LibraryGrid
import app.shiori.ui.platform.LocalShioriNotifier
import app.shiori.ui.platform.LocalShioriStrings
import app.shiori.ui.platform.LocalWindowSizeClass
import app.shiori.ui.platform.WindowSizeClass
import app.shiori.ui.platform.gridSpacing
import app.shiori.ui.platform.pagePadding
import app.shiori.ui.settings.LocalShioriSettings
import app.shiori.ui.settings.LocalShioriSettingsStore
import app.shiori.ui.settings.SettingsKeys
import tachiyomi.presentation.core.components.FastScrollLazyVerticalGrid
import tachiyomi.presentation.core.components.ScrollbarLazyColumn
import tachiyomi.presentation.core.components.material.padding

/**
 * 书架 — upstream `LibraryScreen` + `LibraryToolbar` + `LibrarySettingsDialog` (T33).
 *
 * Semantics kept from upstream:
 *  - top bar: 搜索 / 筛选排序 / 更多, the same three actions as the reference tablet screenshot;
 *  - the filter/sort panel's four tabs (筛选 / 排序 / 显示 / 分组); 筛选 and 分组 are honest
 *    placeholders for the next task, 排序 and 显示 are fully live;
 *  - five display modes that each render a different layout (compact / comfortable / list /
 *    cover-only / comfortable panorama), matching upstream's `LibraryPager` switch;
 *  - the "每行数目" slider is only offered for grid modes, exactly like upstream
 *    (`if (displayMode != LibraryDisplayMode.List)`);
 *  - sorting is applied to the entries this screen renders and persists through the settings seam.
 *
 * The category tabs and the bulk-selection action mode still need the data layer and stay out of
 * this milestone (ADR-0003 §5).
 */
@Composable
fun LibraryScreen(
    entries: List<MangaSummary>,
    onOpenManga: (MangaSummary) -> Unit,
    onBrowseClick: () -> Unit,
    onSearchClick: () -> Unit,
    modifier: Modifier = Modifier,
    /** T33: "刷新书架" in the 更多 menu — re-reads the shelf from its store. */
    onRefreshLibrary: () -> Unit = {},
    /**
     * T34: `Catalogue.sources()` keyed by id — the real source of the language code and the
     * extension icon on a shelf card. Missing entries simply render no language/source marker.
     */
    sourceInfo: Map<String, SourceRef> = emptyMap(),
    /** T34: 继续阅读按钮 → open the next unread chapter (resolved by the app shell). */
    onContinueReading: (MangaSummary) -> Unit = {},
) {
    val strings = LocalShioriStrings.current
    val appSettings = LocalShioriSettings.current
    val settingsStore = LocalShioriSettingsStore.current
    val notifier = LocalShioriNotifier.current
    var showPanel by remember { mutableStateOf(false) }
    var showMoreMenu by remember { mutableStateOf(false) }

    // The sort is real: the list handed to the layouts below is reordered by the persisted sort.
    val sortedEntries = remember(entries, appSettings.librarySort) {
        appSettings.librarySort.apply(entries)
    }
    val displayMode = appSettings.libraryDisplayMode
    val badges = LibraryBadgeOptions.from(appSettings)
    val compact = LocalWindowSizeClass.current == WindowSizeClass.COMPACT

    Box(
        modifier = modifier
            .fillMaxSize()
            .testTag(ShioriTestTags.LIBRARY_SCREEN),
    ) {
        // T41: the top bar (which reads the same local) stays full width, the shelf body is
        // constrained — 1440dp for the grids, 840dp for the list. The filter/sort panel below is
        // outside the provider on purpose: it is a sheet, not page content.
        val columnSpec = if (displayMode == LibraryDisplayMode.LIST) {
            ContentColumnSpec(ContentColumnWidth.Lists)
        } else {
            ContentColumnSpec(ContentColumnWidth.Grid)
        }
        ProvideContentColumn(columnSpec) {
            Column(modifier = Modifier.fillMaxSize()) {
                ShioriTopBar(
                    title = strings.library,
                    actions = {
                        IconButton(onClick = onSearchClick) {
                            Icon(
                                imageVector = Icons.Outlined.Search,
                                contentDescription = strings.globalSearch,
                            )
                        }
                        IconButton(
                            onClick = { showPanel = true },
                            modifier = Modifier.testTag(ShioriTestTags.LIBRARY_FILTER_SORT),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.FilterList,
                                contentDescription = strings.libraryFilterSort,
                            )
                        }
                        Box {
                            IconButton(
                                onClick = { showMoreMenu = true },
                                modifier = Modifier.testTag(ShioriTestTags.LIBRARY_MORE),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.MoreVert,
                                    contentDescription = strings.more,
                                )
                            }
                            DropdownMenu(
                                expanded = showMoreMenu,
                                onDismissRequest = { showMoreMenu = false },
                            ) {
                                DropdownMenuItem(
                                    text = { Text(strings.selectAll) },
                                    onClick = {
                                        showMoreMenu = false
                                        notifier.notify(strings.librarySelectAllUnavailable)
                                    },
                                    modifier = Modifier.testTag(ShioriTestTags.LIBRARY_MORE_SELECT_ALL),
                                )
                                DropdownMenuItem(
                                    text = { Text(strings.libraryRefreshShelf) },
                                    onClick = {
                                        showMoreMenu = false
                                        onRefreshLibrary()
                                        notifier.notify(strings.libraryRefreshed)
                                    },
                                    modifier = Modifier.testTag(ShioriTestTags.LIBRARY_MORE_REFRESH),
                                )
                            }
                        }
                    },
                )

                if (sortedEntries.isEmpty()) {
                    ShioriEmptyState(
                        message = strings.libraryEmpty,
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag(ShioriTestTags.LIBRARY_EMPTY),
                        hint = strings.libraryEmptyHint,
                        actionLabel = strings.goBrowse,
                        actionIcon = Icons.Outlined.Explore,
                        onAction = onBrowseClick,
                    )
                } else {
                    // Kept from the original library shell: the shelf count is the only place that
                    // says how many works the current view holds (upstream shows it per category tab).
                    LibraryCountLabel(count = sortedEntries.size)
                    LibraryEntries(
                        entries = sortedEntries,
                        displayMode = displayMode,
                        columns = appSettings.libraryColumns,
                        badges = badges,
                        compact = compact,
                        sourceInfo = sourceInfo,
                        onOpenManga = onOpenManga,
                        onContinueReading = onContinueReading,
                    )
                }
            }
        }

        if (showPanel) {
            LibrarySettingsPanel(
                displayMode = displayMode,
                sort = appSettings.librarySort,
                columns = appSettings.libraryColumns,
                badges = badges,
                onDisplayModeChange = settingsStore::setLibraryDisplayMode,
                onSortChange = settingsStore::setLibrarySort,
                onColumnsChange = settingsStore::setLibraryColumns,
                onBadgeToggle = { field, value ->
                    when (field) {
                        LibraryBadgeField.DOWNLOAD_COUNT -> settingsStore.setLibraryDownloadBadge(value)
                        LibraryBadgeField.UNREAD_COUNT -> settingsStore.setShowUnreadBadges(value)
                        LibraryBadgeField.LOCAL -> settingsStore.setLibraryLocalBadge(value)
                        LibraryBadgeField.LANGUAGE -> settingsStore.setLibraryLanguageBadge(value)
                        LibraryBadgeField.LANGUAGE_ICON -> settingsStore.setLibraryLanguageIcon(value)
                        LibraryBadgeField.SOURCE_ICON -> settingsStore.setLibrarySourceBadge(value)
                        LibraryBadgeField.CONTINUE_READING -> settingsStore.setLibraryContinueReading(value)
                        LibraryBadgeField.CATEGORY_LABELS -> settingsStore.setLibraryCategoryLabels(value)
                    }
                },
                onDismiss = { showPanel = false },
            )
        }
    }
}

/**
 * T15 — the "N 部作品" line above the shelf.
 *
 * It used to be a plain row of the screen Column, i.e. outside the content column: on a 2560dp
 * window the shelf itself sits between x=600 and x=2040 (grid cap 1440dp) while this label stayed at
 * x=96 — a caption at one end of the window describing content at the other. It is the same defect
 * family the content column fixes, so the label now shares [ContentColumn] with the shelf *and* the
 * shelf's own horizontal inset ([WindowSizeClass.pagePadding], the value the grid and list already
 * pass as `contentPadding`), which puts its left edge on the first card's left edge.
 *
 * The inset only changes once the column is genuinely narrower than the available width
 * (`gutter > 0`). Below the cap the label keeps `MaterialTheme.padding.medium` — that is what keeps
 * every ≤1520dp window (1200 and 1400 included) pixel-identical to the pre-T15 captures.
 */
@Composable
private fun LibraryCountLabel(count: Int) {
    val strings = LocalShioriStrings.current
    val tier = LocalWindowSizeClass.current
    BoxWithConstraints {
        // Measured *outside* ContentColumn on purpose: inside it the width is already capped, so the
        // gutter would always read 0.
        val columnActive = ContentColumnMath.gutter(maxWidth, LocalContentColumn.current) > 0.dp
        ContentColumn {
            Text(
                text = strings.libraryCount(count),
                modifier = Modifier.padding(
                    horizontal = if (columnActive) tier.pagePadding else MaterialTheme.padding.medium,
                    vertical = MaterialTheme.padding.extraSmall,
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

/**
 * Renders the shelf in the selected mode. Every branch is a different layout, not a flag:
 * a screenshot of each mode differs by title placement, cover ratio and item density.
 */
@Composable
private fun LibraryEntries(
    entries: List<MangaSummary>,
    displayMode: LibraryDisplayMode,
    columns: Int,
    badges: LibraryBadgeOptions,
    compact: Boolean,
    sourceInfo: Map<String, SourceRef>,
    onOpenManga: (MangaSummary) -> Unit,
    onContinueReading: (MangaSummary) -> Unit,
) {
    val modeTag = ShioriTestTags.libraryMode(displayMode.key)
    if (displayMode == LibraryDisplayMode.LIST) {
        val listState = rememberLazyListState()
        val tier = LocalWindowSizeClass.current
        Box(modifier = Modifier.fillMaxSize().testTag(modeTag)) {
            // T41: 840dp column (the local comes from the screen root) — rows stop at a readable
            // width instead of running the whole window.
            ContentColumn {
                ScrollbarLazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag(ShioriTestTags.LIBRARY_LIST),
                    state = listState,
                    contentPadding = PaddingValues(
                        horizontal = tier.pagePadding,
                        vertical = MaterialTheme.padding.small,
                    ),
                ) {
                    items(entries, key = { it.key }) { manga ->
                        LibraryListRow(
                            manga = manga,
                            badges = badges,
                            source = sourceInfo.librarySource(manga.sourceId),
                            compact = compact,
                            onClick = { onOpenManga(manga) },
                            onContinueReading = { onContinueReading(manga) },
                        )
                    }
                }
            }
        }
        return
    }

    val gridState = rememberLazyGridState()
    // T28: adaptive columns come from the measured width; a fixed "每行数目" overrides them.
    // T41: `maxWidth` is the *capped* column width (1440dp from the screen root), which is what stops
    // the column count from growing with the window — see `LibraryGrid.columnCountForWindow`.
    ContentColumn {
        BoxWithConstraints(modifier = Modifier.fillMaxSize().testTag(modeTag)) {
            val tier = LocalWindowSizeClass.current
            val pagePadding = tier.pagePadding
            val spacing = tier.gridSpacing
            val contentWidth = (maxWidth - pagePadding * 2).coerceAtLeast(0.dp)
            val columns = if (columns == SettingsKeys.MIN_LIBRARY_COLUMNS) {
                GridCells.Fixed(LibraryGrid.columnCount(contentWidth, spacing))
            } else {
                GridCells.Fixed(columns.coerceIn(1, SettingsKeys.MAX_LIBRARY_COLUMNS))
            }
            FastScrollLazyVerticalGrid(
                columns = columns,
                modifier = Modifier
                    .fillMaxSize()
                    .testTag(ShioriTestTags.LIBRARY_GRID),
                state = gridState,
                contentPadding = PaddingValues(pagePadding),
                horizontalArrangement = Arrangement.spacedBy(spacing),
                verticalArrangement = Arrangement.spacedBy(spacing),
            ) {
                items(entries, key = { it.key }) { manga ->
                    val source = sourceInfo.librarySource(manga.sourceId)
                    val continueReading = { onContinueReading(manga) }
                    when (displayMode) {
                        LibraryDisplayMode.COMPACT_GRID -> LibraryCompactGridItem(
                            manga = manga,
                            badges = badges,
                            source = source,
                            compact = compact,
                            onClick = { onOpenManga(manga) },
                            onContinueReading = continueReading,
                        )
                        LibraryDisplayMode.COVER_ONLY_GRID -> LibraryCoverOnlyGridItem(
                            manga = manga,
                            badges = badges,
                            source = source,
                            compact = compact,
                            onClick = { onOpenManga(manga) },
                            onContinueReading = continueReading,
                        )
                        LibraryDisplayMode.COMFORTABLE_GRID -> LibraryComfortableGridItem(
                            manga = manga,
                            badges = badges,
                            source = source,
                            compact = compact,
                            onClick = { onOpenManga(manga) },
                            onContinueReading = continueReading,
                        )
                        LibraryDisplayMode.COMFORTABLE_GRID_PANORAMA -> LibraryComfortableGridItem(
                            manga = manga,
                            badges = badges,
                            source = source,
                            compact = compact,
                            onClick = { onOpenManga(manga) },
                            onContinueReading = continueReading,
                            panorama = true,
                        )
                        // Handled above; the list branch returns before the grid is composed.
                        LibraryDisplayMode.LIST -> Unit
                    }
                }
            }
        }
    }
}

/** Builds the card's source-derived markers from the `Catalogue.sources()` snapshot. */
private fun Map<String, SourceRef>.librarySource(sourceId: String): LibraryItemSource {
    val ref = this[sourceId] ?: return LibraryItemSource()
    return LibraryItemSource(
        language = ref.lang,
        sourceName = ref.name,
        sourceIconUrl = ref.iconUrl,
    )
}
