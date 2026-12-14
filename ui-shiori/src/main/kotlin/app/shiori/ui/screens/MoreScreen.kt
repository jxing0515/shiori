package app.shiori.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.outlined.Category
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.NewReleases
import androidx.compose.material.icons.outlined.QueryStats
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import app.shiori.ui.ShioriTestTags
import app.shiori.ui.components.MoreEntryRow
import app.shiori.ui.components.MoreGroupDivider
import app.shiori.ui.components.MoreSwitchRow
import app.shiori.ui.components.ShioriTopBar
import app.shiori.ui.model.ShioriBuildInfo
import app.shiori.ui.components.ContentColumn
import app.shiori.ui.components.ContentColumnSpec
import app.shiori.ui.components.ContentColumnWidth
import app.shiori.ui.platform.LocalShioriNotifier
import app.shiori.ui.platform.LocalShioriStrings
import app.shiori.ui.components.ProvideContentColumn
import app.shiori.ui.screens.category.CategoryStrings
import tachiyomi.presentation.core.components.material.padding

/**
 * 更多 — upstream `MoreScreen` (Komikku `presentation/more/MoreScreen.kt`).
 *
 * Structure matches the reference tablet screenshot, in three layers:
 *
 *  1. 开关区 — 仅限已下载内容 / 无痕模式. Both are real: the first is forwarded to
 *     `LibraryStore.setDownloadedOnly` (the store filters, not this screen) and the second is read
 *     by `ReaderDataBridge.saveProgress` before any reading record is written.
 *  2. 列表区 — 下载队列 / 分类 / 统计 / 库更新错误 / 数据与存储 / 批量导入.
 *  3. 底部 — 设置 / 关于.
 *
 * The two switches arrive as state + callbacks instead of reading a store here, so the app shell
 * owns the single persisted source (`SettingsStore`) and this screen stays testable.
 */
