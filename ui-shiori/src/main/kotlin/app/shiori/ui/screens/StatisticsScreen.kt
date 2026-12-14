package app.shiori.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.shiori.ui.ShioriTestTags
import app.shiori.ui.components.ShioriTopBar
import app.shiori.ui.data.StatisticsStore
import app.shiori.ui.model.StatisticsCategorySlice
import app.shiori.ui.model.StatisticsSourceSlice
import app.shiori.ui.model.StatisticsSummary
import app.shiori.ui.components.ContentColumn
import app.shiori.ui.components.ContentColumnSpec
import app.shiori.ui.components.ContentColumnWidth
import app.shiori.ui.components.ProvideContentColumn
import app.shiori.ui.platform.LocalShioriStrings
import app.shiori.ui.platform.ShioriStrings
import tachiyomi.presentation.core.components.ListGroupHeader
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.screens.EmptyScreen
import tachiyomi.presentation.core.screens.LoadingScreen

/**
 * 统计 — T16 screen over `StatisticsStore` (which is `StatisticsRepository.snapshot()` behind a
 * seam). Numbers are rendered exactly as the repository returned them; nothing is recomputed,
 * estimated or hard-coded here.
 *
 * States: loading → ready | empty | failed. The empty state is a real screen (face + hint), not
 * a grid of zeroes, so a fresh library does not look broken.
 */
