package app.shiori.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.shiori.ui.ShioriTestTags
import app.shiori.ui.model.HistoryEntry
import app.shiori.ui.model.UpdateEntry
import app.shiori.ui.platform.LocalShioriStrings
import app.shiori.ui.platform.ShioriCoverModel
import tachiyomi.presentation.core.components.Pill
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.util.selectedBackground
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val DATE_TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

/** Date + time, used by history rows (upstream shows "when did I read this"). */
fun formatDateTime(epochMillis: Long): String = if (epochMillis <= 0L) {
    "未知时间"
} else {
    Instant.ofEpochMilli(epochMillis)
        .atZone(ZoneId.systemDefault())
        .format(DATE_TIME_FORMATTER)
}

/** "今天" / "昨天" / "yyyy-MM-dd", used to group the updates list like upstream. */
@Composable
fun dayLabel(epochMillis: Long): String = dayLabelOf(epochMillis, LocalShioriStrings.current)

/** Non-composable variant for grouping outside a @Composable scope (lazy list DSL). */
fun dayLabelOf(epochMillis: Long, strings: app.shiori.ui.platform.ShioriStrings): String {
    if (epochMillis <= 0L) return "未知日期"
    val zone = ZoneId.systemDefault()
    val date = Instant.ofEpochMilli(epochMillis).atZone(zone).toLocalDate()
    val today = Instant.now().atZone(zone).toLocalDate()
    return when (date) {
        today -> strings.today
        today.minusDays(1) -> strings.yesterday
        else -> date.format(DateTimeFormatter.ISO_LOCAL_DATE)
    }
}

/**
 * One history row: cover, manga title, chapter read and when, plus the reading position.
 *
 * Interaction matches upstream's HistoryScreen: tap opens the manga, long press enters
 * multi-select, the trailing button deletes just this entry.
 */
@Composable
fun HistoryRow(
    entry: HistoryEntry,
    selecting: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalShioriStrings.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .testTag(ShioriTestTags.historyRow(entry.id))
            .then(if (selected) Modifier.selectedBackground(isSelected = true) else Modifier)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(
                horizontal = MaterialTheme.padding.medium,
                vertical = MaterialTheme.padding.small,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.medium),
    ) {
        if (selecting) {
            Icon(
                imageVector = if (selected) {
                    Icons.Filled.CheckCircle
                } else {
                    Icons.Outlined.RadioButtonUnchecked
                },
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = if (selected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        }
        ShioriCover(
            model = ShioriCoverModel(
                url = entry.thumbnailUrl,
                seed = entry.coverSeed,
                title = entry.title,
            ),
            modifier = Modifier
                .width(44.dp)
                .aspectRatio(2f / 3f),
            shape = RoundedCornerShape(6.dp),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = entry.title,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                text = "${entry.chapterName} · ${formatDateTime(entry.readAt)}",
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
            if (entry.lastPageRead > 0) {
                Text(
                    text = strings.historyPagePosition((entry.lastPageRead + 1).toInt()),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
        if (!selecting) {
            IconButton(
                onClick = onDelete,
                modifier = Modifier.testTag(ShioriTestTags.historyDelete(entry.id)),
            ) {
                Icon(
                    imageVector = Icons.Outlined.DeleteOutline,
                    contentDescription = strings.deleteThisEntry,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * One updates row: shelf manga with the newest chapter timestamp and its unread counter.
 * Unread uses the same badge component as the library grid, so "which manga moved" is scannable.
 */
@Composable
fun UpdateRow(
    entry: UpdateEntry,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalShioriStrings.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .testTag(ShioriTestTags.updateRow(entry.mangaId))
            .clickable(onClick = onClick)
            .padding(
                horizontal = MaterialTheme.padding.medium,
                vertical = MaterialTheme.padding.small,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.medium),
    ) {
        ShioriCover(
            model = ShioriCoverModel(
                url = entry.thumbnailUrl,
                seed = entry.coverSeed,
                title = entry.title,
            ),
            modifier = Modifier
                .width(44.dp)
                .aspectRatio(2f / 3f),
            shape = RoundedCornerShape(6.dp),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = entry.title,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                text = strings.latestUpdate(formatDate(entry.latestUpload)),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                text = strings.chapterCount(entry.chapterCount),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelSmall,
            )
        }
        if (entry.unreadCount > 0) {
            Pill(
                text = strings.updatesUnread(entry.unreadCount),
                modifier = Modifier.testTag(ShioriTestTags.updateUnread(entry.mangaId)),
                color = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                style = MaterialTheme.typography.labelSmall,
            )
        } else {
            Text(
                text = strings.updatesAllRead,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
}

/** Entry row used by the More shell (settings/categories/statistics/downloads/about). */
@Composable
fun MoreEntryRow(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(
                horizontal = MaterialTheme.padding.medium,
                vertical = MaterialTheme.padding.small,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.medium),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        Icon(
            imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * T35: switch row of the More hub's top group (upstream `SwitchPreferenceWidget`).
 *
 * Same icon + two-line text layout as [MoreEntryRow], with a [Switch] instead of a chevron: the
 * row itself stays clickable so the whole line toggles, like the reference screenshot.
 */
@Composable
fun MoreSwitchRow(
    icon: ImageVector,
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    switchTag: String? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(
                horizontal = MaterialTheme.padding.medium,
                vertical = MaterialTheme.padding.small,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.medium),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = if (switchTag != null) Modifier.testTag(switchTag) else Modifier,
        )
    }
}

/**
 * T35: the More hub's group separator (upstream `HorizontalDivider` with vertical breathing room).
 *
 * The reference screen separates 开关区 / 列表区 / 底部 with a line + spacing; the spacing is what
 * makes the three layers readable, so it is part of this component instead of a caller's choice.
 */
@Composable
fun MoreGroupDivider(modifier: Modifier = Modifier) {
    androidx.compose.material3.HorizontalDivider(
        modifier = modifier.padding(vertical = MaterialTheme.padding.small),
        color = MaterialTheme.colorScheme.outlineVariant,
    )
}
