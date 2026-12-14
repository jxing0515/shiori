package app.shiori.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DoneAll
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.RemoveDone
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.shiori.ui.ShioriTestTags
import app.shiori.ui.components.ChapterRow
import app.shiori.ui.components.ErrorState
import app.shiori.ui.components.ShioriCover
import app.shiori.ui.components.ShioriTopBar
import app.shiori.ui.components.statusLabel
import app.shiori.ui.data.Catalogue
import app.shiori.ui.data.Downloads
import app.shiori.ui.data.LibraryStore
import app.shiori.ui.data.MangaDetailStore
import app.shiori.ui.model.ChapterItem
import app.shiori.ui.model.ChapterView
import app.shiori.ui.model.MangaDetails
import app.shiori.ui.model.MangaSummary
import app.shiori.ui.model.applyChapterView
import app.shiori.ui.model.unreadCount
import app.shiori.ui.model.withEdit
import app.shiori.ui.components.ContentColumn
import app.shiori.ui.components.ContentColumnSpec
import app.shiori.ui.components.ContentColumnWidth
import app.shiori.ui.platform.LocalShioriHost
import app.shiori.ui.platform.LocalShioriNotifier
import app.shiori.ui.platform.LocalShioriStrings
import app.shiori.ui.components.ProvideContentColumn
import app.shiori.ui.screens.manga.ChapterViewBar
import app.shiori.ui.screens.manga.MangaDeleteDialog
import app.shiori.ui.screens.manga.MangaEditDialog
import app.shiori.ui.screens.manga.MangaTrackingRow
import app.shiori.ui.screens.manga.TrackingNotConnectedDialog
import app.shiori.ui.settings.LocalShioriSettings
import kotlinx.coroutines.launch
import tachiyomi.presentation.core.components.ActionButton
import tachiyomi.presentation.core.components.CollapsibleBox
import tachiyomi.presentation.core.components.ListGroupHeader
import tachiyomi.presentation.core.components.Pill
import tachiyomi.presentation.core.components.ScrollbarLazyColumn
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.screens.LoadingScreen

/**
 * 漫画详情 — the Shiori equivalent of upstream `MangaScreen` (+ `MangaToolbar`,
 * `MangaBottomActionMenu`, `ChapterSettingsDialog`, `EditMangaDialog`, `ClearMangaDialog`).
 *
 * Kept semantics: back arrow, cover + metadata header, collapsible description, the three
 * primary actions (start/continue reading, jump to chapter list, add/remove from library),
 * chapter list with read state, and the action surface added in T24:
 *
 *  - **edit** of title/author/artist/cover/description/tags/status, stored as a user override and
 *    never written over the source's own values (`MangaEdit`, saved through [MangaDetailStore]);
 *  - **remove from library** with explicit "also delete chapters" / "also delete downloads"
 *    choices (upstream `ClearMangaDialog`);
 *  - **share** = copy the manga link (upstream `shareManga`, desktop has no SEND intent);
 *  - a **tracking entry** that honestly states the services are not integrated (no fake login);
 *  - **chapter sorting / read filtering** that really reorders/filters the list and the
 *    "continue reading" target, persisted per manga;
 *  - **multi-select** (long press) with batch mark-read / mark-unread / download.
 *
 * The upstream files are all app-module Android/Voyager code (`AndroidView` + ViewBinding,
 * `LocalNavigator`, `Injekt`, moko resources, `AppBar`), so this screen is a screen-layer rebuild
 * per ADR-0003 §5; see `ui-komikku/PORT_MANIFEST.md` §四 for the per-file reasons.
 */