@Composable
fun MoreScreen(
    buildInfo: ShioriBuildInfo,
    onOpenAbout: () -> Unit,
    onOpenStatistics: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onOpenDownloads: () -> Unit = {},
    /** T14: null keeps the placeholder behaviour for callers that do not wire categories. */
    onOpenCategories: (() -> Unit)? = null,
    /** T35: 库更新错误 — the same T26 page the Updates tab links to, reachable from here too. */
    onOpenLibraryUpdateErrors: () -> Unit = {},
    /** T35: 数据与存储 (real directories + measured usage, backup/restore still a placeholder). */
    onOpenDataAndStorage: () -> Unit = {},
    /** T35: 批量导入 (honest "not wired in this version" page). */
    onOpenBatchImport: () -> Unit = {},
    /** T35: 仅限已下载内容 — switch state owned by the app shell. */
    downloadedOnly: Boolean = false,
    onDownloadedOnlyChange: (Boolean) -> Unit = {},
    /** T35: 无痕模式 — switch state owned by the app shell. */
    incognitoMode: Boolean = false,
    onIncognitoModeChange: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val strings = LocalShioriStrings.current
    val notifier = LocalShioriNotifier.current

    fun notImplemented(label: String) {
        notifier.notify(strings.comingSoon(label))
    }

    // T41: 840dp content column — rows stop at a readable width on a wide window;
    // the top bar reads the same local and only indents its own content.
    ProvideContentColumn(ContentColumnSpec(ContentColumnWidth.Lists)) {
        Column(
            modifier = modifier
                .fillMaxSize()
                .testTag(ShioriTestTags.MORE_SCREEN),
        ) {
            ShioriTopBar(title = strings.moreTitle)

            // T41: the scrolling body is the constrained part; the top bar above stays full width.
            ContentColumn {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(bottom = MaterialTheme.padding.large),
                ) {
                    // --- 开关区 -----------------------------------------------------------------
                    MoreSwitchRow(
                        icon = Icons.Outlined.CloudOff,
                        title = strings.moreDownloadedOnly,
                        subtitle = strings.moreDownloadedOnlySummary,
                        checked = downloadedOnly,
                        onCheckedChange = onDownloadedOnlyChange,
                        switchTag = ShioriTestTags.MORE_DOWNLOADED_ONLY_SWITCH,
                        modifier = Modifier.testTag(ShioriTestTags.MORE_DOWNLOADED_ONLY_ENTRY),
                    )
                    MoreSwitchRow(
                        icon = Icons.Outlined.VisibilityOff,
                        title = strings.moreIncognitoMode,
                        subtitle = strings.moreIncognitoModeSummary,
                        checked = incognitoMode,
                        onCheckedChange = onIncognitoModeChange,
                        switchTag = ShioriTestTags.MORE_INCOGNITO_SWITCH,
                        modifier = Modifier.testTag(ShioriTestTags.MORE_INCOGNITO_ENTRY),
                    )

                    MoreGroupDivider()

                    // --- 列表区 -------------------------------------------------------------------
                    MoreEntryRow(
                        icon = Icons.Outlined.Download,
                        title = strings.moreDownloadQueue,
                        subtitle = strings.downloadQueueEntryHint,
                        onClick = onOpenDownloads,
                        modifier = Modifier.testTag(ShioriTestTags.MORE_DOWNLOADS_ENTRY),
                    )
                    MoreEntryRow(
                        icon = Icons.Outlined.Category,
                        title = strings.moreCategories,
                        subtitle = if (onOpenCategories != null) CategoryStrings.categoriesHint else strings.morePlaceholderHint,
                        onClick = {
                            if (onOpenCategories != null) onOpenCategories() else notImplemented(strings.moreCategories)
                        },
                        modifier = Modifier.testTag(ShioriTestTags.MORE_CATEGORIES_ENTRY),
                    )
                    MoreEntryRow(
                        icon = Icons.Outlined.QueryStats,
                        title = strings.moreStatistics,
                        subtitle = strings.statisticsEntryHint,
                        onClick = onOpenStatistics,
                        modifier = Modifier.testTag(ShioriTestTags.MORE_STATISTICS_ENTRY),
                    )
                    MoreEntryRow(
                        icon = Icons.Outlined.NewReleases,
                        title = strings.moreLibraryUpdateErrors,
                        subtitle = strings.moreLibraryUpdateErrorsSummary,
                        onClick = onOpenLibraryUpdateErrors,
                        modifier = Modifier.testTag(ShioriTestTags.MORE_UPDATE_ERRORS_ENTRY),
                    )
                    MoreEntryRow(
                        icon = Icons.Outlined.Storage,
                        title = strings.moreDataAndStorage,
                        subtitle = strings.dataAndStorageEntrySummary,
                        onClick = onOpenDataAndStorage,
                        modifier = Modifier.testTag(ShioriTestTags.MORE_DATA_STORAGE_ENTRY),
                    )
                    MoreEntryRow(
                        icon = Icons.AutoMirrored.Outlined.PlaylistAdd,
                        title = strings.moreBatchImport,
                        subtitle = strings.moreBatchImportSummary,
                        onClick = onOpenBatchImport,
                        modifier = Modifier.testTag(ShioriTestTags.MORE_BATCH_IMPORT_ENTRY),
                    )

                    MoreGroupDivider()

                    // --- 底部 ---------------------------------------------------------------------
                    MoreEntryRow(
                        icon = Icons.Outlined.Settings,
                        title = strings.moreSettings,
                        subtitle = strings.settingsAppearanceSummary,
                        onClick = onOpenSettings,
                        modifier = Modifier.testTag(ShioriTestTags.MORE_SETTINGS_ENTRY),
                    )
                    MoreEntryRow(
                        icon = Icons.Outlined.Info,
                        title = strings.moreAbout,
                        onClick = onOpenAbout,
                        modifier = Modifier.testTag(ShioriTestTags.MORE_ABOUT_ENTRY),
                    )

                    Text(
                        text = strings.moreVersionLine(buildInfo.version),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(MaterialTheme.padding.medium),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }
}
