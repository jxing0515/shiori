package app.shiori.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.shiori.ui.ShioriTestTags
import app.shiori.ui.components.SourceIcon
import app.shiori.ui.data.ExtensionManager
import app.shiori.ui.data.InstalledExtensionUi
import app.shiori.ui.platform.LocalShioriStrings
import app.shiori.ui.platform.ShioriStrings
import kotlinx.coroutines.launch
import tachiyomi.presentation.core.components.material.padding

/**
 * 设置 → 扩展 (T22): install / upgrade / uninstall extensions without restarting the app.
 *
 * The screen knows only [ExtensionManager]: the desktop host performs the install in the
 * out-of-process extension host, reloads its own loader, and reports a precise outcome code.
 * File picking is injected ([pickExtensionFile]) so the AWT file dialog stays in `:desktop` and
 * UI tests can supply a path without a real dialog.
 *
 * After every successful install/uninstall the list is re-read, and the Browse tab re-reads the
 * source list on entry — that is the visible "new source appeared without restart" behaviour.
 */
@Composable
fun ExtensionsScreen(
    manager: ExtensionManager,
    pickExtensionFile: () -> String?,
/**
 * Optional host navigation hook: opening one extension's settings page.
 *
 * T36: when null (a screen rendered directly without a host router), the per-extension 设置
 * button is simply not offered — the page is never nested inside the extension list, because a
 * full settings scaffold inside a scrolling column is an unbounded-height layout. The app shell
 * always passes it, so the real UI routes to a full page.
 */
    onOpenSettings: ((sourceId: String, sourceName: String) -> Unit)? = null,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalShioriStrings.current
    // T36: the page lives under 设置 → 浏览 now. The wrapper no longer carries the screen tag:
    // the content does, because the two-pane layout embeds the same content without a wrapper.
    SettingsScaffold(
        title = strings.extensions,
        onBack = onBack,
        modifier = modifier,
    ) {
        ExtensionsContent(
            manager = manager,
            pickExtensionFile = pickExtensionFile,
            onOpenSettings = onOpenSettings,
        )
    }
}

