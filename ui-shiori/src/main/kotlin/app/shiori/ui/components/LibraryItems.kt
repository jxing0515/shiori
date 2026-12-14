package app.shiori.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.DownloadDone
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material3.Badge
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.shiori.ui.ShioriTestTags
import app.shiori.ui.model.MangaSummary
import app.shiori.ui.platform.LocalShioriStrings
import app.shiori.ui.settings.LocalShioriSettings
import app.shiori.ui.settings.ShioriSettings

/**
 * T33/T34 — the item layouts behind the five library display modes, plus the shelf card markers.
 *
 * Upstream has one component per mode (`CommonMangaItem.kt`) and a badge group driven by
 * `LibraryPreferences` (`downloadBadge` / `unreadBadge` / `localBadge` / `languageBadge` /
 * `useLangIcon` / `sourceBadge` / `showContinueReadingButton`). This file rebuilds the same
 * distinctions on top of Shiori's cover facade (ADR-0003: the app-module components cannot be
 * copied verbatim — they take `MangaCover`/domain models and Coil metadata).
 *
 * T34 rule: every marker below is *conditional on a setting and on real data*. No setting renders
 * a placeholder; e.g. a download badge needs `downloadCount > 0`, a language marker needs the
 * source's language, a source icon needs the source entry.
 */

/** Cover ratio for book covers (upstream `MangaCover.Book`). */
private const val BOOK_RATIO = 2f / 3f

/** Cover ratio for the panorama mode (upstream `MangaCover.Panorama`). */
private const val PANORAMA_RATIO = 3f / 2f

/**
 * The eight shelf-card switches from the 显示 tab (T34). Derived from [ShioriSettings] so the
 * panel and the cards cannot disagree about the meaning of a key.
 */
data class LibraryBadgeOptions(
    val showDownloadCount: Boolean = false,
    val showUnreadCount: Boolean = true,
    val showLocal: Boolean = true,
    val showLanguage: Boolean = true,
    val useLanguageIcon: Boolean = true,
    val showSourceIcon: Boolean = true,
    val showContinueReading: Boolean = false,
    val showCategoryLabels: Boolean = true,
) {
    companion object {
        fun from(settings: ShioriSettings): LibraryBadgeOptions = LibraryBadgeOptions(
            showDownloadCount = settings.libraryDownloadBadge,
            showUnreadCount = settings.showUnreadBadges,
            showLocal = settings.libraryLocalBadge,
            showLanguage = settings.libraryLanguageBadge,
            useLanguageIcon = settings.libraryLanguageIcon,
            showSourceIcon = settings.librarySourceBadge,
            showContinueReading = settings.libraryContinueReadingButton,
            showCategoryLabels = settings.libraryCategoryLabels,
        )
    }
}

/**
 * Source-derived card data. The UI reads it from the existing `Catalogue.sources()` seam
 * (`SourceRef.lang` / `name` / `iconUrl`), so language and the source icon are real values — a
 * missing source entry simply renders no language/source marker.
 */
data class LibraryItemSource(
    val language: String? = null,
    val sourceName: String? = null,
    val sourceIconUrl: String? = null,
)

/**
 * 紧凑网格 — title overlaid on the bottom third of the cover (upstream `CoverTextOverlay`),
 * no author line. Reads denser than the comfortable grid.
 */
@Composable
fun LibraryCompactGridItem(
    manga: MangaSummary,
    badges: LibraryBadgeOptions,
    source: LibraryItemSource = LibraryItemSource(),
    compact: Boolean = false,
    onClick: () -> Unit,
    onContinueReading: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .testTag(ShioriTestTags.manga(manga.url))
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick),
    ) {
        ShioriCover(
            manga = manga,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(BOOK_RATIO),
            shape = RoundedCornerShape(8.dp),
        )
        // Upstream's gradient scrim: white title over the bottom of the artwork.
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .fillMaxHeight(0.36f)
                .background(Brush.verticalGradient(0f to Color.Transparent, 1f to Color(0xAA000000))),
        )
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = manga.title,
                modifier = Modifier.testTag(ShioriTestTags.libraryItemTitle(manga.url)),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                color = Color.White,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Medium,
            )
            CategoryLabels(manga = manga, badges = badges, compact = compact, onCover = true)
        }
        CoverBadgesStart(
            manga = manga,
            badges = badges,
            compact = compact,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(6.dp),
        )
        CoverBadgesEnd(
            manga = manga,
            badges = badges,
            source = source,
            compact = compact,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(6.dp),
        )
        ContinueReadingButton(
            manga = manga,
            badges = badges,
            compact = compact,
            onContinueReading = onContinueReading,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(6.dp),
        )
    }
}

