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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Label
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
import androidx.compose.ui.unit.dp
import app.shiori.ui.components.ShioriTopBar
import app.shiori.ui.data.CategoryStore
import app.shiori.ui.model.CategoryMutation
import app.shiori.ui.model.ShioriCategory
import app.shiori.ui.components.ContentColumn
import app.shiori.ui.components.ContentColumnSpec
import app.shiori.ui.components.ContentColumnWidth
import app.shiori.ui.components.ProvideContentColumn
import app.shiori.ui.platform.LocalShioriNotifier
import kotlinx.coroutines.launch
import tachiyomi.presentation.core.components.ListGroupHeader
import tachiyomi.presentation.core.components.material.padding

/**
 * 分类管理（T14），对应上游 `eu.kanade.tachiyomi.ui.category.CategoryScreen`。
 *
 * Behaviour deliberately mirrors upstream:
 *  - the default category (id 0) is always first and cannot be renamed/deleted;
 *  - ordering is neighbour swapping (upstream's drag handle ends in `ReorderCategory` with a new
 *    index), persisted as `Category.order`;
 *  - deleting asks what happens to the manga: keep them (they fall back to the default category)
 *    or remove them from the shelf — the same two outcomes upstream's `DeleteCategory` offers.
 *
 * Sort tags and the "by source" grouping live behind the two top-bar actions, matching the
 * upstream entry points that hang off the category screen.
 */
@Composable
fun CategoryListScreen(
    store: CategoryStore,
    onBack: () -> Unit,
    onOpenCategory: (ShioriCategory) -> Unit,
    onOpenSortTags: () -> Unit,
    onOpenSourceCategories: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val categories by store.categories.collectAsState()
    val notifier = LocalShioriNotifier.current
    val scope = rememberCoroutineScope()
    var dialog by remember { mutableStateOf<CategoryDialog?>(null) }
    var nameInput by remember { mutableStateOf("") }

    LaunchedEffect(store) { store.refresh() }

    fun report(result: CategoryMutation, success: String) {
        when (result) {
            CategoryMutation.Success -> notifier.notify(success)
            CategoryMutation.DuplicateName -> notifier.notify(CategoryStrings.duplicateName)
            CategoryMutation.InvalidName -> notifier.notify(CategoryStrings.invalidName)
            is CategoryMutation.Failed -> notifier.notify(CategoryStrings.failed(result.message))
        }
    }

    ProvideContentColumn(ContentColumnSpec(ContentColumnWidth.Lists)) {
        Scaffold(
            modifier = modifier.testTag(CategoryTestTags.LIST_SCREEN),
            topBar = {
                ShioriTopBar(
                    title = CategoryStrings.categoriesTitle,
                    onBack = onBack,
                    actions = {
                        IconButton(
                            onClick = onOpenSortTags,
                            modifier = Modifier.testTag(CategoryTestTags.SORT_TAGS_ENTRY),
                        ) {
                            Icon(Icons.Outlined.Label, contentDescription = CategoryStrings.sortTagsTitle)
                        }
                        IconButton(
                            onClick = onOpenSourceCategories,
                            modifier = Modifier.testTag(CategoryTestTags.BY_SOURCE_ENTRY),
                        ) {
                            Icon(Icons.Outlined.AccountTree, contentDescription = CategoryStrings.bySourceTitle)
                        }
                    },
                )
            },
            floatingActionButton = {
                FloatingActionButton(
                    onClick = {
                        nameInput = ""
                        dialog = CategoryDialog.Create
                    },
                    modifier = Modifier.testTag(CategoryTestTags.CREATE_FAB),
                ) {
                    Icon(Icons.Outlined.Add, contentDescription = CategoryStrings.newCategory)
                }
            },
        ) { padding ->
            ContentColumn {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                        .testTag(CategoryTestTags.LIST),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(
                        bottom = MaterialTheme.padding.extraLarge,
                    ),
                ) {
                    item { ListGroupHeader(text = CategoryStrings.categoriesTitle) }
                    items(categories, key = { it.id }) { category ->
                        CategoryRow(
                            category = category,
                            onOpen = { onOpenCategory(category) },
                            onMoveUp = { scope.launch { report(store.move(category.id, up = true), CategoryStrings.reordered) } },
                            onMoveDown = { scope.launch { report(store.move(category.id, up = false), CategoryStrings.reordered) } },
                            onRename = {
                                nameInput = category.name
                                dialog = CategoryDialog.Rename(category)
                            },
                            onDelete = { dialog = CategoryDialog.Delete(category) },
                        )
                        HorizontalDivider()
                    }
                }
        }
            }
    }

    when (val current = dialog) {
        null -> Unit
        CategoryDialog.Create -> NameDialog(
            title = CategoryStrings.newCategory,
            initial = nameInput,
            onChange = { nameInput = it },
            onDismiss = { dialog = null },
            onConfirm = {
                scope.launch {
                    val result = store.create(nameInput)
                    if (result == CategoryMutation.Success) dialog = null
                    report(result, CategoryStrings.saved)
                }
            },
        )

        is CategoryDialog.Rename -> NameDialog(
            title = CategoryStrings.rename,
            initial = nameInput,
            onChange = { nameInput = it },
            onDismiss = { dialog = null },
            onConfirm = {
                scope.launch {
                    val result = store.rename(current.category.id, nameInput)
                    if (result == CategoryMutation.Success) dialog = null
                    report(result, CategoryStrings.saved)
                }
            },
        )

        is CategoryDialog.Delete -> DeleteCategoryDialog(
            category = current.category,
            onDismiss = { dialog = null },
            onDeleteKeepingManga = {
                scope.launch {
                    report(store.delete(current.category.id, deleteManga = false), CategoryStrings.deleted)
                    dialog = null
                }
            },
            onDeleteWithManga = {
                scope.launch {
                    report(store.delete(current.category.id, deleteManga = true), CategoryStrings.deleted)
                    dialog = null
                }
            },
        )
    }
}