/** T36: the extension page body, embeddable under 设置 → 浏览 (and in the two-pane right pane). */
@Composable
fun ColumnScope.ExtensionsContent(
    manager: ExtensionManager,
    pickExtensionFile: () -> String?,
    onOpenSettings: ((sourceId: String, sourceName: String) -> Unit)? = null,
) {
    val strings = LocalShioriStrings.current
    val scope = rememberCoroutineScope()
    var extensions by remember(manager) { mutableStateOf<List<InstalledExtensionUi>?>(null) }
    var error by remember(manager) { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var resultText by remember { mutableStateOf<String?>(null) }
    var resultOk by remember { mutableStateOf(true) }
    var pendingUninstall by remember { mutableStateOf<InstalledExtensionUi?>(null) }
    var reloadKey by remember { mutableIntStateOf(0) }

    suspend fun refresh() {
        try {
            extensions = manager.installed()
            error = null
        } catch (t: Throwable) {
            error = t.message ?: t::class.simpleName ?: "unknown"
        }
    }

    LaunchedEffect(manager, reloadKey) {
        extensions = null
        refresh()
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(ShioriTestTags.EXTENSIONS_SCREEN),
    ) {
        SettingsNote(text = strings.extensionsInstallHint)
        if (manager.directory.isNotBlank()) {
            SettingsNote(text = strings.extensionsDirectory(manager.directory))
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = MaterialTheme.padding.medium, vertical = MaterialTheme.padding.small),
            verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = {
                        if (busy) return@Button
                        val path = pickExtensionFile()
                        if (path.isNullOrBlank()) {
                            resultOk = false
                            resultText = strings.extensionsPickCancelled
                            return@Button
                        }
                        scope.launch {
                            busy = true
                            val outcome = runCatching { manager.install(path) }
                            busy = false
                            outcome.getOrNull()?.let { installed ->
                                resultOk = installed.ok
                                resultText = buildString {
                                    if (!installed.ok) {
                                        append(strings.extensionsInstallFailed(extensionErrorLabel(installed.code)))
                                        append("：")
                                    }
                                    append(installed.message)
                                }
                            } ?: run {
                                resultOk = false
                                resultText = strings.extensionsInstallFailed(
                                    outcome.exceptionOrNull()?.message ?: "unknown",
                                )
                            }
                            reloadKey += 1
                        }
                    },
                    enabled = !busy,
                    modifier = Modifier.testTag(ShioriTestTags.EXTENSIONS_INSTALL),
                ) {
                    Text(strings.extensionsInstall)
                }
                OutlinedButton(
                    onClick = { reloadKey += 1 },
                    enabled = !busy,
                    modifier = Modifier.testTag(ShioriTestTags.EXTENSIONS_REFRESH),
                ) {
                    Text(strings.extensionsRefresh)
                }
                if (busy) {
                    Text(
                        text = strings.extensionsInstalling,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            resultText?.let { text ->
                Text(
                    text = text,
                    color = if (resultOk) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag(ShioriTestTags.EXTENSIONS_RESULT),
                )
            }
        }

        SettingsSection(title = strings.extensions)
        val failure = error
        when {
            failure != null -> SettingsNote(text = strings.loadFailed(failure))
            extensions == null -> SettingsNote(text = strings.loading)
            extensions.orEmpty().isEmpty() -> Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(MaterialTheme.padding.medium)
                    .testTag(ShioriTestTags.EXTENSIONS_EMPTY),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(text = strings.extensionsEmpty, style = MaterialTheme.typography.bodyLarge)
                Text(
                    text = strings.extensionsEmptyHint,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            else -> Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(ShioriTestTags.EXTENSIONS_LIST),
            ) {
                extensions.orEmpty().forEach { extension ->
                    ExtensionRow(
                        extension = extension,
                        strings = strings,
                        enabled = !busy,
                        onUninstall = { pendingUninstall = extension },
                        onOpenSettings = if (
                            onOpenSettings != null &&
                            extension.isConfigurable &&
                            extension.sourceIds.isNotEmpty()
                        ) {
                            {
                                val sourceId = extension.sourceIds.first()
                                val sourceName =
                                    extension.sourceNames.firstOrNull() ?: extension.displayName ?: extension.packageName
                                onOpenSettings(sourceId, sourceName)
                            }
                        } else {
                            null
                        },
                    )
                }
            }
        }

        SettingsNote(
            text = "安装与卸载都在扩展宿主进程内完成并即时重新扫描：不重启宿主、不重启界面。" +
                "同一扩展包只保留一个版本；升级会删除旧版本文件，降级会被拒绝。",
        )
    }

    val toRemove = pendingUninstall
    if (toRemove != null) {
        AlertDialog(
            onDismissRequest = { pendingUninstall = null },
            title = { Text(strings.extensionsUninstall) },
            text = { Text(strings.extensionsUninstallConfirm(toRemove.displayName ?: toRemove.packageName)) },
            confirmButton = {
                TextButton(
                    modifier = Modifier.testTag(ShioriTestTags.EXTENSIONS_UNINSTALL_CONFIRM),
                    onClick = {
                        pendingUninstall = null
                        scope.launch {
                            busy = true
                            val outcome = runCatching { manager.uninstall(toRemove.packageName) }
                            busy = false
                            outcome.getOrNull()?.let { removed ->
                                resultOk = removed.ok
                                resultText = if (removed.ok) {
                                    removed.message
                                } else {
                                    strings.extensionsUninstallFailed(extensionErrorLabel(removed.code))
                                }
                            } ?: run {
                                resultOk = false
                                resultText = strings.extensionsUninstallFailed(
                                    outcome.exceptionOrNull()?.message ?: "unknown",
                                )
                            }
                            reloadKey += 1
                        }
                    },
                ) { Text(strings.extensionsUninstall) }
            },
            dismissButton = {
                TextButton(
                    modifier = Modifier.testTag(ShioriTestTags.EXTENSIONS_UNINSTALL_CANCEL),
                    onClick = { pendingUninstall = null },
                ) { Text(strings.extensionsCancel) }
            },
        )
    }
}

@Composable
private fun ExtensionRow(
    extension: InstalledExtensionUi,
    strings: ShioriStrings,
    enabled: Boolean,
    onUninstall: () -> Unit,
    onOpenSettings: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(ShioriTestTags.extensionRow(extension.packageName))
            .padding(horizontal = MaterialTheme.padding.medium, vertical = MaterialTheme.padding.small),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
    ) {
        SourceIcon(
            name = extension.displayName ?: extension.packageName,
            seed = extension.packageName.hashCode(),
            iconUrl = extension.iconUrl,
            testKey = "ext-${extension.packageName}",
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = extension.displayName ?: extension.packageName,
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                text = extension.packageName,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                text = buildString {
                    append(strings.extensionsVersion(extension.versionName))
                    if (extension.sourceNames.isNotEmpty()) {
                        append(" · ")
                        append(strings.extensionsSourceCount(extension.sourceNames.size))
                        append("：")
                        append(extension.sourceNames.joinToString(", "))
                    }
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                text = if (extension.loaded) {
                    strings.extensionsLoaded
                } else {
                    strings.extensionsLoadFailed + (extension.loadError?.let { "：$it" } ?: "")
                },
                color = if (extension.loaded) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.error
                },
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (onOpenSettings != null) {
            OutlinedButton(
                onClick = onOpenSettings,
                enabled = enabled,
                modifier = Modifier.testTag(ShioriTestTags.extensionSettingsButton(extension.packageName)),
            ) {
                Text(strings.extensionSettings)
            }
        }
        OutlinedButton(
            onClick = onUninstall,
            enabled = enabled,
            modifier = Modifier.testTag(ShioriTestTags.extensionUninstall(extension.packageName)),
        ) {
            Text(strings.extensionsUninstall)
        }
    }
}

/**
 * The distinguishable reasons from `ExtensionInstallCode` / `ExtensionUninstallCode`, in the
 * user's language. The host's `message` carries the detail; this is the short classification.
 */
fun extensionErrorLabel(code: String): String = when (code) {
    "FILE_CORRUPT" -> "文件损坏"
    "UNSUPPORTED_FORMAT" -> "不支持的文件类型"
    "MANIFEST_MISSING" -> "缺少 manifest 元数据"
    "MANIFEST_INVALID" -> "manifest 无效"
    "DEX_CONVERSION_FAILED" -> "dex 转换失败"
    "DEX_TOOLS_MISSING" -> "缺少 dex-tools"
    "CLASS_LOAD_FAILED" -> "类加载失败（扩展不可实例化）"
    "ALREADY_INSTALLED" -> "已安装相同版本"
    "DOWNGRADE_REJECTED" -> "拒绝降级"
    "VERSION_CONFLICT" -> "版本冲突"
    "IO_ERROR" -> "写入失败"
    "NOT_FOUND" -> "未找到扩展"
    "UNSUPPORTED" -> "宿主不支持"
    "INTERNAL_ERROR" -> "内部错误"
    else -> code
}