/**
 * 封面网格 — the compact layout with the title removed (upstream `showTitle = false`).
 */
@Composable
fun LibraryCoverOnlyGridItem(
    manga: MangaSummary,
    badges: LibraryBadgeOptions,
    source: LibraryItemSource = LibraryItemSource(),
    compact: Boolean = false,
    onClick: () -> Unit,
    onContinueReading: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .testTag(ShioriTestTags.manga(manga.url))
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick),
    ) {
        ShioriCover(
            manga = manga,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(BOOK_RATIO),
            shape = RoundedCornerShape(8.dp),
        )
        if (badges.showCategoryLabels && manga.categories.isNotEmpty()) {
            CategoryLabels(
                manga = manga,
                badges = badges,
                compact = compact,
                onCover = true,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(8.dp),
            )
        }
        CoverBadgesStart(
            manga = manga,
            badges = badges,
            compact = compact,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(6.dp),
        )
        CoverBadgesEnd(
            manga = manga,
            badges = badges,
            source = source,
            compact = compact,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(6.dp),
        )
        ContinueReadingButton(
            manga = manga,
            badges = badges,
            compact = compact,
            onContinueReading = onContinueReading,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(6.dp),
        )
    }
}

/**
 * 松散网格 / 全景松散网格 — cover with the title (and author) below it.
 *
 * [panorama] switches the cover to the 3:2 ratio upstream's `ComfortableGridPanorama` uses
 * (`MangaCover.Panorama`), which is what makes the two modes visibly different.
 *
 * T37: the 全景封面 switch (外观 → 漫画信息) is the global half of the same ratio — when it is on,
 * every comfortable-grid cover renders panorama, whatever the display mode. Consumer, not a dead
 * switch: `LocalShioriSettings.panoramaCovers`.
 */
