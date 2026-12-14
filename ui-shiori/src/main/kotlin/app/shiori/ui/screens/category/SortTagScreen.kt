package app.shiori.ui.screens.category

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import app.shiori.ui.components.ShioriTopBar
import app.shiori.ui.data.SortTagStore
import app.shiori.ui.model.SortTagMutation
import app.shiori.ui.platform.LocalShioriNotifier
import app.shiori.ui.components.ContentColumn
import app.shiori.ui.components.ContentColumnSpec
import app.shiori.ui.components.ContentColumnWidth
import app.shiori.ui.components.ProvideContentColumn
import kotlinx.coroutines.launch
import tachiyomi.presentation.core.components.ListGroupHeader
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.screens.EmptyScreen

/**
 * 排序标签（T14），对应上游 `SortTagScreen`（SY 的“书架排序标签”）。
 *
 * The store writes the upstream format (`"<index>|<name>"` in
 * `LibraryPreferences.sortTagsForLibrary()`), so this screen manages the same data the upstream
 * GenreScreen would consume; the order here *is* the tag order (up/down rewrites the index
 * prefixes and is asserted by `SortTagStoreTest`).
 *
 * Upstream's consumer (the genre/tag picker on manga) is not part of this milestone, so the
 * "effective" guarantee is: order and membership survive a restart and the list is read back
 * sorted by index. Recorded in docs/tasks/T14-category.md.
 */
@Composable
fun SortTagScreen(
    store: SortTagStore,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tags by store.tags.collectAsState()
    val notifier = LocalShioriNotifier.current
    val scope = rememberCoroutineScope()
    var creating by remember { mutableStateOf(false) }
    var nameInput by remember { mutableStateOf("") }
    var pendingDelete by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(store) { store.refresh() }

    fun report(result: SortTagMutation) {
        when (result) {
            SortTagMutation.Success -> Unit
            SortTagMutation.DuplicateName -> notifier.notify(CategoryStrings.duplicateTag)
            SortTagMutation.InvalidName -> notifier.notify(CategoryStrings.invalidName)
            is SortTagMutation.Failed -> notifier.notify(CategoryStrings.failed(result.message))
        }
    }

    ProvideContentColumn(ContentColumnSpec(ContentColumnWidth.Lists)) {
        Scaffold(
            modifier = modifier.testTag(CategoryTestTags.SORT_TAG_SCREEN),
            topBar = { ShioriTopBar(title = CategoryStrings.sortTagsTitle, onBack = onBack) },
            floatingActionButton = {
                FloatingActionButton(
                    onClick = {
                        nameInput = ""
                        creating = true
                    },
                    modifier = Modifier.testTag(CategoryTestTags.SORT_TAG_CREATE_FAB),
                ) {
                    Icon(Icons.Outlined.Add, contentDescription = CategoryStrings.newTag)
                }
            },
        ) { padding ->
            if (tags.isEmpty()) {
                ContentColumn {
                    EmptyScreen(
                        message = CategoryStrings.sortTagsEmpty,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(padding)
                            .testTag(CategoryTestTags.SORT_TAG_EMPTY),
                        help = {
                            Text(
                                text = CategoryStrings.sortTagsEmptyHint,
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
                        .testTag(CategoryTestTags.SORT_TAG_LIST),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        bottom = MaterialTheme.padding.extraLarge,
                    ),
                ) {
                    item { ListGroupHeader(text = CategoryStrings.sortTagsTitle) }
                    items(tags, key = { it.name }) { tag ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag(CategoryTestTags.tag(tag.name))
                                .padding(horizontal = MaterialTheme.padding.medium, vertical = MaterialTheme.padding.small),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.extraSmall),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(text = tag.name, style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    text = "#${tag.index + 1}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            IconButton(
                                onClick = { scope.launch { report(store.move(tag.name, up = true)) } },
                                modifier = Modifier.testTag(CategoryTestTags.tagMoveUp(tag.name)),
                            ) {
                                Icon(Icons.Outlined.ArrowUpward, contentDescription = CategoryStrings.moveUp)
                            }
                            IconButton(
                                onClick = { scope.launch { report(store.move(tag.name, up = false)) } },
                                modifier = Modifier.testTag(CategoryTestTags.tagMoveDown(tag.name)),
                            ) {
                                Icon(Icons.Outlined.ArrowDownward, contentDescription = CategoryStrings.moveDown)
                            }
                            IconButton(
                                onClick = { pendingDelete = tag.name },
                                modifier = Modifier.testTag(CategoryTestTags.tagDelete(tag.name)),
                            ) {
                                Icon(Icons.Outlined.Delete, contentDescription = CategoryStrings.delete)
                            }
                        }
                        HorizontalDivider()
                    }
                }
        }
            }
    }

    if (creating) {
        AlertDialog(
            onDismissRequest = { creating = false },
            title = { Text(CategoryStrings.newTag) },
            text = {
                OutlinedTextField(
                    value = nameInput,
                    onValueChange = { nameInput = it },
                    label = { Text(CategoryStrings.tagNameLabel) },
                    singleLine = true,
                    modifier = Modifier.testTag(CategoryTestTags.NAME_FIELD),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        scope.launch {
                            val result = store.create(nameInput)
                            if (result == SortTagMutation.Success) creating = false
                            report(result)
                        }
                    },
                    modifier = Modifier.testTag(CategoryTestTags.CONFIRM),
                ) {
                    Text(CategoryStrings.confirm)
                }
            },
            dismissButton = {
                TextButton(onClick = { creating = false }) { Text(CategoryStrings.cancel) }
            },
        )
    }

    pendingDelete?.let { tag ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            modifier = Modifier.testTag(CategoryTestTags.SORT_TAG_DELETE_DIALOG),
            title = { Text(CategoryStrings.deleteTagTitle(tag)) },
            text = { Text("删除后该排序标签不再出现在书架排序里。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        scope.launch {
                            report(store.delete(tag))
                            pendingDelete = null
                        }
                    },
                ) {
                    Text(CategoryStrings.delete)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text(CategoryStrings.cancel) }
            },
        )
    }
}
