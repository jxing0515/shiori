package app.shiori.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.DownloadDone
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material3.Badge
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.shiori.ui.ShioriTestTags
import app.shiori.ui.model.ChapterItem
import app.shiori.ui.model.MangaStatus
import app.shiori.ui.model.MangaSummary
import app.shiori.ui.model.SourceRef
import app.shiori.ui.platform.LocalShioriImages
import app.shiori.ui.platform.ShioriCoverModel
import app.shiori.ui.reader.LocalShioriImageLoader
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import tachiyomi.presentation.core.components.ActionButton
import tachiyomi.presentation.core.components.material.padding
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.absoluteValue

/**
 * Komikku-style top app bar: title + optional back arrow + actions.
 *
 * T41: the bar itself stays full width (a narrower `Surface` would leave a visible seam between
 * `surface` and `background` in the light theme — `theme/ThemeColors.kt`), but its *content* is
 * indented by the gutter of the screen's content column, so the title lines up with the rows below
 * it. The gutter is measured here (`BoxWithConstraints`) instead of derived from the window width,
 * because in the settings two-pane layout the bar's available width is the pane's width, not the
 * window's. At narrow windows the gutter is `0.dp`, so both the padding and the trailing `Spacer`
 * are no-ops and the bar renders exactly as before.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShioriTopBar(
    title: String,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    /** Replaces the default back arrow (T24: the multi-select bar closes with a ✕, like upstream). */
    navigationIcon: (@Composable () -> Unit)? = null,
    titleContent: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val spec = LocalContentColumn.current
    BoxWithConstraints {
        val gutter = ContentColumnMath.gutter(maxWidth, spec)
        TopAppBar(
            modifier = modifier,
            title = {
                Box(Modifier.padding(start = gutter)) {
                    // The tag sits *inside* the gutter so a test can assert where the title text
                    // starts (the bar's own origin never moves).
                    Box(Modifier.testTag(ShioriTestTags.TOP_BAR_TITLE)) {
                        if (titleContent != null) {
                            titleContent()
                        } else {
                            Text(
                                text = title,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.titleLarge,
                            )
                        }
                    }
                }
            },
            navigationIcon = {
                if (navigationIcon != null) {
                    navigationIcon()
                } else if (onBack != null) {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = "返回",
                        )
                    }
                }
            },
            actions = {
                actions()
                // Keeps the actions inside the same column as the title (no-op at 0.dp).
                Spacer(Modifier.width(gutter))
            },
        )
    }
}

/** Cover image: goes through `LocalShioriImages` (M1 placeholder, M2 Coil). */
@Composable
fun ShioriCover(
    manga: MangaSummary,
    modifier: Modifier = Modifier,
    shape: androidx.compose.ui.graphics.Shape = RoundedCornerShape(8.dp),
) {
    ShioriCover(
        model = ShioriCoverModel(
            url = manga.thumbnailUrl,
            seed = manga.coverSeed,
            title = manga.title,
        ),
        modifier = modifier,
        shape = shape,
    )
}

/** Cover for rows that only have a thumbnail URL + seed (history/updates entries). */
@Composable
fun ShioriCover(
    model: ShioriCoverModel,
    modifier: Modifier = Modifier,
    shape: androidx.compose.ui.graphics.Shape = RoundedCornerShape(8.dp),
) {
    LocalShioriImages.current.Cover(
        model = model,
        modifier = modifier.clip(shape),
    )
}

