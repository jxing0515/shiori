package app.shiori.ui.screens.category

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.shiori.ui.components.ShioriTopBar
import app.shiori.ui.data.CategoryStore
import app.shiori.ui.model.CategoryManga
import app.shiori.ui.model.CategoryMutation
import app.shiori.ui.components.ContentColumn
import app.shiori.ui.components.ContentColumnSpec
import app.shiori.ui.components.ContentColumnWidth
import app.shiori.ui.components.ProvideContentColumn
import app.shiori.ui.platform.LocalShioriNotifier
import kotlinx.coroutines.launch
import tachiyomi.presentation.core.components.ListGroupHeader
import tachiyomi.presentation.core.components.material.padding

/**
 * 分类内漫画（T14）。
 *
 * Two panels, the same split the bulk-action flow needs:
 *  - "此分类中的漫画": members can be selected and removed in one action;
 *  - "书架上的其他漫画": the rest of the shelf can be selected and added.
 *
 * Membership is read from `LibraryManga.categories` (no separate table), and moving is
 * `MangaRepository.setMangaCategories` — so the shelf, the category counts and the library
 * filter all read the same data.
 */
@Composable
fun CategoryDetailScreen(
    store: CategoryStore,
    categoryId: Long,
    categoryName: String,
    onBack: () -> Unit,
    onOpenManga: (sourceId: Long, mangaUrl: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val notifier = LocalShioriNotifier.current
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf<List<CategoryManga>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    val selectedMembers = remember { mutableStateMapOf<Long, Boolean>() }
    val selectedOthers = remember { mutableStateMapOf<Long, Boolean>() }

    suspend fun reload() {
        entries = store.mangaFor(categoryId)
        selectedMembers.clear()
        selectedOthers.clear()
        loading = false
    }

    LaunchedEffect(categoryId) { reload() }

    fun report(result: CategoryMutation) {
        when (result) {
            CategoryMutation.Success -> Unit
            CategoryMutation.DuplicateName -> notifier.notify(CategoryStrings.duplicateName)
            CategoryMutation.InvalidName -> notifier.notify(CategoryStrings.invalidName)
            is CategoryMutation.Failed -> notifier.notify(CategoryStrings.failed(result.message))
        }
    }

    val members = entries.filter { it.inCategory }
    val others = entries.filterNot { it.inCategory }
    val selectedMemberIds = selectedMembers.filterValues { it }.keys.toList()
    val selectedOtherIds = selectedOthers.filterValues { it }.keys.toList()
    val selectedTotal = selectedMemberIds.size + selectedOtherIds.size

    ProvideContentColumn(ContentColumnSpec(ContentColumnWidth.Lists)) {
        Scaffold(
            modifier = modifier.testTag(CategoryTestTags.DETAIL_SCREEN),
            topBar = { ShioriTopBar(title = categoryName, onBack = onBack) },
        ) { padding ->
            ContentColumn {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        bottom = MaterialTheme.padding.extraLarge,
                    ),
                ) {
                    item {
                        Text(
                            text = CategoryStrings.selectedCount(selectedTotal),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = MaterialTheme.padding.medium, vertical = MaterialTheme.padding.small)
                                .testTag(CategoryTestTags.DETAIL_SELECTED),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ListGroupHeader(
                                text = "${CategoryStrings.categoryDetailIn}（${members.size}）",
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = {
                                    if (selectedMemberIds.isEmpty()) return@TextButton
                                    scope.launch {
                                        report(store.removeFromCategory(selectedMemberIds, categoryId))
                                        notifier.notify(CategoryStrings.removeSelected(selectedMemberIds.size))
                                        reload()
                                    }
                                },
                                enabled = selectedMemberIds.isNotEmpty(),
                                modifier = Modifier
                                    .padding(end = MaterialTheme.padding.small)
                                    .testTag(CategoryTestTags.DETAIL_REMOVE),
                            ) {
                                Text(CategoryStrings.removeSelected(selectedMemberIds.size))
                            }
                        }
                    }

                    if (members.isEmpty()) {
                        item {
                            Text(
                                text = CategoryStrings.categoryDetailEmpty,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = MaterialTheme.padding.medium, vertical = MaterialTheme.padding.medium)
                                    .testTag(CategoryTestTags.DETAIL_EMPTY),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        item {
                            Text(
                                text = CategoryStrings.categoryDetailEmptyHint,
                                modifier = Modifier.padding(horizontal = MaterialTheme.padding.medium),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    } else {
                        items(members, key = { "member-${it.mangaId}" }) { entry ->
                            CategoryMangaRow(
                                entry = entry,
                                checked = selectedMembers[entry.mangaId] == true,
                                onCheckedChange = { selectedMembers[entry.mangaId] = it },
                                onOpen = { onOpenManga(entry.sourceId, entry.url) },
                                modifier = Modifier.testTag(CategoryTestTags.member(entry.mangaId)),
                                checkTag = CategoryTestTags.memberCheck(entry.mangaId),
                            )
                        }
                    }

                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ListGroupHeader(
                                text = "${CategoryStrings.categoryDetailOut}（${others.size}）",
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = {
                                    if (selectedOtherIds.isEmpty()) return@TextButton
                                    scope.launch {
                                        report(store.addToCategory(selectedOtherIds, categoryId))
                                        notifier.notify(CategoryStrings.addSelected(selectedOtherIds.size))
                                        reload()
                                    }
                                },
                                enabled = selectedOtherIds.isNotEmpty(),
                                modifier = Modifier
                                    .padding(end = MaterialTheme.padding.small)
                                    .testTag(CategoryTestTags.DETAIL_ADD),
                            ) {
                                Text(CategoryStrings.addSelected(selectedOtherIds.size))
                            }
                        }
                    }

                    if (others.isEmpty()) {
                        item {
                            Text(
                                text = CategoryStrings.noOtherManga,
                                modifier = Modifier.padding(horizontal = MaterialTheme.padding.medium),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    } else {
                        items(others, key = { "other-${it.mangaId}" }) { entry ->
                            CategoryMangaRow(
                                entry = entry,
                                checked = selectedOthers[entry.mangaId] == true,
                                onCheckedChange = { selectedOthers[entry.mangaId] = it },
                                onOpen = { onOpenManga(entry.sourceId, entry.url) },
                                modifier = Modifier.testTag(CategoryTestTags.other(entry.mangaId)),
                                checkTag = CategoryTestTags.otherCheck(entry.mangaId),
                            )
                        }
                    }

                    if (loading) {
                        item {
                            Text(
                                text = "加载中…",
                                modifier = Modifier.padding(MaterialTheme.padding.medium),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
        }
            }
    }
}

@Composable
private fun CategoryMangaRow(
    entry: CategoryManga,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
    checkTag: String? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen)
            .padding(horizontal = MaterialTheme.padding.medium, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = if (checkTag != null) Modifier.testTag(checkTag) else Modifier,
        )
        Column(modifier = Modifier.weight(1f)) {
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
        if (entry.unreadCount > 0) {
            Text(
                text = entry.unreadCount.toString(),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
    HorizontalDivider()
}
