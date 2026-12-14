package app.shiori.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Sort
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.shiori.ui.ShioriTestTags
import app.shiori.ui.components.ErrorState
import app.shiori.ui.components.LoadingRow
import app.shiori.ui.components.MangaGridItem
import app.shiori.ui.components.ShioriTopBar
import app.shiori.ui.data.Catalogue
import app.shiori.ui.model.BrowseOrder
import app.shiori.ui.model.MangaSummary
import app.shiori.ui.model.SourceRef
import app.shiori.ui.components.ContentColumn
import app.shiori.ui.components.ContentColumnSpec
import app.shiori.ui.components.ContentColumnWidth
import app.shiori.ui.platform.LocalShioriStrings
import app.shiori.ui.components.ProvideContentColumn
import tachiyomi.presentation.core.components.FastScrollLazyVerticalGrid
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.screens.LoadingScreen

private const val SOURCE_GRID = "source-grid"

/**
 * Per-source catalogue — M1 equivalent of upstream `BrowseSourceScreen`.
 *
 * Kept semantics: back arrow, source name as title, search entry for this source, refresh,
 * sort menu (popular / latest), grid of results with infinite loading. The source's own
 * filters UI needs the extension host (T2) and is not shown.
 */
@Composable
fun SourceBrowseScreen(
    catalogue: Catalogue,
    sourceId: String,
    order: BrowseOrder,
    onBack: () -> Unit,
    onOpenManga: (MangaSummary) -> Unit,
    onSearch: () -> Unit,
    onOrderChange: (BrowseOrder) -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalShioriStrings.current
    var source by remember(sourceId) { mutableStateOf<SourceRef?>(null) }
    var mangaItems by remember(sourceId, order) { mutableStateOf<List<MangaSummary>>(emptyList()) }
    var page by remember(sourceId, order) { mutableIntStateOf(0) }
    var hasNextPage by remember(sourceId, order) { mutableStateOf(true) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var reloadKey by remember { mutableIntStateOf(0) }
    var loadMoreKey by remember { mutableIntStateOf(0) }
    var sortMenuOpen by remember { mutableStateOf(false) }

    LaunchedEffect(catalogue, sourceId) {
        source = runCatching { catalogue.sources().firstOrNull { it.id == sourceId } }.getOrNull()
    }

    LaunchedEffect(catalogue, sourceId, order, reloadKey) {
        mangaItems = emptyList()
        page = 0
        hasNextPage = true
        loading = true
        error = null
        try {
            val result = catalogue.page(sourceId, order, 1)
            mangaItems = result.items
            hasNextPage = result.hasNextPage && result.items.isNotEmpty()
            page = 1
        } catch (t: Throwable) {
            error = t.message ?: t::class.simpleName ?: "unknown"
        } finally {
            loading = false
        }
    }

    LaunchedEffect(loadMoreKey) {
        if (loadMoreKey == 0) return@LaunchedEffect
        if (loading || !hasNextPage) return@LaunchedEffect
        loading = true
        try {
            val nextPage = page + 1
            val result = catalogue.page(sourceId, order, nextPage)
            mangaItems = mangaItems + result.items
            page = nextPage
            hasNextPage = result.hasNextPage && result.items.isNotEmpty()
            error = null
        } catch (t: Throwable) {
            error = t.message ?: t::class.simpleName ?: "unknown"
        } finally {
            loading = false
        }
    }

    // T41: the source catalogue is a grid, so it gets the grid cap (1440dp) and keeps its own
    // 150dp `minSize` — changing that would re-flow the narrow-window grid (§4.3).
    ProvideContentColumn(ContentColumnSpec(ContentColumnWidth.Grid)) {
        Column(
            modifier = modifier
                .fillMaxSize()
                .testTag(ShioriTestTags.BROWSE_SCREEN),
        ) {
            ShioriTopBar(
                title = source?.name ?: sourceId,
                onBack = onBack,
                actions = {
                    IconButton(onClick = onSearch) {
                        Icon(
                            imageVector = Icons.Outlined.Search,
                            contentDescription = strings.search,
                        )
                    }
                    IconButton(onClick = { reloadKey += 1 }) {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = strings.refresh,
                        )
                    }
                    IconButton(onClick = { sortMenuOpen = true }) {
                        Icon(
                            imageVector = Icons.Outlined.Sort,
                            contentDescription = "排序",
                        )
                    }
                    DropdownMenu(
                        expanded = sortMenuOpen,
                        onDismissRequest = { sortMenuOpen = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text(strings.sortPopular) },
                            onClick = {
                                sortMenuOpen = false
                                onOrderChange(BrowseOrder.POPULAR)
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(strings.sortLatest) },
                            onClick = {
                                sortMenuOpen = false
                                onOrderChange(BrowseOrder.LATEST)
                            },
                        )
                    }
                },
            )

            val failure = error
            when {
                failure != null && mangaItems.isEmpty() -> ErrorState(
                    message = strings.loadFailed(failure),
                    onRetry = { reloadKey += 1 },
                )

                mangaItems.isEmpty() && loading -> LoadingScreen()

                mangaItems.isEmpty() -> {
                    Text(
                        text = strings.noResults,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(MaterialTheme.padding.large),
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                else -> {
                    val gridState = rememberLazyGridState()
                    // T41: cap the grid container, not the cell size (`minSize` stays 150dp).
                    ContentColumn {
                        FastScrollLazyVerticalGrid(
                            columns = GridCells.Adaptive(minSize = 150.dp),
                            modifier = Modifier
                                .fillMaxSize()
                                .testTag(SOURCE_GRID),
                            state = gridState,
                            contentPadding = PaddingValues(MaterialTheme.padding.medium),
                            horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.medium),
                            verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.medium),
                        ) {
                            items(mangaItems, key = { it.key }) { manga ->
                                MangaGridItem(
                                    manga = manga,
                                    onClick = { onOpenManga(manga) },
                                )
                            }
                            item(key = "footer", span = { GridItemSpan(maxLineSpan) }) {
                                when {
                                    failure != null -> ErrorState(
                                        message = strings.loadFailed(failure),
                                        onRetry = { loadMoreKey += 1 },
                                    )

                                    loading -> LoadingRow()

                                    hasNextPage -> {
                                        LaunchedEffect(mangaItems.size) { loadMoreKey += 1 }
                                        LoadingRow()
                                    }

                                    else -> Text(
                                        text = "已经到底了",
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(MaterialTheme.padding.medium),
                                        textAlign = TextAlign.Center,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        style = MaterialTheme.typography.bodySmall,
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
