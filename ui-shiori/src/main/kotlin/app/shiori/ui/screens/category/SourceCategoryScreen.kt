package app.shiori.ui.screens.category

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import app.shiori.ui.components.ShioriTopBar
import app.shiori.ui.data.Catalogue
import app.shiori.ui.data.CategoryStore
import app.shiori.ui.model.CategoryManga
import app.shiori.ui.components.ContentColumn
import app.shiori.ui.components.ContentColumnSpec
import app.shiori.ui.components.ContentColumnWidth
import app.shiori.ui.components.ProvideContentColumn
import tachiyomi.presentation.core.components.ListGroupHeader
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.screens.EmptyScreen

/**
 * 按来源查看（T14），对应上游 `SourceCategoryScreen`。
 *
 * Groups the shelf by the extension source that owns each manga: source names come from the
 * existing `Catalogue` seam and membership from `MangaRepository.getLibraryManga()`. This is a
 * read-only grouping view (upstream's screen is likewise a navigation aid), so it adds no
 * storage and no category mutation.
 */
@Composable
fun SourceCategoryScreen(
    catalogue: Catalogue,
    store: CategoryStore,
    onBack: () -> Unit,
    onOpenManga: (sourceId: Long, mangaUrl: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var groups by remember { mutableStateOf<List<SourceGroup>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }

    LaunchedEffect(store, catalogue) {
        // LaunchedEffect's block is a coroutine: call the suspend seams directly (never runBlocking).
        val names = runCatching { catalogue.sources() }
            .getOrDefault(emptyList())
            .associate { it.id to it.name }
        val shelf = runCatching { store.shelfManga() }.getOrDefault(emptyList())
        groups = shelf
            .groupBy { it.sourceId }
            .map { (sourceId, entries) ->
                SourceGroup(
                    sourceId = sourceId,
                    sourceName = names[sourceId.toString()] ?: CategoryStrings.unknownSource,
                    entries = entries.sortedBy { it.title },
                )
            }
            .sortedWith(compareByDescending<SourceGroup> { it.entries.size }.thenBy { it.sourceName })
        loading = false
    }

    ProvideContentColumn(ContentColumnSpec(ContentColumnWidth.Lists)) {
        Scaffold(
            modifier = modifier.testTag(CategoryTestTags.BY_SOURCE_SCREEN),
            topBar = { ShioriTopBar(title = CategoryStrings.bySourceTitle, onBack = onBack) },
        ) { padding ->
            if (!loading && groups.isEmpty()) {
                ContentColumn {
                    EmptyScreen(
                        message = CategoryStrings.bySourceEmpty,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(padding)
                            .testTag(CategoryTestTags.BY_SOURCE_EMPTY),
                        help = {
                            Text(
                                text = CategoryStrings.bySourceEmptyHint,
                                modifier = Modifier.padding(horizontal = MaterialTheme.padding.medium),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                    )
                }
                return@Scaffold
            }

            ContentColumn {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                        .testTag(CategoryTestTags.BY_SOURCE_LIST),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        bottom = MaterialTheme.padding.extraLarge,
                    ),
                ) {
                    groups.forEach { group ->
                        item(key = "header-${group.sourceId}") {
                            ListGroupHeader(
                                text = "${group.sourceName}（${group.entries.size}）",
                            )
                        }
                        items(group.entries, key = { "manga-${group.sourceId}-${it.mangaId}" }) { entry ->
                            SourceMangaRow(
                                entry = entry,
                                onOpen = { onOpenManga(entry.sourceId, entry.url) },
                                modifier = Modifier.testTag(CategoryTestTags.sourceGroup(group.sourceId)),
                            )
                        }
                    }
                }
        }
            }
    }
}

private data class SourceGroup(
    val sourceId: Long,
    val sourceName: String,
    val entries: List<CategoryManga>,
)

@Composable
private fun SourceMangaRow(
    entry: CategoryManga,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen)
            .padding(horizontal = MaterialTheme.padding.medium, vertical = MaterialTheme.padding.small),
    ) {
        Text(text = entry.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
        entry.author?.takeIf { it.isNotBlank() }?.let { author ->
            Text(
                text = author,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
    HorizontalDivider()
}
