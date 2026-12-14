package app.shiori.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.shiori.ui.ShioriTestTags
import app.shiori.ui.components.LibraryBadgeOptions
import app.shiori.ui.components.libraryDisplayModeLabel
import app.shiori.ui.components.librarySortLabel
import app.shiori.ui.model.LibraryBadgeField
import app.shiori.ui.model.LibraryDisplayMode
import app.shiori.ui.model.LibrarySort
import app.shiori.ui.model.LibrarySortType
import app.shiori.ui.platform.LocalShioriStrings
import app.shiori.ui.settings.SettingsKeys
import tachiyomi.presentation.core.components.LabeledCheckbox
import tachiyomi.presentation.core.components.material.TabText
import kotlin.math.roundToInt

/**
 * T33 — 书架筛选/排序面板.
 *
 * Upstream is `LibrarySettingsDialog` (a TabbedDialog with 筛选 / 排序 / 显示 / 分组). Its
 * components (`TabbedDialog`, `SortItem`, `SettingsChipRow`, `SliderItem`) live in the app module
 * and drag in moko resources, `Preference` and `AdaptiveSheet`, so this is a screen-layer rebuild
 * with the same structure and interaction semantics (ADR-0003 §5, see PORT_MANIFEST §T33).
 *
 * It is an in-app overlay rather than a `Dialog` window so the panel is part of the same scene:
 * screenshots and UI tests see exactly what the user sees.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibrarySettingsPanel(
    displayMode: LibraryDisplayMode,
    sort: LibrarySort,
    columns: Int,
    badges: LibraryBadgeOptions,
    onDisplayModeChange: (LibraryDisplayMode) -> Unit,
    onSortChange: (LibrarySort) -> Unit,
    onColumnsChange: (Int) -> Unit,
    onBadgeToggle: (LibraryBadgeField, Boolean) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalShioriStrings.current
    var page by remember { mutableIntStateOf(TAB_DISPLAY) }
    val scrimInteraction = remember { MutableInteractionSource() }

    Box(modifier = modifier.fillMaxSize().testTag(ShioriTestTags.LIBRARY_PANEL)) {
        // Scrim: tapping outside closes, like the sheet's dismiss gesture upstream.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.55f))
                .clickable(interactionSource = scrimInteraction, indication = null, onClick = onDismiss),
        )
        Surface(
            modifier = Modifier
                .align(Alignment.Center)
                .widthIn(max = 560.dp)
                .fillMaxHeight(0.9f),
            shape = RoundedCornerShape(20.dp),
            tonalElevation = 3.dp,
        ) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PrimaryTabRow(
                        selectedTabIndex = page,
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 4.dp),
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        divider = {},
                    ) {
                        PanelTab(
                            index = TAB_FILTER,
                            label = strings.libraryTabFilter,
                            selectedPage = page,
                            onSelect = { page = it },
                            tag = ShioriTestTags.LIBRARY_TAB_FILTER,
                        )
                        PanelTab(
                            index = TAB_SORT,
                            label = strings.libraryTabSort,
                            selectedPage = page,
                            onSelect = { page = it },
                            tag = ShioriTestTags.LIBRARY_TAB_SORT,
                        )
                        PanelTab(
                            index = TAB_DISPLAY,
                            label = strings.libraryTabDisplay,
                            selectedPage = page,
                            onSelect = { page = it },
                            tag = ShioriTestTags.LIBRARY_TAB_DISPLAY,
                        )
                        PanelTab(
                            index = TAB_GROUP,
                            label = strings.libraryTabGroup,
                            selectedPage = page,
                            onSelect = { page = it },
                            tag = ShioriTestTags.LIBRARY_TAB_GROUP,
                        )
                    }
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag(ShioriTestTags.LIBRARY_PANEL_CLOSE),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Close,
                            contentDescription = strings.libraryPanelClose,
                        )
                    }
                }
                HorizontalDivider()
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                        .padding(vertical = 12.dp),
                ) {
                    when (page) {
                        TAB_FILTER -> PlaceholderPage(strings.libraryFilterPlaceholder)
                        TAB_SORT -> SortPage(sort = sort, onSortChange = onSortChange)
                        TAB_DISPLAY -> DisplayPage(
                            displayMode = displayMode,
                            columns = columns,
                            badges = badges,
                            onDisplayModeChange = onDisplayModeChange,
                            onColumnsChange = onColumnsChange,
                            onBadgeToggle = onBadgeToggle,
                        )
                        else -> PlaceholderPage(strings.libraryGroupPlaceholder)
                    }
                }
            }
        }
    }
}

private const val TAB_FILTER = 0
private const val TAB_SORT = 1
private const val TAB_DISPLAY = 2
private const val TAB_GROUP = 3

@Composable
private fun PanelTab(
    index: Int,
    label: String,
    selectedPage: Int,
    onSelect: (Int) -> Unit,
    tag: String,
) {
    Tab(
        selected = selectedPage == index,
        onClick = { onSelect(index) },
        text = { TabText(text = label) },
        modifier = Modifier.testTag(tag),
    )
}

/** 筛选 / 分组 are explicit placeholders — no control that pretends to work. */
@Composable
private fun PlaceholderPage(message: String) {
    Text(
        text = message,
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium,
    )
}

