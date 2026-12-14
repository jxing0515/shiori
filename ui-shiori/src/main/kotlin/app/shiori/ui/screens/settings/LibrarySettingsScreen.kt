package app.shiori.ui.screens.settings

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import app.shiori.ui.ShioriTestTags
import app.shiori.ui.model.ShioriCategory
import app.shiori.ui.platform.LocalShioriStrings
import app.shiori.ui.settings.LIBRARY_COLUMNS_ADAPTIVE
import app.shiori.ui.settings.LocalShioriSettingsStore

/**
 * 书架 — grid columns, unread badges and the default category.
 *
 * Consumers: `LibraryScreen` reads columns/badges from `LocalShioriSettings` (next frame);
 * [app.shiori.ui.settings.ShioriSettings.defaultCategoryId] is read by `SqlLibraryStore.add`
 * (T21), so a manga added to the shelf joins that category. [categories] is the reactive list from
 * `CategoryStore`; the system category (id 0, "未分类") is not offered — it is not a real
 * destination upstream either.
 */
@Composable
fun LibrarySettingsScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    categories: List<ShioriCategory> = emptyList(),
) {
    val strings = LocalShioriStrings.current
    SettingsScaffold(
        title = strings.settingsLibrary,
        onBack = onBack,
        modifier = modifier,
        screenTag = ShioriTestTags.SETTINGS_LIBRARY_SCREEN,
    ) {
        LibrarySettingsContent(categories = categories)
    }
}

/** T36: the page body, embeddable in the two-pane right pane. */
@Composable
fun ColumnScope.LibrarySettingsContent(categories: List<ShioriCategory> = emptyList()) {
    val strings = LocalShioriStrings.current
    val store = LocalShioriSettingsStore.current
    val settings by store.settings.collectAsState()

    SettingsSection(title = strings.settingsLibrary)
    SettingsChoiceRow(
        title = strings.libraryGridColumns,
        options = listOf(
            LIBRARY_COLUMNS_ADAPTIVE to strings.libraryColumnsAdaptive,
        ) + listOf(3, 4, 5, 6).map { it to strings.libraryColumnsOption(it) },
        selected = settings.libraryColumns,
        onSelect = store::setLibraryColumns,
        testPrefix = "library-columns",
    )

    SettingsSwitchRow(
        title = strings.libraryShowUnreadBadges,
        summary = strings.libraryShowUnreadBadgesSummary,
        checked = settings.showUnreadBadges,
        onCheckedChange = store::setShowUnreadBadges,
        switchTag = ShioriTestTags.SETTINGS_UNREAD_BADGES_SWITCH,
    )

    // T13: 定时更新检查 — switch + interval + the store-provided next run time. Rendered only when
    // the installed settings store implements the scheduled-update capability (the desktop store
    // does); previews/fakes with InMemorySettingsStore keep this page unchanged.
    ScheduledUpdateSettingsContent()

    SettingsSection(title = strings.settingsDefaultCategory)
    SettingsChoiceRow<Long?>(
        title = strings.settingsDefaultCategory,
        summary = strings.settingsDefaultCategorySummary,
        options = listOf<Pair<Long?, String>>(null to strings.settingsDefaultCategoryNone) +
            categories
                .filterNot { it.isSystem }
                .map { it.id as Long? to it.name },
        selected = settings.defaultCategoryId,
        onSelect = store::setDefaultCategory,
        testPrefix = "default-category",
    )
}
