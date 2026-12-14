package app.shiori.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ManageSearch
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.shiori.ui.ShioriTestTags
import app.shiori.ui.components.ErrorState
import app.shiori.ui.components.ShioriTopBar
import app.shiori.ui.components.SourceNotices
import app.shiori.ui.components.SourceRow
import app.shiori.ui.components.SourceStatusSummary
import app.shiori.ui.data.Catalogue
import app.shiori.ui.data.CatalogueDiagnostics
import app.shiori.ui.data.ExtensionDiagnostics
import app.shiori.ui.model.SourceRef
import app.shiori.ui.components.ContentColumn
import app.shiori.ui.components.ContentColumnSpec
import app.shiori.ui.components.ContentColumnWidth
import app.shiori.ui.components.ProvideContentColumn
import app.shiori.ui.platform.LocalShioriStrings
import tachiyomi.presentation.core.components.ListGroupHeader
import tachiyomi.presentation.core.components.ScrollbarLazyColumn
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.screens.LoadingScreen

/**
 * 浏览 — M1 equivalent of upstream `SourcesScreen`.
 *
 * Kept semantics: the pinned "global search" entry at the top, sources grouped by their
 * extension, tap a source to open its catalogue. Extension install/uninstall UI belongs to the
 * host milestone (T2) and is not shown.
 */
@Composable
fun BrowseScreen(
    catalogue: Catalogue,
    onOpenSource: (SourceRef) -> Unit,
    onGlobalSearch: () -> Unit,
    modifier: Modifier = Modifier,
    /** T30: opens 设置 → 高级 → 扩展诊断 when the status summary has hidden details. */
    onOpenDiagnostics: (() -> Unit)? = null,
) {
    val strings = LocalShioriStrings.current
    var sources by remember(catalogue) { mutableStateOf<List<SourceRef>?>(null) }
    var diagnostics by remember(catalogue) {
        mutableStateOf<ExtensionDiagnostics?>(null)
    }
    var notices by remember(catalogue) { mutableStateOf<List<String>>(emptyList()) }
    var error by remember(catalogue) { mutableStateOf<String?>(null) }
    var reloadKey by remember { mutableIntStateOf(0) }

    LaunchedEffect(catalogue, reloadKey) {
        error = null
        sources = null
        try {
            sources = catalogue.sources()
            // T30: the host path fills a one-line summary; full reasons live on the diagnostics
            // page. Catalogues without diagnostics keep the legacy notices strip.
            diagnostics = (catalogue as? CatalogueDiagnostics)?.diagnostics
            notices = catalogue.notices
        } catch (t: Throwable) {
            error = t.message ?: t::class.simpleName ?: "unknown"
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .testTag(ShioriTestTags.BROWSE_SCREEN),
    ) {
        ProvideContentColumn(ContentColumnSpec(ContentColumnWidth.Lists)) {
            ShioriTopBar(
                title = strings.browse,
                actions = {
                    IconButton(onClick = onGlobalSearch) {
                        Icon(
                            imageVector = Icons.Outlined.Search,
                            contentDescription = strings.globalSearch,
                        )
                    }
                },
            )

            // T41: the scrolling body is the constrained part; the top bar only indents its content.
            ContentColumn {
                val failure = error
                when {
                    failure != null -> ErrorState(
                        message = strings.loadFailed(failure),
                        onRetry = { reloadKey += 1 },
                    )

                    sources == null -> LoadingScreen()
                    else -> {
                        val loaded = sources.orEmpty()
                        val listState = rememberLazyListState()
                        ScrollbarLazyColumn(
                            modifier = Modifier
                                .fillMaxSize()
                                .testTag(ShioriTestTags.BROWSE_SOURCES),
                            state = listState,
                            contentPadding = PaddingValues(vertical = MaterialTheme.padding.small),
                        ) {
                            item(key = "global-search") {
                                GlobalSearchCard(onClick = onGlobalSearch)
                            }
                            val hostDiagnostics = diagnostics
                            when {
                                hostDiagnostics != null -> item(key = "source-status-summary") {
                                    SourceStatusSummary(
                                        summary = hostDiagnostics.summary,
                                        onDetails = onOpenDiagnostics,
                                    )
                                }

                                notices.isNotEmpty() -> item(key = "source-notices") {
                                    SourceNotices(notices = notices)
                                }
                            }
                            item(key = "sources-header") {
                                ListGroupHeader(
                                    text = strings.installedSources,
                                    count = loaded.size,
                                )
                            }
                            loaded.groupBy { it.extension }.forEach { (extension, group) ->
                                item(key = "extension-$extension") {
                                    ListGroupHeader(text = extension, count = group.size)
                                }
                                items(group, key = { it.id }) { source ->
                                    SourceRow(
                                        source = source,
                                        onClick = { onOpenSource(source) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GlobalSearchCard(onClick: () -> Unit) {
    val strings = LocalShioriStrings.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                horizontal = MaterialTheme.padding.medium,
                vertical = MaterialTheme.padding.small,
            )
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(onClick = onClick)
            .padding(MaterialTheme.padding.medium),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.medium),
    ) {
        Box(
            modifier = Modifier.size(40.dp),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Outlined.ManageSearch,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
        }
        Column {
            Text(
                text = strings.globalSearch,
                style = MaterialTheme.typography.titleSmall,
            )
            Text(
                text = strings.globalSearchHint,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}