@Composable
private fun SortPage(
    sort: LibrarySort,
    onSortChange: (LibrarySort) -> Unit,
) {
    val strings = LocalShioriStrings.current
    Text(
        text = strings.librarySortHint,
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodySmall,
    )
    LibrarySortType.entries.forEach { type ->
        val active = sort.type == type
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .testTag(ShioriTestTags.librarySortOption(type.key))
                .clickable { onSortChange(sort.select(type)) }
                .padding(horizontal = 24.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = librarySortLabel(type),
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyLarge,
            )
            if (active) {
                Icon(
                    imageVector = if (sort.ascending) {
                        Icons.Filled.ArrowUpward
                    } else {
                        Icons.Filled.ArrowDownward
                    },
                    contentDescription = if (sort.ascending) {
                        strings.librarySortAscending
                    } else {
                        strings.librarySortDescending
                    },
                    modifier = Modifier
                        .size(18.dp)
                        .testTag(ShioriTestTags.LIBRARY_SORT_INDICATOR),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

@Composable
private fun DisplayPage(
    displayMode: LibraryDisplayMode,
    columns: Int,
    badges: LibraryBadgeOptions,
    onDisplayModeChange: (LibraryDisplayMode) -> Unit,
    onColumnsChange: (Int) -> Unit,
    onBadgeToggle: (LibraryBadgeField, Boolean) -> Unit,
) {
    val strings = LocalShioriStrings.current
    Text(
        text = strings.libraryDisplayMode,
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
        style = MaterialTheme.typography.titleSmall,
    )
    FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        LibraryDisplayMode.entries.forEach { mode ->
            FilterChip(
                selected = displayMode == mode,
                onClick = { onDisplayModeChange(mode) },
                label = { Text(libraryDisplayModeLabel(mode)) },
                modifier = Modifier.testTag(ShioriTestTags.libraryDisplayModeOption(mode.key)),
            )
        }
    }

    // Upstream hides the column slider for the list mode; only grids have columns.
    if (displayMode.isGrid) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = strings.libraryColumnsPerRow,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                text = if (columns == SettingsKeys.MIN_LIBRARY_COLUMNS) {
                    strings.libraryColumnsAuto
                } else {
                    strings.libraryColumnsValue(columns)
                },
                color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.labelLarge,
            )
        }
        Slider(
            value = columns.toFloat(),
            onValueChange = { onColumnsChange(it.roundToInt()) },
            valueRange = SettingsKeys.MIN_LIBRARY_COLUMNS.toFloat()..SettingsKeys.MAX_LIBRARY_COLUMNS.toFloat(),
            steps = SettingsKeys.MAX_LIBRARY_COLUMNS - SettingsKeys.MIN_LIBRARY_COLUMNS - 1,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .testTag(ShioriTestTags.LIBRARY_COLUMNS_SLIDER),
        )
        Text(
            text = strings.libraryColumnsHint,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
    }

    // --- T34: 标记和按钮 -------------------------------------------------------------
    PanelHeading(strings.libraryMarkersHeading)
    BadgeToggle(
        label = strings.libraryDownloadBadge,
        checked = badges.showDownloadCount,
        field = LibraryBadgeField.DOWNLOAD_COUNT,
        onToggle = onBadgeToggle,
    )
    BadgeToggle(
        label = strings.libraryUnreadBadge,
        checked = badges.showUnreadCount,
        field = LibraryBadgeField.UNREAD_COUNT,
        onToggle = onBadgeToggle,
    )
    BadgeToggle(
        label = strings.libraryLocalBadge,
        checked = badges.showLocal,
        field = LibraryBadgeField.LOCAL,
        onToggle = onBadgeToggle,
    )
    BadgeToggle(
        label = strings.libraryLanguageBadge,
        checked = badges.showLanguage,
        field = LibraryBadgeField.LANGUAGE,
        onToggle = onBadgeToggle,
    )
    BadgeToggle(
        label = strings.libraryLanguageIcon,
        checked = badges.useLanguageIcon,
        field = LibraryBadgeField.LANGUAGE_ICON,
        onToggle = onBadgeToggle,
    )
    BadgeToggle(
        label = strings.librarySourceBadge,
        checked = badges.showSourceIcon,
        field = LibraryBadgeField.SOURCE_ICON,
        onToggle = onBadgeToggle,
    )
    BadgeToggle(
        label = strings.libraryContinueReadingButton,
        checked = badges.showContinueReading,
        field = LibraryBadgeField.CONTINUE_READING,
        onToggle = onBadgeToggle,
    )

    // --- T34: 标签 --------------------------------------------------------------------
    PanelHeading(strings.libraryTagsHeading)
    BadgeToggle(
        label = strings.libraryCategoryLabels,
        checked = badges.showCategoryLabels,
        field = LibraryBadgeField.CATEGORY_LABELS,
        onToggle = onBadgeToggle,
    )
    Text(
        text = strings.libraryMarkersHint,
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodySmall,
    )
    Text(
        text = strings.libraryCompactDegradeHint,
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodySmall,
    )
}

@Composable
private fun PanelHeading(text: String) {
    Text(
        text = text,
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
        color = MaterialTheme.colorScheme.primary,
        style = MaterialTheme.typography.titleSmall,
    )
}

@Composable
private fun BadgeToggle(
    label: String,
    checked: Boolean,
    field: LibraryBadgeField,
    onToggle: (LibraryBadgeField, Boolean) -> Unit,
) {
    LabeledCheckbox(
        label = label,
        checked = checked,
        onCheckedChange = { onToggle(field, it) },
        modifier = Modifier
            .padding(horizontal = 24.dp)
            .testTag(ShioriTestTags.libraryBadgeToggle(field.key)),
    )
}
