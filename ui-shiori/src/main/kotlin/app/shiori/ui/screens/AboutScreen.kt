package app.shiori.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.shiori.ui.ShioriTestTags
import app.shiori.ui.components.ActionButtonItem
import app.shiori.ui.components.ActionButtonRow
import app.shiori.ui.components.ShioriTopBar
import app.shiori.ui.model.ShioriBuildInfo
import app.shiori.ui.components.ContentColumn
import app.shiori.ui.components.ContentColumnSpec
import app.shiori.ui.components.ContentColumnWidth
import app.shiori.ui.platform.LocalShioriHost
import app.shiori.ui.platform.LocalShioriNotifier
import app.shiori.ui.platform.LocalShioriStrings
import app.shiori.ui.components.ProvideContentColumn
import tachiyomi.presentation.core.components.ListGroupHeader
import tachiyomi.presentation.core.components.material.padding

/**
 * 关于 — every user-visible product name here is "Shiori" (never Komikku/Tachiyomi);
 * upstream names only appear as provenance under "组件来源".
 */
@Composable
fun AboutScreen(
    buildInfo: ShioriBuildInfo,
    modifier: Modifier = Modifier,
) {
    val strings = LocalShioriStrings.current
    val host = LocalShioriHost.current
    val notifier = LocalShioriNotifier.current
    val appName = if (buildInfo.appName.isBlank()) strings.appName else buildInfo.appName

    Column(
        modifier = modifier
            .fillMaxSize()
            .testTag(ShioriTestTags.ABOUT_SCREEN),
    ) {
        ProvideContentColumn(ContentColumnSpec(ContentColumnWidth.Lists)) {
            ShioriTopBar(title = strings.about)

            // T41: the scrolling body is the constrained part; the top bar only indents its content.
            ContentColumn {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(bottom = MaterialTheme.padding.large),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(MaterialTheme.padding.large),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.medium),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(64.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(
                                    Brush.linearGradient(
                                        listOf(
                                            MaterialTheme.colorScheme.primary,
                                            MaterialTheme.colorScheme.tertiary,
                                        ),
                                    ),
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = appName.take(1).uppercase(),
                                color = Color.Black,
                                style = MaterialTheme.typography.headlineMedium,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = appName,
                                style = MaterialTheme.typography.headlineSmall,
                            )
                            Text(
                                text = strings.aboutTagline,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }

                    ListGroupHeader(text = strings.buildInfoSection)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = MaterialTheme.padding.medium),
                        verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.extraSmall),
                    ) {
                        AboutInfoLine(label = strings.version, value = buildInfo.version)
                        AboutInfoLine(
                            label = strings.upstreamBase,
                            value = "komikku_img_upscale@${buildInfo.upstreamBaseCommit.take(12)}",
                        )
                        AboutInfoLine(label = strings.dataDirectory, value = buildInfo.dataDirectory)
                    }

                    ListGroupHeader(text = strings.componentProvenance)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = MaterialTheme.padding.medium),
                        verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.extraSmall),
                    ) {
                        Text(
                            text = strings.componentProvenanceBody,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(
                            text = "逐字移植 ${buildInfo.portedFiles.size} 个文件 · 适配移植 ${buildInfo.adaptedFiles.size} 个文件",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        if (buildInfo.portedFiles.isNotEmpty()) {
                            Text(
                                text = buildInfo.portedFiles.joinToString("、"),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                        if (buildInfo.adaptedFiles.isNotEmpty()) {
                            Text(
                                text = "适配：" + buildInfo.adaptedFiles.joinToString("、"),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }

                    Text(
                        text = strings.dataSourceNotice,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(MaterialTheme.padding.medium),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Start,
                    )

                    ActionButtonRow {
                        ActionButtonItem(
                            title = strings.openDataDirectory,
                            icon = Icons.Outlined.FolderOpen,
                        ) { host.openDirectory(buildInfo.dataDirectory) }
                        ActionButtonItem(
                            title = "复制上游基准",
                            icon = Icons.Outlined.ContentCopy,
                        ) {
                            host.copyToClipboard(buildInfo.upstreamBaseCommit)
                            notifier.notify(strings.copiedTitle)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AboutInfoLine(label: String, value: String) {
    Column {
        Text(
            text = label,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.labelMedium,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}