@Composable
fun MangaScreen(
    catalogue: Catalogue,
    libraryStore: LibraryStore,
    sourceId: String,
    mangaUrl: String,
    onBack: () -> Unit,
    onOpenChapter: (MangaDetails, ChapterItem) -> Unit,
    modifier: Modifier = Modifier,
    downloads: Downloads = Downloads.Unavailable,
    onOpenDownloads: () -> Unit = {},
    /** T24: edit / delete / batch-read write side. Default = no-op (previews). */
    detailStore: MangaDetailStore = MangaDetailStore.NoOp,
) {
    val strings = LocalShioriStrings.current
    val notifier = LocalShioriNotifier.current
    val host = LocalShioriHost.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    var details by remember(sourceId, mangaUrl) { mutableStateOf<MangaDetails?>(null) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var reloadKey by remember { mutableIntStateOf(0) }
    var menuOpen by remember { mutableStateOf(false) }
    var editOpen by remember { mutableStateOf(false) }
    var deleteOpen by remember { mutableStateOf(false) }
    var trackingOpen by remember { mutableStateOf(false) }
    var downloadedUrls by remember(sourceId, mangaUrl) { mutableStateOf<Set<String>>(emptySet()) }

    // T24: the chapter view the user picked. `null` until the details (and with them the persisted
    // flags) arrive, so the list never briefly renders in the wrong order.
    var chapterView by remember(sourceId, mangaUrl) { mutableStateOf<ChapterView?>(null) }

    // T24: multi-select. URLs, because that is the only chapter identity the UI seam carries.
    var selecting by remember(sourceId, mangaUrl) { mutableStateOf(false) }
    val selected = remember(sourceId, mangaUrl) { mutableStateListOf<String>() }

    val libraryEntries by libraryStore.entries.collectAsState()
    val inLibrary = libraryEntries.any { it.sourceId == sourceId && it.url == mangaUrl }

    LaunchedEffect(catalogue, sourceId, mangaUrl, reloadKey) {
        loading = true
        error = null
        try {
            val loaded = catalogue.details(sourceId, mangaUrl)
            details = loaded
            chapterView = loaded.chapterView
        } catch (t: Throwable) {
            error = t.message ?: t::class.simpleName ?: "unknown"
        } finally {
            loading = false
        }
    }

    // Offline marker (T17): which chapters of this manga are fully downloaded. Refreshed after
    // enqueue/remove as well, so the icon flips without leaving the screen.
    LaunchedEffect(details, downloads) {
        if (details != null) {
            downloadedUrls = runCatching {
                downloads.downloadedChapterUrls(sourceId, mangaUrl)
            }.getOrDefault(emptySet())
        }
    }

    val loaded = details
    val manga = loaded?.manga

    // T24: the list the user actually sees — sorted and filtered for real, and the source of the
    // "continue reading" target and of the batch "select all".
    val view = chapterView ?: loaded?.chapterView ?: ChapterView()
    val visibleChapters = remember(loaded?.chapters, view) {
        loaded?.chapters.orEmpty().applyChapterView(view)
    }
    val unreadChapters = loaded?.chapters.orEmpty().unreadCount

    fun exitSelection() {
        selecting = false
        selected.clear()
    }

    fun toggleSelection(chapter: ChapterItem) {
        if (chapter.url in selected) selected.remove(chapter.url) else selected.add(chapter.url)
    }

    fun setChaptersRead(read: Boolean) {
        val urls = selected.toList()
        if (urls.isEmpty()) {
            notifier.notify(strings.batchNothingSelected)
            return
        }
        scope.launch {
            val changed = try {
                detailStore.setChaptersRead(sourceId, mangaUrl, urls, read)
            } catch (t: Throwable) {
                notifier.notify(strings.batchMarkFailed(t.message ?: t::class.simpleName ?: "unknown"))
                return@launch
            }
            if (changed <= 0) {
                // The seam refused (no data layer / no matching rows). Report the truth instead of
                // repainting the rows as if the database had changed.
                notifier.notify(strings.detailStoreUnavailable)
                return@launch
            }
            details = details?.let { current ->
                current.copy(chapters = current.chapters.map { if (it.url in urls) it.copy(read = read) else it })
            }
            notifier.notify(if (read) strings.batchMarkedRead(changed) else strings.batchMarkedUnread(changed))
            exitSelection()
        }
    }

    fun downloadSelected(current: MangaDetails) {
        val urls = selected.toSet()
        val chapters = current.chapters.filter { it.url in urls }
        if (chapters.isEmpty()) {
            notifier.notify(strings.batchNothingSelected)
            return
        }
        scope.launch {
            var queued = 0
            var failed = 0
            chapters.forEach { chapter ->
                runCatching { downloads.enqueueChapter(current, chapter) }
                    .onSuccess { if (it) queued++ }
                    .onFailure { failure ->
                        failed++
                        notifier.notify(
                            strings.downloadActionFailed(
                                failure.message ?: failure::class.simpleName ?: "unknown",
                            ),
                        )
                    }
            }
            if (failed == 0) {
                notifier.notify(
                    if (queued > 0) strings.batchDownloadQueued(queued) else strings.batchDownloadNothing,
                )
            }
            downloadedUrls = runCatching {
                downloads.downloadedChapterUrls(sourceId, mangaUrl)
            }.getOrDefault(downloadedUrls)
            exitSelection()
        }
    }

    // T41: 840dp content column for the whole page (header, actions, chapter rows). The dialogs
    // below stay outside the provider: they are cards over the window, not page content.
    ProvideContentColumn(ContentColumnSpec(ContentColumnWidth.Lists)) {
        Column(
            modifier = modifier
                .fillMaxSize()
                .testTag(ShioriTestTags.MANGA_SCREEN),
        ) {
            if (selecting) {
                ShioriTopBar(
                    title = strings.batchSelectedCount(selected.size),
                    modifier = Modifier.testTag(ShioriTestTags.CHAPTER_SELECTION_TOOLBAR),
                    navigationIcon = {
                        IconButton(
                            onClick = { exitSelection() },
                            modifier = Modifier.testTag(ShioriTestTags.CHAPTER_EXIT_SELECTION),
                        ) {
                            Icon(Icons.Outlined.Close, contentDescription = strings.batchExitSelection)
                        }
                    },
                    titleContent = {
                        Text(
                            text = strings.batchSelectedCount(selected.size),
                            modifier = Modifier.testTag(ShioriTestTags.CHAPTER_SELECTION_COUNT),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleLarge,
                        )
                    },
                    actions = {
                        IconButton(
                            onClick = {
                                visibleChapters.forEach { chapter ->
                                    if (chapter.url !in selected) selected.add(chapter.url)
                                }
                            },
                            modifier = Modifier.testTag(ShioriTestTags.CHAPTER_SELECT_ALL),
                        ) {
                            Icon(Icons.Outlined.SelectAll, contentDescription = strings.batchSelectAll)
                        }
                        IconButton(
                            onClick = { setChaptersRead(true) },
                            modifier = Modifier.testTag(ShioriTestTags.CHAPTER_BATCH_READ),
                        ) {
                            Icon(Icons.Outlined.DoneAll, contentDescription = strings.batchMarkRead)
                        }
                        IconButton(
                            onClick = { setChaptersRead(false) },
                            modifier = Modifier.testTag(ShioriTestTags.CHAPTER_BATCH_UNREAD),
                        ) {
                            Icon(Icons.Outlined.RemoveDone, contentDescription = strings.batchMarkUnread)
                        }
                        if (loaded != null) {
                            IconButton(
                                onClick = { downloadSelected(loaded) },
                                modifier = Modifier.testTag(ShioriTestTags.CHAPTER_BATCH_DOWNLOAD),
                            ) {
                                Icon(Icons.Outlined.Download, contentDescription = strings.batchDownload)
                            }
                        }
                    },
                )
            } else {
                ShioriTopBar(
                    title = manga?.title ?: "漫画详情",
                    onBack = onBack,
                    actions = {
                        if (manga != null) {
                            IconButton(
                                onClick = {
                                    scope.launch {
                                        val added = libraryStore.toggle(manga)
                                        notifier.notify(
                                            if (added) strings.addedToLibrary else strings.removedFromLibrary,
                                        )
                                    }
                                },
                                modifier = Modifier.testTag(ShioriTestTags.BOOKMARK_TOGGLE),
                            ) {
                                Icon(
                                    imageVector = if (inLibrary) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
                                    contentDescription = if (inLibrary) strings.inLibrary else strings.addToLibrary,
                                    tint = if (inLibrary) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                )
                            }
                            IconButton(
                                onClick = { menuOpen = true },
                                modifier = Modifier.testTag(ShioriTestTags.MANGA_MENU),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.MoreVert,
                                    contentDescription = strings.mangaMenu,
                                )
                            }
                            DropdownMenu(
                                expanded = menuOpen,
                                onDismissRequest = { menuOpen = false },
                            ) {
                                DropdownMenuItem(
                                    text = { Text(strings.editInfo) },
                                    leadingIcon = { Icon(Icons.Outlined.Edit, contentDescription = null) },
                                    onClick = {
                                        menuOpen = false
                                        editOpen = true
                                    },
                                    modifier = Modifier.testTag(ShioriTestTags.MANGA_MENU_EDIT),
                                )
                                DropdownMenuItem(
                                    text = { Text(strings.shareLink) },
                                    leadingIcon = { Icon(Icons.Outlined.OpenInNew, contentDescription = null) },
                                    onClick = {
                                        menuOpen = false
                                        if (manga.url.startsWith("http")) {
                                            host.copyToClipboard(manga.url)
                                            notifier.notify(strings.copiedLink)
                                        } else {
                                            notifier.notify(strings.demoUrlUnavailable)
                                        }
                                    },
                                    modifier = Modifier.testTag(ShioriTestTags.MANGA_MENU_SHARE),
                                )
                                DropdownMenuItem(
                                    text = { Text(strings.copyTitle) },
                                    leadingIcon = { Icon(Icons.Outlined.ContentCopy, contentDescription = null) },
                                    onClick = {
                                        menuOpen = false
                                        host.copyToClipboard(manga.title)
                                        notifier.notify(strings.copiedTitle)
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(strings.trackingSetUp) },
                                    leadingIcon = { Icon(Icons.Outlined.MoreVert, contentDescription = null) },
                                    onClick = {
                                        menuOpen = false
                                        trackingOpen = true
                                    },
                                    modifier = Modifier.testTag(ShioriTestTags.MANGA_MENU_TRACKING),
                                )
                                DropdownMenuItem(
                                    text = { Text(strings.openInSource) },
                                    leadingIcon = { Icon(Icons.Outlined.OpenInNew, contentDescription = null) },
                                    onClick = {
                                        menuOpen = false
                                        if (manga.url.startsWith("http")) {
                                            host.openUri(manga.url)
                                        } else {
                                            notifier.notify(strings.demoUrlUnavailable)
                                        }
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(strings.downloadOpenQueue) },
                                    leadingIcon = { Icon(Icons.Outlined.Download, contentDescription = null) },
                                    onClick = {
                                        menuOpen = false
                                        onOpenDownloads()
                                    },
                                    modifier = Modifier.testTag(ShioriTestTags.MANGA_MENU_DOWNLOADS),
                                )
                                if (inLibrary) {
                                    DropdownMenuItem(
                                        text = { Text(strings.removeFromLibrary) },
                                        onClick = {
                                            menuOpen = false
                                            deleteOpen = true
                                        },
                                        modifier = Modifier.testTag(ShioriTestTags.MANGA_MENU_REMOVE),
                                    )
                                }
                            }
                        }
                    },
                )
            }

            val failure = error
            when {
                failure != null && loaded == null -> ErrorState(
                    message = strings.loadFailed(failure),
                    onRetry = { reloadKey += 1 },
                )

                loaded == null || manga == null -> if (loading) LoadingScreen()

                else -> {
                    val hasDescription = !manga.description.isNullOrBlank()
                    // Lazily built items before the chapter header: header, [description], actions bar.
                    val chapterHeaderIndex = 2 + if (hasDescription) 1 else 0

                    // T41: the chapter list is the constrained part (840dp).
                    ContentColumn {
                        ScrollbarLazyColumn(
                            modifier = Modifier
                                .fillMaxSize()
                                .testTag(ShioriTestTags.MANGA_CONTENT),
                            state = listState,
                            contentPadding = PaddingValues(bottom = MaterialTheme.padding.large),
                        ) {
                            item(key = "header") {
                                MangaHeader(
                                    manga = manga,
                                    details = loaded,
                                    inLibrary = inLibrary,
                                )
                            }

                            if (hasDescription) {
                                item(key = "description") {
                                    CollapsibleBox(heading = strings.description) {
                                        Text(
                                            text = manga.description.orEmpty(),
                                            modifier = Modifier.padding(
                                                horizontal = MaterialTheme.padding.large,
                                                vertical = MaterialTheme.padding.small,
                                            ),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }

                            item(key = "actions") {
                                Column {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(
                                                horizontal = MaterialTheme.padding.medium,
                                                vertical = MaterialTheme.padding.small,
                                            ),
                                        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
                                    ) {
                                        ActionButton(
                                            modifier = Modifier.weight(1f),
                                            title = if (loaded.lastReadChapterUrl != null) {
                                                strings.continueReading
                                            } else {
                                                strings.startReading
                                            },
                                            icon = Icons.Outlined.MenuBook,
                                            onClick = {
                                                val next = visibleChapters.firstOrNull { it.lastPageRead > 0 && !it.read }
                                                    ?: visibleChapters.lastOrNull { !it.read }
                                                    ?: visibleChapters.firstOrNull()
                                                if (next != null) {
                                                    onOpenChapter(loaded, next)
                                                } else {
                                                    notifier.notify(strings.comingSoon(strings.startReading))
                                                }
                                            },
                                        )
                                        ActionButton(
                                            modifier = Modifier.weight(1f),
                                            title = strings.chapterList,
                                            icon = Icons.AutoMirrored.Outlined.List,
                                            onClick = {
                                                scope.launch {
                                                    listState.animateScrollToItem(chapterHeaderIndex)
                                                }
                                            },
                                        )
                                        ActionButton(
                                            modifier = Modifier.weight(1f),
                                            title = if (inLibrary) strings.inLibrary else strings.addToLibrary,
                                            icon = if (inLibrary) Icons.Filled.Bookmark else Icons.Outlined.BookmarkBorder,
                                            onClick = {
                                                scope.launch {
                                                    val added = libraryStore.toggle(manga)
                                                    notifier.notify(
                                                        if (added) strings.addedToLibrary else strings.removedFromLibrary,
                                                    )
                                                }
                                            },
                                        )
                                    }
                                    MangaTrackingRow(onSetUp = { trackingOpen = true })
                                }
                            }

                            item(key = "chapter-header") {
                                Column {
                                    ListGroupHeader(
                                        text = strings.chapterHeaderCount(loaded.chapters.size, visibleChapters.size),
                                        modifier = Modifier.testTag(ShioriTestTags.CHAPTER_HEADER),
                                    )
                                    ChapterViewBar(
                                        view = view,
                                        total = loaded.chapters.size,
                                        visible = visibleChapters.size,
                                        unread = unreadChapters,
                                        onViewChange = { updated ->
                                            chapterView = updated
                                            scope.launch {
                                                runCatching {
                                                    detailStore.saveChapterView(sourceId, mangaUrl, updated)
                                                }
                                            }
                                        },
                                    )
                                }
                            }

                            items(visibleChapters, key = { "chapter-${it.url}" }) { chapter ->
                                ChapterRow(
                                    chapter = chapter,
                                    onClick = {
                                        if (selecting) {
                                            toggleSelection(chapter)
                                        } else {
                                            onOpenChapter(loaded, chapter)
                                        }
                                    },
                                    selecting = selecting,
                                    selected = chapter.url in selected,
                                    onLongClick = {
                                        if (!selecting) {
                                            selecting = true
                                            selected.clear()
                                            selected.add(chapter.url)
                                        } else {
                                            toggleSelection(chapter)
                                        }
                                    },
                                    downloaded = chapter.url in downloadedUrls,
                                    onDownload = {
                                        scope.launch {
                                            val queued = runCatching {
                                                downloads.enqueueChapter(loaded, chapter)
                                            }.getOrElse { downloadFailure ->
                                                notifier.notify(
                                                    strings.downloadActionFailed(
                                                        downloadFailure.message
                                                            ?: downloadFailure::class.simpleName
                                                            ?: "unknown",
                                                    ),
                                                )
                                                return@launch
                                            }
                                            notifier.notify(
                                                if (queued) strings.downloadEnqueueSuccess else strings.downloadAlreadyDownloaded,
                                            )
                                            // The queue lives behind the seam; this only refreshes the marker.
                                            downloadedUrls = runCatching {
                                                downloads.downloadedChapterUrls(sourceId, mangaUrl)
                                            }.getOrDefault(downloadedUrls)
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (editOpen && loaded != null) {
        MangaEditDialog(
            effective = loaded.manga,
            source = loaded.sourceManga,
            current = loaded.edit,
            onDismiss = { editOpen = false },
            onSave = { edit ->
                editOpen = false
                scope.launch {
                    val saved = runCatching {
                        if (edit.isEmpty) {
                            detailStore.clearEdit(sourceId, mangaUrl)
                        } else {
                            detailStore.saveEdit(sourceId, mangaUrl, edit)
                        }
                    }.isSuccess
                    if (!saved) {
                        notifier.notify(strings.detailStoreUnavailable)
                        return@launch
                    }
                    // Apply locally: the source data (`sourceManga`) is untouched and the screen
                    // does not need to hit the source again just to repaint its own header.
                    details = loaded.copy(
                        edit = edit,
                        manga = loaded.sourceManga.withEdit(edit).copy(
                            chapterCount = loaded.manga.chapterCount,
                            unreadCount = loaded.manga.unreadCount,
                        ),
                    )
                    notifier.notify(if (edit.isEmpty) strings.editResetDone else strings.editSaved)
                }
            },
        )
    }

    if (deleteOpen && loaded != null) {
        MangaDeleteDialog(
            title = loaded.manga.title,
            chapterCount = loaded.chapters.size,
            downloadedCount = downloadedUrls.size,
            onDismiss = { deleteOpen = false },
            onConfirm = { removal ->
                deleteOpen = false
                scope.launch {
                    runCatching { detailStore.removeMangaData(sourceId, mangaUrl, removal) }
                    // The shelf removal itself always goes through LibraryStore, so the shelf flow
                    // refreshes even when the detail seam is the no-op implementation.
                    libraryStore.remove(sourceId, mangaUrl)
                    notifier.notify(strings.removedFromLibrary)
                    onBack()
                }
            },
        )
    }

    if (trackingOpen) {
        TrackingNotConnectedDialog(onDismiss = { trackingOpen = false })
    }
}

@Composable
private fun MangaHeader(
    manga: MangaSummary,
    details: MangaDetails,
    inLibrary: Boolean,
) {
    // T37: 全景封面 (外观 → 漫画信息). On, the cover leaves the 120dp book column and becomes a
    // full-width 3:2 band above the metadata — the desktop equivalent of upstream's
    // `MangaInfoHeader` panorama branch (upstream keys it off the loaded cover ratio; the desktop
    // cover facade does not expose the bitmap ratio, so the switch decides the frame and the image
    // is cropped into it). Off, the T24 layout is unchanged.
    val panorama = LocalShioriSettings.current.panoramaCovers
    if (panorama) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag(ShioriTestTags.MANGA_HEADER_PANORAMA)
                .padding(MaterialTheme.padding.medium),
            verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.medium),
        ) {
            ShioriCover(
                manga = manga,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(mangaHeaderPanoramaHeight),
            )
            MangaHeaderInfo(manga = manga, details = details, inLibrary = inLibrary)
        }
    } else {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(MaterialTheme.padding.medium),
            horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.medium),
        ) {
            ShioriCover(
                manga = manga,
                modifier = Modifier
                    .width(120.dp)
                    .aspectRatio(2f / 3f),
            )
            MangaHeaderInfo(
                manga = manga,
                details = details,
                inLibrary = inLibrary,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/** Height of the 全景封面 band: wide enough to read as a panorama, short enough to keep chapters
 *  above the fold on a 1000dp-tall window. */
private val mangaHeaderPanoramaHeight = 240.dp

@Composable
private fun MangaHeaderInfo(
    manga: MangaSummary,
    details: MangaDetails,
    inLibrary: Boolean,
    modifier: Modifier = Modifier,
) {
    val strings = LocalShioriStrings.current
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.extraSmall),
    ) {
        Text(
            text = manga.title,
            style = MaterialTheme.typography.titleLarge,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
        manga.author?.let {
            Text(
                text = "${strings.author}：$it",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        manga.artist?.let {
            Text(
                text = "${strings.artist}：$it",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.extraSmall),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Pill(
                text = statusLabel(manga.status),
                style = MaterialTheme.typography.labelMedium,
            )
            manga.chapterCount?.let {
                Pill(
                    text = "$it 话",
                    style = MaterialTheme.typography.labelMedium,
                )
            }
            if (inLibrary) {
                Pill(
                    text = strings.inLibrary,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                )
            }
            if (details.edit.overriddenFieldCount > 0) {
                Pill(
                    text = strings.editOverrideCount(details.edit.overriddenFieldCount),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.extraSmall),
        ) {
            manga.genres.forEach { genre ->
                Pill(text = genre, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}
