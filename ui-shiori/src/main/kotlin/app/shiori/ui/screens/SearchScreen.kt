package app.shiori.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.shiori.ui.ShioriTestTags
import app.shiori.ui.components.ErrorState
import app.shiori.ui.components.MangaListRow
import app.shiori.ui.components.ShioriSearchField
import app.shiori.ui.components.ShioriEmptyState
import app.shiori.ui.components.ShioriTopBar
import app.shiori.ui.data.Catalogue
import app.shiori.ui.model.MangaSummary
import app.shiori.ui.model.SourceRef
import app.shiori.ui.components.ContentColumn
import app.shiori.ui.components.ContentColumnSpec
import app.shiori.ui.components.ContentColumnWidth
import app.shiori.ui.components.ProvideContentColumn
import app.shiori.ui.platform.LocalShioriStrings
import app.shiori.ui.settings.LocalShioriSettingsStore
import app.shiori.ui.settings.SettingsKeys
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import tachiyomi.presentation.core.components.ListGroupHeader
import tachiyomi.presentation.core.components.ScrollbarLazyColumn
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.screens.LoadingScreen

/**
 * 搜索 — M1 equivalent of upstream `GlobalSearchScreen` / per-source search bar.
 *
 * Kept semantics: search box focused on entry, debounced typing, Enter triggers immediately,
 * results grouped by source for a global search, click -> detail, explicit empty state.
 */
@Composable
fun SearchScreen(
    catalogue: Catalogue,
    sourceId: String?,
    onBack: () -> Unit,
    onOpenManga: (MangaSummary) -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalShioriStrings.current
    // T36: 全局搜索并发数 — 浏览 → 全局搜索. The value is read from the shared settings snapshot,
    // so raising / lowering it applies to the very next search (no restart).
    val settingsStore = LocalShioriSettingsStore.current
    val settings by settingsStore.settings.collectAsState()
    val searchConcurrency = settings.searchConcurrency.coerceIn(
        SettingsKeys.MIN_SEARCH_CONCURRENCY,
        SettingsKeys.MAX_SEARCH_CONCURRENCY,
    )
    var query by remember { mutableStateOf("") }
    var groupedResults by remember { mutableStateOf<List<Pair<SourceRef, List<MangaSummary>>>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var searched by remember { mutableStateOf(false) }
    var searchTick by remember { mutableIntStateOf(0) }
    var source by remember(sourceId) { mutableStateOf<SourceRef?>(null) }

    LaunchedEffect(catalogue, sourceId) {
        source = runCatching {
            catalogue.sources().firstOrNull { it.id == sourceId }
        }.getOrNull()
    }

    suspend fun runSearch() {
        val needle = query.trim()
        if (needle.isEmpty()) {
            groupedResults = emptyList()
            searched = false
            return
        }
        loading = true
        error = null
        try {
            val targets = catalogue.sources().let { all ->
                if (sourceId == null) all else all.filter { it.id == sourceId }
            }
            // T36: never more than `searchConcurrency` per-source searches in flight. `async` keeps
            // the *source order* in the grouped result (the headers do not jump around), while the
            // semaphore is what bounds the fan-out; the setting is the real consumer of the limit.
            val grouped = coroutineScope {
                val gate = Semaphore(searchConcurrency)
                val pages = targets.map { target ->
                    async {
                        gate.withPermit { catalogue.search(target.id, needle, page = 1) }
                    }
                }
                targets.zip(pages.awaitAll()).mapNotNull { (target, page) ->
                    page.items.takeIf { it.isNotEmpty() }?.let { target to it }
                }
            }
            groupedResults = grouped
            searched = true
        } catch (t: Throwable) {
            error = t.message ?: t::class.simpleName ?: "unknown"
            searched = true
        } finally {
            loading = false
        }
    }

    // Debounced typing (upstream debounces its search field the same way).
    LaunchedEffect(query) {
        if (query.isBlank()) {
            groupedResults = emptyList()
            searched = false
            error = null
            return@LaunchedEffect
        }
        delay(300)
        runSearch()
    }

    // Enter / search action: run without the debounce delay.
    LaunchedEffect(searchTick) {
        if (searchTick > 0) runSearch()
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .testTag(ShioriTestTags.SEARCH_SCREEN),
    ) {
        ProvideContentColumn(ContentColumnSpec(ContentColumnWidth.Lists)) {
            ShioriTopBar(
                title = if (sourceId == null) strings.globalSearch else (source?.name ?: strings.search),
                onBack = onBack,
            )
            ContentColumn {
                Column(modifier = Modifier.fillMaxSize()) {
                    ShioriSearchField(
                        query = query,
                        onQueryChange = { query = it },
                        onSearch = { searchTick += 1 },
                        placeholder = if (source == null) {
                            strings.searchPlaceholder
                        } else {
                            strings.searchInSource(source?.name ?: "")
                        },
                        modifier = Modifier.padding(
                            horizontal = MaterialTheme.padding.medium,
                            vertical = MaterialTheme.padding.small,
                        ),
                        requestFocus = true,
                    )

                    val failure = error
                    val total = groupedResults.sumOf { it.second.size }
                    when {
                        failure != null -> ErrorState(
                            message = strings.loadFailed(failure),
                            onRetry = { searchTick += 1 },
                        )

                        loading -> LoadingScreen()

                        searched && groupedResults.isEmpty() -> ShioriEmptyState(
                            message = strings.noResults,
                            hint = strings.noResultsHint,
                        )

                        !searched -> Text(
                            text = strings.searchHint,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(MaterialTheme.padding.large),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium,
                        )

                        else -> {
                            Text(
                                text = strings.resultCount(total),
                                modifier = Modifier.padding(
                                    horizontal = MaterialTheme.padding.medium,
                                    vertical = MaterialTheme.padding.extraSmall,
                                ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.labelMedium,
                            )
                            val listState = rememberLazyListState()
                            ScrollbarLazyColumn(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .testTag(ShioriTestTags.SEARCH_RESULTS),
                                state = listState,
                                contentPadding = PaddingValues(vertical = MaterialTheme.padding.small),
                            ) {
                                groupedResults.forEach { (sourceRef, mangas) ->
                                    item(key = "header-${sourceRef.id}") {
                                        ListGroupHeader(text = sourceRef.name, count = mangas.size)
                                    }
                                    items(mangas, key = { "result-${it.key}" }) { manga ->
                                        MangaListRow(
                                            manga = manga,
                                            onClick = { onOpenManga(manga) },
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