@Composable
fun LibraryComfortableGridItem(
    manga: MangaSummary,
    badges: LibraryBadgeOptions,
    source: LibraryItemSource = LibraryItemSource(),
    compact: Boolean = false,
    onClick: () -> Unit,
    onContinueReading: (() -> Unit)? = null,
    panorama: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val wideCover = panorama || LocalShioriSettings.current.panoramaCovers
    Column(
        modifier = modifier
            .testTag(ShioriTestTags.manga(manga.url))
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(bottom = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box {
            ShioriCover(
                manga = manga,
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(if (wideCover) PANORAMA_RATIO else BOOK_RATIO),
            )
            CoverBadgesStart(
                manga = manga,
                badges = badges,
                compact = compact,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(6.dp),
            )
            CoverBadgesEnd(
                manga = manga,
                badges = badges,
                source = source,
                compact = compact,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp),
            )
            ContinueReadingButton(
                manga = manga,
                badges = badges,
                compact = compact,
                onContinueReading = onContinueReading,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(6.dp),
            )
        }
        Text(
            text = manga.title,
            modifier = Modifier
                .padding(horizontal = 4.dp)
                .testTag(ShioriTestTags.libraryItemTitle(manga.url)),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.titleSmall,
        )
        Text(
            text = manga.author ?: statusLabel(manga.status),
            modifier = Modifier.padding(horizontal = 4.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
        CategoryLabels(
            manga = manga,
            badges = badges,
            compact = compact,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }
}

/**
 * 列表 — one row per manga with the same markers as the grid cards (upstream `MangaListItem`).
 * The row layout gives the markers more room, so the language falls back to text only on Compact.
 */
@Composable
fun LibraryListRow(
    manga: MangaSummary,
    badges: LibraryBadgeOptions,
    source: LibraryItemSource = LibraryItemSource(),
    compact: Boolean = false,
    onClick: () -> Unit,
    onContinueReading: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .testTag(ShioriTestTags.manga(manga.url))
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ShioriCover(
            manga = manga,
            modifier = Modifier
                .width(52.dp)
                .aspectRatio(BOOK_RATIO),
            shape = RoundedCornerShape(6.dp),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = manga.title,
                modifier = Modifier.testTag(ShioriTestTags.libraryItemTitle(manga.url)),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyLarge,
            )
            if (manga.author != null || manga.chapterCount != null) {
                Text(
                    text = listOfNotNull(
                        manga.author,
                        manga.chapterCount?.let { "$it 话" },
                    ).joinToString(" · "),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            CategoryLabels(manga = manga, badges = badges, compact = compact)
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CoverBadgesStart(manga = manga, badges = badges, compact = compact)
                CoverBadgesEnd(manga = manga, badges = badges, source = source, compact = compact)
            }
        }
        ContinueReadingButton(
            manga = manga,
            badges = badges,
            compact = compact,
            onContinueReading = onContinueReading,
        )
    }
}

// --- badge building blocks ---------------------------------------------------------------

/** Start-side counters: downloaded chapters and unread chapters (numbers only, like upstream). */
@Composable
private fun CoverBadgesStart(
    manga: MangaSummary,
    badges: LibraryBadgeOptions,
    compact: Boolean,
    modifier: Modifier = Modifier,
) {
    val showDownload = badges.showDownloadCount && manga.downloadCount > 0
    val showUnread = badges.showUnreadCount && manga.unreadCount > 0
    if (!showDownload && !showUnread) return
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (showDownload) {
            CountBadge(
                count = manga.downloadCount,
                contentDescription = "已下载 ${manga.downloadCount} 章",
                testTag = ShioriTestTags.libraryDownloadBadge(manga.url),
                showIcon = !compact,
                container = MaterialTheme.colorScheme.tertiary,
                content = MaterialTheme.colorScheme.onTertiary,
            )
        }
        if (showUnread) {
            CountBadge(
                count = manga.unreadCount,
                contentDescription = "未读 ${manga.unreadCount} 章",
                testTag = ShioriTestTags.libraryUnreadBadge(manga.url),
                showIcon = false,
                container = MaterialTheme.colorScheme.primary,
                content = MaterialTheme.colorScheme.onPrimary,
            )
        }
    }
}

/** End-side markers: local, language and the source extension icon. */
@Composable
private fun CoverBadgesEnd(
    manga: MangaSummary,
    badges: LibraryBadgeOptions,
    source: LibraryItemSource,
    compact: Boolean,
    modifier: Modifier = Modifier,
) {
    val language = source.language?.takeIf { it.isNotBlank() }
    val showLocal = badges.showLocal && manga.isLocal
    val showLanguage = badges.showLanguage && language != null
    val showSource = badges.showSourceIcon && !source.sourceName.isNullOrBlank()
    if (!showLocal && !showLanguage && !showSource) return
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showLocal) {
            Text(
                text = if (compact) "本" else "本地",
                modifier = Modifier
                    .testTag(ShioriTestTags.libraryLocalBadge(manga.url))
                    .clip(RoundedCornerShape(50))
                    .background(MaterialTheme.colorScheme.secondary)
                    .padding(horizontal = 6.dp, vertical = 2.dp),
                color = MaterialTheme.colorScheme.onSecondary,
                style = MaterialTheme.typography.labelSmall,
            )
        }
        if (badges.showLanguage && language != null) {
            // Compact falls back to the language code: an icon would not tell the user which
            // language it means, and the covers are already tight at that width.
            if (badges.useLanguageIcon && !compact) {
                Box(
                    modifier = Modifier
                        .testTag(ShioriTestTags.libraryLanguageIcon(manga.url))
                        .size(20.dp)
                        .clip(RoundedCornerShape(50))
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Language,
                        contentDescription = "语言 $language",
                        modifier = Modifier.size(14.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                Text(
                    text = language,
                    modifier = Modifier
                        .testTag(ShioriTestTags.libraryLanguageText(manga.url))
                        .clip(RoundedCornerShape(50))
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                        .padding(horizontal = 5.dp, vertical = 1.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }
        if (showSource) {
            SourceIcon(
                name = source.sourceName.orEmpty(),
                seed = manga.sourceId.hashCode(),
                iconUrl = source.sourceIconUrl,
                testKey = manga.sourceId,
                size = if (compact) 16.dp else 20.dp,
            )
        }
    }
}

/** The §「继续阅读」entry: real only when the manga still has unread chapters (upstream rule). */
@Composable
private fun ContinueReadingButton(
    manga: MangaSummary,
    badges: LibraryBadgeOptions,
    compact: Boolean,
    onContinueReading: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    if (!badges.showContinueReading || manga.unreadCount <= 0 || onContinueReading == null) return
    val buttonSize = if (compact) 24.dp else 32.dp
    FilledIconButton(
        onClick = onContinueReading,
        shape = RoundedCornerShape(8.dp),
        colors = IconButtonDefaults.filledIconButtonColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.92f),
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ),
        modifier = modifier
            .size(buttonSize)
            .testTag(ShioriTestTags.libraryContinueReading(manga.url)),
    ) {
        Icon(
            imageVector = Icons.Filled.PlayArrow,
            contentDescription = "继续阅读",
            modifier = Modifier.size(if (compact) 16.dp else 20.dp),
        )
    }
}

/** Category names on the card; Compact keeps only the first so the row never wraps. */
@Composable
private fun CategoryLabels(
    manga: MangaSummary,
    badges: LibraryBadgeOptions,
    compact: Boolean,
    modifier: Modifier = Modifier,
    onCover: Boolean = false,
) {
    if (!badges.showCategoryLabels || manga.categories.isEmpty()) return
    val shown = if (compact) manga.categories.take(1) else manga.categories.take(2)
    Text(
        text = shown.joinToString(" · "),
        modifier = modifier
            .testTag(ShioriTestTags.libraryCategory(manga.url))
            .clip(RoundedCornerShape(50))
            .background(
                if (onCover) {
                    Color(0x99000000)
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHighest
                },
            )
            .padding(horizontal = 6.dp, vertical = 2.dp),
        color = if (onCover) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        style = MaterialTheme.typography.labelSmall,
    )
}

@Composable
private fun CountBadge(
    count: Int,
    contentDescription: String,
    testTag: String,
    showIcon: Boolean,
    container: Color,
    content: Color,
) {
    Badge(
        modifier = Modifier.testTag(testTag),
        containerColor = container,
        contentColor = content,
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (showIcon) {
                Icon(
                    imageVector = Icons.Outlined.DownloadDone,
                    contentDescription = contentDescription,
                    modifier = Modifier.size(10.dp),
                    tint = content,
                )
            }
            Text("$count")
        }
    }
}

/** Human label for a sort dimension (the panel lists these). */
@Composable
fun librarySortLabel(type: app.shiori.ui.model.LibrarySortType): String {
    val strings = LocalShioriStrings.current
    return when (type) {
        app.shiori.ui.model.LibrarySortType.TITLE -> strings.librarySortTitle
        app.shiori.ui.model.LibrarySortType.LAST_UPDATE -> strings.librarySortLastUpdate
        app.shiori.ui.model.LibrarySortType.DATE_ADDED -> strings.librarySortDateAdded
        app.shiori.ui.model.LibrarySortType.UNREAD_COUNT -> strings.librarySortUnreadCount
        app.shiori.ui.model.LibrarySortType.TOTAL_CHAPTERS -> strings.librarySortTotalChapters
        app.shiori.ui.model.LibrarySortType.TRACKER_SCORE -> strings.librarySortTrackerScore
    }
}

/** Human label for a display mode (the panel's chips). */
@Composable
fun libraryDisplayModeLabel(mode: app.shiori.ui.model.LibraryDisplayMode): String {
    val strings = LocalShioriStrings.current
    return when (mode) {
        app.shiori.ui.model.LibraryDisplayMode.COMPACT_GRID -> strings.libraryModeCompactGrid
        app.shiori.ui.model.LibraryDisplayMode.COMFORTABLE_GRID -> strings.libraryModeComfortableGrid
        app.shiori.ui.model.LibraryDisplayMode.LIST -> strings.libraryModeList
        app.shiori.ui.model.LibraryDisplayMode.COVER_ONLY_GRID -> strings.libraryModeCoverOnlyGrid
        app.shiori.ui.model.LibraryDisplayMode.COMFORTABLE_GRID_PANORAMA ->
            strings.libraryModeComfortableGridPanorama
    }
}
