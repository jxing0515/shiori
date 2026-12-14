package app.shiori.ui.screens.settings

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import app.shiori.ui.ShioriTestTags
import app.shiori.ui.model.ShioriBuildInfo
import app.shiori.ui.platform.LocalShioriHost
import app.shiori.ui.platform.LocalShioriNotifier
import app.shiori.ui.platform.LocalShioriStrings
import app.shiori.ui.settings.LocalShioriSettingsActions
import app.shiori.ui.settings.LocalShioriSettingsStore
import kotlinx.coroutines.launch

/**
 * 高级 — real paths + maintenance actions.
 *
 * Consumers:
 *  - data/log directory: `SettingsActions` reports the live runtime paths; opening calls
 *    `LocalShioriHost.openDirectory` (java.awt.Desktop);
 *  - clear history: `HistoryRepository.deleteAllHistory` via `SettingsActions` (chapter reading
 *    positions are untouched) and the History tab reloads;
 *  - clear cache: deletes the Coil disk cache directory and reports the bytes freed;
 *  - version / upstream SHA: the same `ShioriBuildInfo` the About screen shows.
 *
 * Tracking logins and cloud backups are out of scope for T15 and are stated as such rather than
 * shown as broken entry points.
 */
@Composable
fun AdvancedSettingsScreen(
    buildInfo: ShioriBuildInfo,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    /** T30: 设置 → 高级 → 扩展诊断 (full host diagnostics moved off the browse screen). */
    onOpenExtensionDiagnostics: () -> Unit = {},
) {
    val strings = LocalShioriStrings.current
    SettingsScaffold(
        title = strings.settingsAdvanced,
        onBack = onBack,
        modifier = modifier,
        screenTag = ShioriTestTags.SETTINGS_ADVANCED_SCREEN,
    ) {
        AdvancedSettingsContent(
            buildInfo = buildInfo,
            onOpenExtensionDiagnostics = onOpenExtensionDiagnostics,
        )
    }
}

/** T36: the page body, embeddable in the two-pane right pane. */
@Composable
fun ColumnScope.AdvancedSettingsContent(
    buildInfo: ShioriBuildInfo,
    onOpenExtensionDiagnostics: () -> Unit = {},
) {
    val strings = LocalShioriStrings.current
    val actions = LocalShioriSettingsActions.current
    val settingsStore = LocalShioriSettingsStore.current
    val host = LocalShioriHost.current
    val notifier = LocalShioriNotifier.current
    val scope = rememberCoroutineScope()

    SettingsSection(title = "目录")
    SettingsRow(
        title = strings.dataDirectoryTitle,
        value = actions.dataDirectory,
        onClick = { host.openDirectory(actions.dataDirectory) },
        modifier = Modifier.testTag(ShioriTestTags.SETTINGS_OPEN_DATA_DIR),
    )
    SettingsRow(
        title = strings.logDirectoryTitle,
        value = actions.logDirectory,
        onClick = { host.openDirectory(actions.logDirectory) },
        modifier = Modifier.testTag(ShioriTestTags.SETTINGS_OPEN_LOG_DIR),
    )

    SettingsSection(title = "扩展")
    SettingsRow(
        title = "扩展诊断",
        summary = "加载失败原因、重复扩展版本、扩展目录（浏览页只显示一行摘要）",
        onClick = onOpenExtensionDiagnostics,
        modifier = Modifier.testTag(ShioriTestTags.SETTINGS_ROW_EXTENSION_DIAGNOSTICS),
    )

    SettingsSection(title = "版本与来源")
    SettingsRow(
        title = strings.version,
        value = buildInfo.version,
        modifier = Modifier.testTag(ShioriTestTags.SETTINGS_VERSION_ROW),
    )
    SettingsRow(
        title = strings.upstreamShaTitle,
        value = buildInfo.upstreamBaseCommit.take(12),
        summary = strings.copyUpstreamSha,
        onClick = {
            host.copyToClipboard(buildInfo.upstreamBaseCommit)
            notifier.notify(strings.settingsCopied)
        },
        modifier = Modifier.testTag(ShioriTestTags.SETTINGS_UPSTREAM_ROW),
    )

    SettingsSection(title = "首次启动引导")
    SettingsRow(
        title = strings.settingsShowOnboarding,
        summary = strings.settingsShowOnboardingSummary,
        onClick = { settingsStore.setOnboardingDone(false) },
        modifier = Modifier.testTag(ShioriTestTags.SETTINGS_SHOW_ONBOARDING),
    )

    SettingsSection(title = "维护")
    SettingsRow(
        title = strings.clearHistoryTitle,
        summary = strings.clearHistorySummary,
        onClick = {
            scope.launch {
                val ok = actions.clearHistory()
                notifier.notify(
                    if (ok) strings.clearHistoryDone else strings.historyClearFailed,
                )
            }
        },
        modifier = Modifier.testTag(ShioriTestTags.SETTINGS_CLEAR_HISTORY),
    )
    SettingsRow(
        title = strings.clearCacheTitle,
        summary = strings.clearCacheSummary,
        onClick = {
            scope.launch {
                val freed = actions.clearCache()
                notifier.notify(strings.clearCacheDone(strings.bytesFreed(freed)))
            }
        },
        modifier = Modifier.testTag(ShioriTestTags.SETTINGS_CLEAR_CACHE),
    )

    SettingsNote(
        text = "跟踪服务登录（Bangumi / MAL / AniList）与云备份（Google Drive / Dropbox）" +
            "不在本期范围，因此没有入口，也没有仿造登录界面。",
    )
}