@Composable
private fun CategoryRow(
    category: ShioriCategory,
    onOpen: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen)
            .testTag(CategoryTestTags.row(category.id))
            .padding(horizontal = MaterialTheme.padding.medium, vertical = MaterialTheme.padding.small),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.extraSmall),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = if (category.isSystem) CategoryStrings.defaultCategory else category.name,
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                text = CategoryStrings.mangaCount(category.mangaCount),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (!category.isSystem) {
            IconButton(
                onClick = onMoveUp,
                modifier = Modifier.testTag(CategoryTestTags.moveUp(category.id)),
            ) {
                Icon(Icons.Outlined.ArrowUpward, contentDescription = CategoryStrings.moveUp)
            }
            IconButton(
                onClick = onMoveDown,
                modifier = Modifier.testTag(CategoryTestTags.moveDown(category.id)),
            ) {
                Icon(Icons.Outlined.ArrowDownward, contentDescription = CategoryStrings.moveDown)
            }
            IconButton(
                onClick = onRename,
                modifier = Modifier.testTag(CategoryTestTags.rename(category.id)),
            ) {
                Icon(Icons.Outlined.Edit, contentDescription = CategoryStrings.rename)
            }
            IconButton(
                onClick = onDelete,
                modifier = Modifier.testTag(CategoryTestTags.delete(category.id)),
            ) {
                Icon(Icons.Outlined.Delete, contentDescription = CategoryStrings.delete)
            }
        }
    }
}

@Composable
private fun NameDialog(
    title: String,
    initial: String,
    onChange: (String) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(CategoryTestTags.RENAME_DIALOG),
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = initial,
                onValueChange = onChange,
                label = { Text(CategoryStrings.categoryNameLabel) },
                singleLine = true,
                modifier = Modifier.testTag(CategoryTestTags.NAME_FIELD),
            )
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                modifier = Modifier.testTag(CategoryTestTags.CONFIRM),
            ) {
                Text(CategoryStrings.confirm)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(CategoryStrings.cancel) }
        },
    )
}

@Composable
private fun DeleteCategoryDialog(
    category: ShioriCategory,
    onDismiss: () -> Unit,
    onDeleteKeepingManga: () -> Unit,
    onDeleteWithManga: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(CategoryTestTags.DELETE_DIALOG),
        title = { Text(CategoryStrings.deleteTitle(category.name)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(CategoryStrings.deleteBody, style = MaterialTheme.typography.bodyMedium)
                TextButton(
                    onClick = onDeleteKeepingManga,
                    modifier = Modifier.testTag(CategoryTestTags.DELETE_KEEP_MANGA),
                ) {
                    Text(CategoryStrings.deleteKeepManga)
                }
                TextButton(
                    onClick = onDeleteWithManga,
                    modifier = Modifier.testTag(CategoryTestTags.DELETE_WITH_MANGA),
                ) {
                    Text(CategoryStrings.deleteWithManga)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(CategoryStrings.cancel) }
        },
    )
}

private sealed interface CategoryDialog {
    data object Create : CategoryDialog
    data class Rename(val category: ShioriCategory) : CategoryDialog
    data class Delete(val category: ShioriCategory) : CategoryDialog
}