@Composable
fun StatisticsScreen(
    statisticsStore: StatisticsStore? = null,
    onBack: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val strings = LocalShioriStrings.current
    var state by remember(statisticsStore) { mutableStateOf<StatisticsUiState>(StatisticsUiState.Loading) }

    LaunchedEffect(statisticsStore) {
        state = StatisticsUiState.Loading
        state = try {
            val summary = statisticsStore?.snapshot() ?: StatisticsSummary.EMPTY
            if (summary.isEmpty) StatisticsUiState.Empty else StatisticsUiState.Ready(summary)
        } catch (t: Throwable) {
            StatisticsUiState.Failed(t.message ?: t::class.simpleName ?: "unknown")
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .testTag(ShioriTestTags.STATISTICS_SCREEN),
    ) {
        ProvideContentColumn(ContentColumnSpec(ContentColumnWidth.Lists)) {
            ShioriTopBar(
                title = strings.statisticsTitle,
                onBack = onBack,
            )

            // T41: the scrolling body is the constrained part; the top bar only indents its content.
            ContentColumn {
                Box(modifier = Modifier.fillMaxSize()) {
                    when (val current = state) {
                        StatisticsUiState.Loading -> LoadingScreen(
                            modifier = Modifier.testTag(ShioriTestTags.STATISTICS_LOADING),
                        )

                        StatisticsUiState.Empty -> EmptyScreen(
                            message = strings.statisticsEmpty,
                            help = {
                                Text(
                                    text = strings.statisticsEmptyHint,
                                    modifier = Modifier.padding(top = MaterialTheme.padding.small),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            },
                            modifier = Modifier
                                .fillMaxSize()
                                .testTag(ShioriTestTags.STATISTICS_EMPTY),
                        )

                        is StatisticsUiState.Failed -> EmptyScreen(
                            message = strings.statisticsLoadFailed(current.message),
                            modifier = Modifier
                                .fillMaxSize()
                                .testTag(ShioriTestTags.STATISTICS_ERROR),
                        )

                        is StatisticsUiState.Ready -> StatisticsContent(
                            summary = current.summary,
                            modifier = Modifier
                                .fillMaxSize()
                                .testTag(ShioriTestTags.STATISTICS_CONTENT),
                        )
                    }
                }
            }
        }
    }
}

private sealed interface StatisticsUiState {
    data object Loading : StatisticsUiState
    data object Empty : StatisticsUiState
    data class Ready(val summary: StatisticsSummary) : StatisticsUiState
    data class Failed(val message: String) : StatisticsUiState
}

@Composable
private fun StatisticsContent(
    summary: StatisticsSummary,
    modifier: Modifier = Modifier,
) {
    val strings = LocalShioriStrings.current

    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(bottom = MaterialTheme.padding.large),
    ) {
        ListGroupHeader(text = strings.statisticsLibrary)

        StatisticValueRow(
            label = strings.statisticsTitles,
            value = summary.libraryMangaCount.toString(),
            tag = ShioriTestTags.STATISTICS_TOTAL_MANGA,
        )
        StatisticValueRow(
            label = strings.statisticsChapters,
            value = summary.chapterCount.toString(),
            tag = ShioriTestTags.STATISTICS_TOTAL_CHAPTERS,
        )
        StatisticValueRow(
            label = strings.statisticsReadChapters,
            value = summary.readChapterCount.toString(),
            tag = ShioriTestTags.STATISTICS_READ_CHAPTERS,
        )
        StatisticValueRow(
            label = strings.statisticsUnreadChapters,
            value = summary.unreadChapterCount.toString(),
            tag = ShioriTestTags.STATISTICS_UNREAD_CHAPTERS,
        )
        StatisticValueRow(
            label = strings.statisticsBookmarks,
            value = summary.bookmarkedChapterCount.toString(),
            tag = ShioriTestTags.STATISTICS_BOOKMARKS,
        )
        StatisticValueRow(
            label = strings.statisticsHistory,
            value = summary.historyEntryCount.toString(),
            tag = ShioriTestTags.STATISTICS_HISTORY,
        )
        StatisticValueRow(
            label = strings.statisticsReadDuration,
            value = formatReadDuration(summary.readDurationMillis, strings),
            tag = ShioriTestTags.STATISTICS_READ_DURATION,
        )

        ListGroupHeader(text = strings.statisticsBySource)
        DistributionSection(
            rows = summary.bySource.map {
                DistributionBar(
                    key = it.sourceId,
                    name = it.sourceName ?: strings.statisticsUnknownSource(it.sourceId),
                    count = it.mangaCount,
                    tag = ShioriTestTags.statisticsSourceRow(it.sourceId),
                )
            },
            total = summary.libraryMangaCount,
            emptyText = strings.statisticsNoDistribution,
            emptyTag = ShioriTestTags.STATISTICS_BY_SOURCE_EMPTY,
        )

        ListGroupHeader(text = strings.statisticsByCategory)
        DistributionSection(
            rows = summary.byCategory.map {
                DistributionBar(
                    key = it.categoryId.toString(),
                    name = categoryLabel(it, strings),
                    count = it.mangaCount,
                    tag = ShioriTestTags.statisticsCategoryRow(it.categoryId),
                )
            },
            total = summary.libraryMangaCount,
            emptyText = strings.statisticsNoDistribution,
            emptyTag = ShioriTestTags.STATISTICS_BY_CATEGORY_EMPTY,
        )
    }
}

private data class DistributionBar(
    val key: String,
    val name: String,
    val count: Int,
    val tag: String,
)

@Composable
private fun DistributionSection(
    rows: List<DistributionBar>,
    total: Int,
    emptyText: String,
    emptyTag: String,
) {
    if (rows.isEmpty()) {
        Text(
            text = emptyText,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = MaterialTheme.padding.medium, vertical = MaterialTheme.padding.small)
                .testTag(emptyTag),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
        return
    }

    val sorted = rows.sortedWith(compareByDescending<DistributionBar> { it.count }.thenBy { it.name })
    val max = sorted.maxOf { it.count }.coerceAtLeast(1)
    val denominators = if (total > 0) total else max

    sorted.forEach { row ->
        DistributionRow(
            name = row.name,
            count = row.count,
            fraction = (row.count.toFloat() / denominators.toFloat()).coerceIn(0f, 1f),
            tag = row.tag,
        )
    }
}

@Composable
private fun StatisticValueRow(
    label: String,
    value: String,
    tag: String,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                horizontal = MaterialTheme.padding.medium,
                vertical = MaterialTheme.padding.small,
            )
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.medium),
    ) {
        Text(
            text = label,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyLarge,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun DistributionRow(
    name: String,
    count: Int,
    fraction: Float,
    tag: String,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                horizontal = MaterialTheme.padding.medium,
                vertical = MaterialTheme.padding.small,
            )
            .testTag(tag),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.medium),
        ) {
            Text(
                text = name,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = count.toString(),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction.coerceIn(0.02f, 1f))
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(MaterialTheme.colorScheme.primary),
            )
        }
    }
}

private fun categoryLabel(category: StatisticsCategorySlice, strings: ShioriStrings): String =
    category.categoryName.takeIf { it.isNotBlank() } ?: strings.statisticsUncategorized

/**
 * Human-readable read duration, never the raw millisecond count:
 * `< 1 min` → "不到 1 分钟"; `< 60 min` → "N 分钟"; otherwise "H 小时" / "H 小时 M 分钟".
 */
fun formatReadDuration(
    millis: Long,
    strings: ShioriStrings,
): String {
    if (millis <= 0L) return strings.statisticsDurationNone
    val minutes = millis / 60_000L
    if (minutes < 1L) return strings.statisticsDurationLessThanMinute
    if (minutes < 60L) return strings.statisticsDurationMinutes(minutes)
    val hours = minutes / 60L
    val remainder = minutes % 60L
    return if (remainder == 0L) {
        strings.statisticsDurationHours(hours)
    } else {
        strings.statisticsDurationHoursMinutes(hours, remainder)
    }
}
