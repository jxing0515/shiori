package app.shiori.ui.screens.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.shiori.ui.ShioriTestTags
import app.shiori.ui.components.ShioriTopBar
import app.shiori.ui.data.BackupStore
import app.shiori.ui.data.ExtensionManager
import app.shiori.ui.data.StorageUsageStore
import app.shiori.ui.data.UnavailableStorageUsageStore
import app.shiori.ui.model.ShioriBuildInfo
import app.shiori.ui.model.ShioriCategory
import app.shiori.ui.components.ContentColumnAlign
import app.shiori.ui.components.ContentColumnSpec
import app.shiori.ui.components.ContentColumnWidth
import app.shiori.ui.platform.LocalShioriStrings
import app.shiori.ui.platform.LocalWindowSizeClass
import app.shiori.ui.components.ProvideContentColumn
import app.shiori.ui.platform.WindowSizeClass
import app.shiori.ui.screens.AboutScreen
import app.shiori.ui.screens.DataAndStorageContent
import tachiyomi.presentation.core.components.material.padding

/**
 * 设置 root — upstream `SettingsScreen` / `SettingsMainScreen`.
 *
 * Two layouts, chosen by the T28 window tier ([LocalWindowSizeClass]):
 *
 *  - **EXPANDED** (> 1200dp): upstream's tablet two-pane layout. The left pane lists the ten
 *    categories (icon + title + grey subtitle, like upstream `TextPreferenceWidget`), the right pane
 *    embeds the selected category's page. Switching categories re-composes the right pane — it does
 *    **not** push a route, so there is no page transition and the back stack stays put.
 *  - **COMPACT / MEDIUM**: the single-column list. Tapping a row pushes the category's page (back
 *    arrow returns here), which is exactly the T15 behaviour — a narrow window never gets squeezed
 *    into two columns.
 *
 * The ten categories are upstream's set. 进度记录 and 隐私 are honest limitation pages (their
 * upstream features need a server / cannot protect a desktop account); 浏览 promotes the extension
 * manager and adds the one global-search setting that has a real consumer.
 */
@Composable
fun SettingsScreen(
    buildInfo: ShioriBuildInfo,
    onOpenAppearance: () -> Unit,
    onOpenReader: () -> Unit,
    onOpenLibrary: () -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenProgress: () -> Unit,
    onOpenBrowse: () -> Unit,
    onOpenDataAndStorage: () -> Unit,
    onOpenPrivacy: () -> Unit,
    onOpenAdvanced: () -> Unit,
    onOpenAbout: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    /** T36: embedded extension manager (设置 → 浏览 already owns the T22 page). */
    extensions: ExtensionManager = ExtensionManager.Unavailable,
    pickExtensionFile: () -> String? = { null },
    /** T36: 数据与存储 is embedded in the right pane on wide windows. */
    storageStore: StorageUsageStore = UnavailableStorageUsageStore,
    /** T38: 备份与恢复, embedded with the 数据与存储 page (null keeps the honest "not wired" note). */
    backupStore: BackupStore? = null,
    /** T38: a successful backup import replaces library rows — the shell re-reads the shelf. */
    onBackupImported: () -> Unit = {},
    categories: List<ShioriCategory> = emptyList(),
    onOpenExtensionDiagnostics: () -> Unit = {},
    /** T36: 浏览 → one extension's own settings page (routed by the shell as a full page). */
    onOpenExtensionSettings: (sourceId: String, sourceName: String) -> Unit = { _, _ -> },
) {
    val tier = LocalWindowSizeClass.current
    val onOpen: (SettingsCategory) -> Unit = { category ->
        when (category) {
            SettingsCategory.APPEARANCE -> onOpenAppearance()
            SettingsCategory.LIBRARY -> onOpenLibrary()
            SettingsCategory.READER -> onOpenReader()
            SettingsCategory.DOWNLOADS -> onOpenDownloads()
            SettingsCategory.PROGRESS -> onOpenProgress()
            SettingsCategory.BROWSE -> onOpenBrowse()
            SettingsCategory.DATA_AND_STORAGE -> onOpenDataAndStorage()
            SettingsCategory.PRIVACY -> onOpenPrivacy()
            SettingsCategory.ADVANCED -> onOpenAdvanced()
            SettingsCategory.ABOUT -> onOpenAbout()
        }
    }

    if (tier == WindowSizeClass.EXPANDED) {
        SettingsTwoPane(
            buildInfo = buildInfo,
            extensions = extensions,
            pickExtensionFile = pickExtensionFile,
            storageStore = storageStore,
            backupStore = backupStore,
            onBackupImported = onBackupImported,
            categories = categories,
            onOpenExtensionDiagnostics = onOpenExtensionDiagnostics,
            onOpenExtensionSettings = onOpenExtensionSettings,
            onBack = onBack,
            modifier = modifier,
        )
    } else {
        SettingsSinglePane(onOpen = onOpen, onBack = onBack, modifier = modifier)
    }
}

