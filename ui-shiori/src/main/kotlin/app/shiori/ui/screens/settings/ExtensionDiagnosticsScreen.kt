package app.shiori.ui.screens.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import app.shiori.ui.ShioriTestTags
import app.shiori.ui.data.Catalogue
import app.shiori.ui.data.CatalogueDiagnostics
import app.shiori.ui.data.ExtensionDiagnostics
import app.shiori.ui.platform.LocalShioriStrings
import tachiyomi.presentation.core.components.material.padding

/**
 * T30 — 设置 → 高级 → 扩展诊断.
 *
 * The browse screen only shows a one-line summary ("29 个源可用 · 1 个扩展不可用"), so this page
 * is where the full internal details live: the host's load-failure text verbatim (including the
 * exception), every skipped duplicate extension version, the extension directory the host reads
 * and the filter-tree failures. Reachable from 设置 → 高级 and from the summary's 查看详情.
 *
 * Reads through [CatalogueDiagnostics] (the desktop `ExtensionCatalogue` implements it and the
 * `ProgressAwareCatalogue` wrapper forwards it). A catalogue without diagnostics states that
 * plainly instead of rendering an empty page that looks broken.
 */
@Composable
fun ExtensionDiagnosticsScreen(
    catalogue: Catalogue,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalShioriStrings.current
    var diagnostics by remember(catalogue) { mutableStateOf<ExtensionDiagnostics?>(null) }
    var loading by remember(catalogue) { mutableStateOf(true) }
    var error by remember(catalogue) { mutableStateOf<String?>(null) }

    LaunchedEffect(catalogue) {
        loading = true
        error = null
        try {
            diagnostics = (catalogue as? CatalogueDiagnostics)?.refreshDiagnostics()
        } catch (t: Throwable) {
            error = t.message ?: t::class.simpleName ?: "unknown"
        } finally {
            loading = false
        }
    }

    SettingsScaffold(
        title = "扩展诊断",
        onBack = onBack,
        modifier = modifier,
        screenTag = ShioriTestTags.EXTENSION_DIAGNOSTICS_SCREEN,
    ) {
        SettingsNote(
            text = "浏览页只显示一行状态摘要；这里保留完整信息，包含宿主抛出的原始错误与重复扩展文件名。",
        )

        val snapshot = diagnostics
        when {
            loading -> SettingsNote(
                text = strings.loading,
                modifier = Modifier.testTag(ShioriTestTags.EXTENSION_DIAGNOSTICS_LOADING),
            )

            error != null -> SettingsNote(
                text = "读取扩展诊断失败：$error",
                modifier = Modifier.testTag(ShioriTestTags.EXTENSION_DIAGNOSTICS_EMPTY),
            )

            snapshot == null -> SettingsNote(
                text = "当前数据源不提供扩展诊断（没有连接扩展宿主）。",
                modifier = Modifier.testTag(ShioriTestTags.EXTENSION_DIAGNOSTICS_EMPTY),
            )

            else -> DiagnosticsBody(snapshot)
        }
    }
}

@Composable
private fun DiagnosticsBody(diagnostics: ExtensionDiagnostics) {
    Column(modifier = Modifier.testTag(ShioriTestTags.EXTENSION_DIAGNOSTICS_CONTENT)) {
        SettingsSection(title = "概况")
        SettingsRow(title = "可用源", value = "${diagnostics.availableSources} 个")
        SettingsRow(
            title = "扩展目录",
            value = diagnostics.extensionDirectory ?: "未知",
            summary = diagnostics.extensionStatus,
            modifier = Modifier.testTag(ShioriTestTags.EXTENSION_DIAGNOSTICS_DIRECTORY),
        )
        SettingsRow(title = "加载失败的扩展", value = "${diagnostics.failures.size} 个")
        SettingsRow(title = "跳过的重复版本", value = "${diagnostics.duplicates.size} 个")
        if (diagnostics.filterFailures.isNotEmpty()) {
            SettingsRow(title = "筛选器读取失败", value = "${diagnostics.filterFailures.size} 个")
        }

        if (!diagnostics.hasProblems) {
            SettingsSection(title = "结果")
            SettingsNote(text = "没有发现问题：所有已安装扩展都加载成功，也没有重复版本。")
        }

        if (diagnostics.failures.isNotEmpty()) {
            SettingsSection(title = "加载失败原因（完整）")
            DiagnosticsLines(
                lines = diagnostics.failures,
                tag = ShioriTestTags.EXTENSION_DIAGNOSTICS_FAILURES,
            )
        }

        if (diagnostics.duplicates.isNotEmpty()) {
            SettingsSection(title = "重复扩展版本被跳过（完整文件名）")
            DiagnosticsLines(
                lines = diagnostics.duplicates,
                tag = ShioriTestTags.EXTENSION_DIAGNOSTICS_DUPLICATES,
            )
        }

        if (diagnostics.filterFailures.isNotEmpty()) {
            SettingsSection(title = "筛选器读取失败（该源降级为无筛选器）")
            DiagnosticsLines(
                lines = diagnostics.filterFailures,
                tag = ShioriTestTags.EXTENSION_DIAGNOSTICS_FILTER_FAILURES,
            )
        }
    }
}

/** Full, selectable lines — never truncated: diagnostics are read by a human debugging a source. */
@Composable
private fun DiagnosticsLines(lines: List<String>, tag: String) {
    SelectionContainer {
        Column(
            modifier = Modifier
                .testTag(tag)
                .fillMaxWidth()
                .padding(
                    horizontal = MaterialTheme.padding.medium,
                    vertical = MaterialTheme.padding.extraSmall,
                ),
        ) {
            lines.forEach { line ->
                Text(
                    text = "· $line",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}