/** One grid cell: cover + title + author, unread badge, library marker. */
@Composable
fun MangaGridItem(
    manga: MangaSummary,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    showUnreadBadge: Boolean = true,
) {
    Column(
        modifier = modifier
            .testTag(ShioriTestTags.manga(manga.url))
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(bottom = MaterialTheme.padding.small),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box {
            ShioriCover(
                manga = manga,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(2f / 3f),
            )
            if (showUnreadBadge && manga.unreadCount > 0) {
                Badge(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .testTag(ShioriTestTags.libraryUnreadBadge(manga.url)),
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ) {
                    Text("${manga.unreadCount}")
                }
            }
        }
        Text(
            text = manga.title,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodyMedium,
        )
        val subtitle = manga.author ?: statusLabel(manga.status)
        Text(
            text = subtitle,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

/** One list row: small cover + title/metadata. Mirrors upstream `LibraryList`/browse list rows. */
@Composable
fun MangaListRow(
    manga: MangaSummary,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    showUnreadBadge: Boolean = true,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .testTag(ShioriTestTags.manga(manga.url))
            .clickable(onClick = onClick)
            .padding(horizontal = MaterialTheme.padding.medium, vertical = MaterialTheme.padding.small),
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.medium),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ShioriCover(
            manga = manga,
            modifier = Modifier
                .width(52.dp)
                .aspectRatio(2f / 3f),
            shape = RoundedCornerShape(6.dp),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = manga.title,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                text = listOfNotNull(
                    manga.author,
                    statusLabel(manga.status),
                    manga.chapterCount?.let { "$it 话" },
                ).joinToString(" · "),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (showUnreadBadge && manga.unreadCount > 0) {
            Badge(
                modifier = Modifier.testTag(ShioriTestTags.libraryUnreadBadge(manga.url)),
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ) {
                Text("${manga.unreadCount}")
            }
        }
    }
}

/** Browse list row for one installed source (upstream: `BaseSourceItem`). */
@Composable
fun SourceRow(
    source: SourceRef,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .testTag(ShioriTestTags.source(source.id))
            .clickable(onClick = onClick)
            .padding(horizontal = MaterialTheme.padding.medium, vertical = MaterialTheme.padding.small),
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.medium),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SourceIcon(
            name = source.name,
            seed = source.id.hashCode(),
            iconUrl = source.iconUrl,
            testKey = source.id,
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = source.name,
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                text = "${source.extension} · ${source.langLabel}",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Text(
            text = source.langLabel,
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .padding(horizontal = 8.dp, vertical = 2.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.labelMedium,
        )
        Icon(
            imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
internal fun SourceIcon(
    name: String,
    seed: Int,
    /** T29: host-extracted icon (`file:` URI). Null / load failure keeps the text tile. */
    iconUrl: String? = null,
    /** Test key for the semantic tags ([ShioriTestTags.sourceIconImage] / `sourceIconFallback`). */
    testKey: String? = null,
    /** T34: shelf cards use a smaller tile than the browse rows' 40dp. */
    size: androidx.compose.ui.unit.Dp = 40.dp,
) {
    val hue = (seed.absoluteValue % 360).toFloat()
    val loader = LocalShioriImageLoader.current
    val url = iconUrl?.takeIf { it.isNotBlank() }
    var failed by remember(url) { mutableStateOf(false) }
    val showImage = url != null && loader != null && !failed
    val context = LocalPlatformContext.current
    val request = remember(url, context) {
        url?.let {
            ImageRequest.Builder(context)
                .data(it)
                .memoryCachePolicy(CachePolicy.ENABLED)
                .diskCachePolicy(CachePolicy.ENABLED)
                .build()
        }
    }
    Box(
        modifier = Modifier
            .size(size)
            .clip(RoundedCornerShape(10.dp))
            .background(
                Brush.linearGradient(
                    listOf(
                        Color.hsl(hue, 0.35f, 0.62f),
                        Color.hsl((hue + 40f) % 360f, 0.35f, 0.42f),
                    ),
                ),
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (showImage && request != null && loader != null) {
            AsyncImage(
                model = request,
                imageLoader = loader,
                contentDescription = "图标：$name",
                modifier = Modifier
                    .fillMaxSize()
                    .testTag(testKey?.let { ShioriTestTags.sourceIconImage(it) } ?: "source-icon-image"),
                contentScale = ContentScale.Crop,
                onError = { failed = true },
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag(testKey?.let { ShioriTestTags.sourceIconFallback(it) } ?: "source-icon-fallback"),
                contentAlignment = Alignment.Center,
            ) {
                if (name.isBlank()) {
                    Icon(Icons.Outlined.Public, contentDescription = null, tint = Color.White)
                } else {
                    Text(
                        text = name.take(1).uppercase(),
                        color = Color.White,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
    }
}

/** Chapter row: read state, name, scanlator/date, page count (upstream: `MangaChapterListItem`). */
/**
 * One chapter row.
 *
 * [downloaded] marks an offline-available chapter (T17: "已下载的章节在列表里要能看出来"), and
 * [onDownload] adds the per-chapter download action. Both default to the T5 behaviour so existing
 * previews/tests keep working.
 *
 * T24 adds multi-select: [selecting] renders the checkbox, [selected] reflects it, and
 * [onLongClick] is how upstream enters action mode (`MangaChapterListItem` long press). While
 * selecting, a tap toggles the row instead of opening the chapter — the caller decides that by
 * passing the right [onClick].
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ChapterRow(
    chapter: ChapterItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    downloaded: Boolean = false,
    onDownload: (() -> Unit)? = null,
    selecting: Boolean = false,
    selected: Boolean = false,
    onLongClick: (() -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .testTag(ShioriTestTags.chapter(chapter.url))
            .then(
                if (selected) {
                    // A light tint instead of a solid container colour: the selected row must stay
                    // readable (the secondary text is onSurfaceVariant).
                    Modifier.background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f))
                } else {
                    Modifier
                },
            )
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = MaterialTheme.padding.medium, vertical = MaterialTheme.padding.small),
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selecting) {
            Checkbox(
                checked = selected,
                onCheckedChange = null,
                modifier = Modifier.testTag(ShioriTestTags.chapterSelect(chapter.url)),
            )
        }
        Icon(
            imageVector = if (chapter.read) Icons.Outlined.CheckCircle else Icons.Outlined.RadioButtonUnchecked,
            contentDescription = if (chapter.read) "已读" else "未读",
            modifier = Modifier
                .size(18.dp)
                .testTag(ShioriTestTags.chapterState(chapter.url)),
            tint = if (chapter.read) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = chapter.name,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = listOfNotNull(
                    chapter.scanlator,
                    formatDate(chapter.uploadedAt),
                ).joinToString(" · "),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Text(
            text = if (chapter.lastPageRead > 0) {
                "${chapter.pageCount} 页 · 读到第 ${chapter.lastPageRead + 1} 页"
            } else {
                "${chapter.pageCount} 页"
            },
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.labelSmall,
        )
        if (downloaded) {
            Icon(
                imageVector = Icons.Outlined.DownloadDone,
                contentDescription = "已下载",
                modifier = Modifier
                    .size(16.dp)
                    .testTag(ShioriTestTags.chapterDownloaded(chapter.url)),
                tint = MaterialTheme.colorScheme.primary,
            )
        }
        if (onDownload != null) {
            IconButton(
                onClick = onDownload,
                modifier = Modifier.testTag(ShioriTestTags.chapterDownload(chapter.url)),
            ) {
                Icon(
                    imageVector = if (downloaded) Icons.Outlined.DownloadDone else Icons.Outlined.Download,
                    contentDescription = if (downloaded) "已下载" else "下载这一章",
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

/**
 * T30: the browse screen's source status in one line — "29 个源可用 · 1 个扩展不可用" — plus a
 * "查看详情" action that opens 设置 → 高级 → 扩展诊断.
 *
 * Load-failure exception text, the skipped duplicate file names and the extension directory are
 * diagnostics, not browse content: they live on the diagnostics page.
 */
@Composable
fun SourceStatusSummary(
    summary: String,
    onDetails: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .testTag(ShioriTestTags.SOURCE_STATUS_SUMMARY)
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.secondaryContainer)
            .padding(horizontal = MaterialTheme.padding.medium, vertical = MaterialTheme.padding.extraSmall),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
    ) {
        Text(
            text = summary,
            modifier = Modifier.weight(1f),
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            style = MaterialTheme.typography.bodySmall,
        )
        if (onDetails != null) {
            TextButton(
                onClick = onDetails,
                modifier = Modifier.testTag(ShioriTestTags.SOURCE_STATUS_DETAILS),
            ) {
                Text(
                    text = "查看详情",
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
    }
}

/**
 * Source status strip for catalogues that expose plain [app.shiori.ui.data.Catalogue.notices]
 * instead of [app.shiori.ui.data.CatalogueDiagnostics] (demo / test catalogues). The extension
 * host path uses [SourceStatusSummary] since T30.
 */
@Composable
fun SourceNotices(notices: List<String>, modifier: Modifier = Modifier) {
    if (notices.isEmpty()) return
    Column(
        modifier = modifier
            .testTag(ShioriTestTags.SOURCE_NOTICES)
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.secondaryContainer)
            .padding(horizontal = MaterialTheme.padding.medium, vertical = MaterialTheme.padding.small),
        verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.extraSmall),
    ) {
        notices.forEach { notice ->
            Text(
                text = notice,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

/** Horizontal divider with breathing room, used between browse sections. */
@Composable
fun SectionSpacer(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(MaterialTheme.padding.small),
    )
}

fun statusLabel(status: MangaStatus): String = when (status) {
    MangaStatus.UNKNOWN -> "未知"
    MangaStatus.ONGOING -> "连载中"
    MangaStatus.COMPLETED -> "已完结"
    MangaStatus.LICENSED -> "已授权"
    MangaStatus.PUBLISHING_FINISHED -> "连载结束"
    MangaStatus.CANCELLED -> "已取消"
    MangaStatus.ON_HIATUS -> "休載"
}

private val DATE_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")

fun formatDate(epochMillis: Long): String = if (epochMillis <= 0L) {
    "未知日期"
} else {
    Instant.ofEpochMilli(epochMillis)
        .atZone(ZoneId.systemDefault())
        .toLocalDate()
        .format(DATE_FORMATTER)
}

/** Row of equal-width [ActionButton]s, matching upstream's bottom action strip. */
@Composable
fun ActionButtonRow(
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(
                horizontal = MaterialTheme.padding.medium,
                vertical = MaterialTheme.padding.small,
            ),
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
        content = content,
    )
}

@Composable
fun RowScope.ActionButtonItem(
    title: String,
    icon: ImageVector,
    onClick: () -> Unit,
) {
    ActionButton(
        modifier = Modifier.weight(1f),
        title = title,
        icon = icon,
        onClick = onClick,
    )
}