/** COMPACT / MEDIUM: the T15 single-column list (now with the leading icon and subtitles). */
@Composable
private fun SettingsSinglePane(
    onOpen: (SettingsCategory) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalShioriStrings.current
    SettingsScaffold(
        title = strings.settings,
        onBack = onBack,
        modifier = modifier,
        screenTag = ShioriTestTags.SETTINGS_SCREEN,
    ) {
        SettingsCategory.entries.forEach { category ->
            SettingsCategoryRow(
                title = category.title(),
                subtitle = category.subtitle(),
                icon = category.icon,
                showChevron = true,
                onClick = { onOpen(category) },
                modifier = Modifier.testTag(ShioriTestTags.settingsCategoryRow(category.key)),
                iconTag = ShioriTestTags.settingsCategoryIcon(category.key),
            )
        }
    }
}

/** EXPANDED: category list on the left, the selected category embedded on the right. */
@Composable
private fun SettingsTwoPane(
    buildInfo: ShioriBuildInfo,
    extensions: ExtensionManager,
    pickExtensionFile: () -> String?,
    storageStore: StorageUsageStore,
    backupStore: BackupStore?,
    onBackupImported: () -> Unit,
    categories: List<ShioriCategory>,
    onOpenExtensionDiagnostics: () -> Unit,
    onOpenExtensionSettings: (sourceId: String, sourceName: String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalShioriStrings.current
    // The selection is local: switching categories never changes the navigation stack.
    var selected by remember { mutableStateOf(SettingsCategory.APPEARANCE) }

    Row(
        modifier = modifier
            .fillMaxSize()
            .testTag(ShioriTestTags.SETTINGS_SCREEN),
    ) {
        Column(
            modifier = Modifier
                .width(SETTINGS_CATEGORY_PANE_WIDTH)
                .fillMaxHeight()
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                .testTag(ShioriTestTags.SETTINGS_CATEGORY_PANE),
        ) {
            ShioriTopBar(title = strings.settings, onBack = onBack)
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp, vertical = MaterialTheme.padding.extraSmall),
            ) {
                SettingsCategory.entries.forEach { category ->
                    SettingsCategoryRow(
                        title = category.title(),
                        subtitle = category.subtitle(),
                        icon = category.icon,
                        selected = category == selected,
                        onClick = { selected = category },
                        modifier = Modifier.testTag(
                            ShioriTestTags.settingsCategoryRow(category.key),
                        ),
                        iconTag = ShioriTestTags.settingsCategoryIcon(category.key),
                    )
                }
            }
        }

        // A 1dp rule instead of VerticalDivider: the embedded page owns its own background, and
        // this keeps the split visible in both light and dark themes.
        Box(
            modifier = Modifier
                .width(1.dp)
                .fillMaxHeight()
                .background(MaterialTheme.colorScheme.outlineVariant),
        )

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .testTag(ShioriTestTags.SETTINGS_DETAIL_PANE),
        ) {
            // T41: the right pane gets its own 840dp column, aligned to the start so the page stays
            // against the 1dp rule instead of floating in the middle of a maximised window (§5.4).
            // The left pane is deliberately left alone: its top bar measures the pane width, not the
            // window, so it computes a 0dp gutter by itself.
            ProvideContentColumn(
                ContentColumnSpec(ContentColumnWidth.Lists, ContentColumnAlign.Start),
            ) {
                SettingsDetailPane(
                    category = selected,
                    buildInfo = buildInfo,
                    extensions = extensions,
                    pickExtensionFile = pickExtensionFile,
                    storageStore = storageStore,
                    backupStore = backupStore,
                    onBackupImported = onBackupImported,
                    categories = categories,
                    onOpenExtensionDiagnostics = onOpenExtensionDiagnostics,
                    onOpenExtensionSettings = onOpenExtensionSettings,
                )
            }
        }
    }
}

@Composable
private fun SettingsDetailPane(
    category: SettingsCategory,
    buildInfo: ShioriBuildInfo,
    extensions: ExtensionManager,
    pickExtensionFile: () -> String?,
    storageStore: StorageUsageStore,
    backupStore: BackupStore?,
    onBackupImported: () -> Unit,
    categories: List<ShioriCategory>,
    onOpenExtensionDiagnostics: () -> Unit,
    onOpenExtensionSettings: (sourceId: String, sourceName: String) -> Unit,
) {
    val strings = LocalShioriStrings.current
    when (category) {
        SettingsCategory.APPEARANCE -> SettingsDetailScaffold(
            title = strings.settingsAppearance,
            screenTag = ShioriTestTags.SETTINGS_APPEARANCE_SCREEN,
        ) { AppearanceSettingsContent() }

        SettingsCategory.LIBRARY -> SettingsDetailScaffold(
            title = strings.settingsLibrary,
            screenTag = ShioriTestTags.SETTINGS_LIBRARY_SCREEN,
        ) { LibrarySettingsContent(categories = categories) }

        SettingsCategory.READER -> SettingsDetailScaffold(
            title = strings.settingsReader,
            screenTag = ShioriTestTags.SETTINGS_READER_SCREEN,
        ) { ReaderSettingsContent() }

        SettingsCategory.DOWNLOADS -> SettingsDetailScaffold(
            title = strings.settingsDownloads,
            screenTag = ShioriTestTags.SETTINGS_DOWNLOADS_SCREEN,
        ) { DownloadSettingsContent() }

        SettingsCategory.PROGRESS -> SettingsDetailScaffold(
            title = strings.settingsProgress,
            screenTag = ShioriTestTags.SETTINGS_PROGRESS_SCREEN,
        ) { ProgressSettingsContent() }

        // The body carries the screen tag itself (EXTENSIONS_SCREEN / DATA_STORAGE_SCREEN), so the
        // wrapper must not repeat it.
        SettingsCategory.BROWSE -> SettingsDetailScaffold(
            title = strings.settingsBrowse,
        ) {
            BrowseSettingsContent(
                manager = extensions,
                pickExtensionFile = pickExtensionFile,
                onOpenSettings = onOpenExtensionSettings,
            )
        }

        SettingsCategory.DATA_AND_STORAGE -> SettingsDetailScaffold(
            title = strings.settingsDataAndStorage,
        ) {
            DataAndStorageContent(
                storageStore = storageStore,
                backupStore = backupStore,
                onBackupImported = onBackupImported,
            )
        }

        SettingsCategory.PRIVACY -> SettingsDetailScaffold(
            title = strings.settingsPrivacy,
            screenTag = ShioriTestTags.SETTINGS_PRIVACY_SCREEN,
        ) { PrivacySettingsContent() }

        SettingsCategory.ADVANCED -> SettingsDetailScaffold(
            title = strings.settingsAdvanced,
            screenTag = ShioriTestTags.SETTINGS_ADVANCED_SCREEN,
        ) {
            AdvancedSettingsContent(
                buildInfo = buildInfo,
                onOpenExtensionDiagnostics = onOpenExtensionDiagnostics,
            )
        }

        // About keeps its own page: it has a header, version card and component provenance.
        SettingsCategory.ABOUT -> AboutScreen(buildInfo = buildInfo)
    }
}

/** Wide enough for two `bodyLarge` lines of Chinese without wrapping, narrow enough to leave the
 *  detail pane > 800dp at the EXPANDED threshold (1201dp). */
private val SETTINGS_CATEGORY_PANE_WIDTH = 320.dp
