package app.shiori.desktop.data

import app.shiori.desktop.reader.ReaderDataBridge
import app.shiori.desktop.source.SourceKeys
import app.shiori.ui.data.Downloads
import app.shiori.ui.model.ChapterItem
import app.shiori.ui.model.DownloadQueueItem
import app.shiori.ui.model.DownloadQueueState
import app.shiori.ui.model.DownloadStateUi
import app.shiori.ui.model.DownloadedChapterUi
import app.shiori.ui.model.DownloadedLibraryUi
import app.shiori.ui.model.DownloadedMangaUi
import app.shiori.ui.model.MangaDetails
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import shiori.log.JvmLog
import shiori.log.JvmLogLevel
import tachiyomi.data.ShioriDataLayer
import tachiyomi.data.download.ChapterDownload
import tachiyomi.data.download.DownloadChapter
import tachiyomi.data.download.DownloadEngine
import tachiyomi.data.download.DownloadState
import tachiyomi.data.download.DownloadedLibrary

/**
 * T17: the UI seam [Downloads] implemented over the T12 [DownloadEngine].
 *
 * The UI never touches `tachiyomi.data.*`; this adapter owns the mapping:
 *
 *  - engine snapshot (StateFlow) -> [DownloadQueueState] on every persisted change (real-time, no
 *    polling);
 *  - chapter ids are resolved through the same repositories as the rest of the app (the UI only
 *    carries URLs) using [ReaderDataBridge.decorate] to ensure the manga/chapters exist;
 *  - downloaded-library aggregation + real disk usage come from
 *    `DownloadEngine.downloadedLibrary()` (data layer), never from a UI-side file walk.
 */
class DownloadsController(
    private val engine: DownloadEngine,
    private val data: ShioriDataLayer,
    private val bridge: ReaderDataBridge,
    private val scope: CoroutineScope,
) : Downloads {

    private val stateFlow = MutableStateFlow(DownloadQueueState())
    override val state: StateFlow<DownloadQueueState> = stateFlow.asStateFlow()

    @Volatile
    private var downloaded: DownloadedLibraryUi = DownloadedLibraryUi.EMPTY

    @Volatile
    private var lastCompleted: Int = -1

    init {
        scope.launch {
            engine.snapshot.collect { snapshot ->
                stateFlow.value = snapshot.toUi(downloaded)
                // Disk usage/groups change when chapters complete or are removed. Refresh on the
                // transition instead of on every page progress tick.
                if (snapshot.completed != lastCompleted) {
                    lastCompleted = snapshot.completed
                    runCatching { refreshDownloaded() }
                }
            }
        }
        scope.launch { runCatching { refreshDownloaded() } }
    }

    override suspend fun enqueueChapter(details: MangaDetails, chapter: ChapterItem): Boolean =
        withContext(Dispatchers.IO) {
            val sourceKey = SourceKeys.of(details.manga.sourceId)
            val mangaId = ensureManga(details, sourceKey) ?: return@withContext false
            val chapterId = resolveChapterId(details, mangaId, chapter) ?: return@withContext false

            val queued = engine.enqueue(
                listOf(
                    DownloadChapter(
                        chapterId = chapterId,
                        mangaId = mangaId,
                        sourceId = sourceKey,
                        chapterUrl = chapter.url,
                        chapterName = chapter.name,
                        mangaTitle = details.manga.title,
                    ),
                ),
            )
            runCatching { refreshDownloaded() }
            queued > 0
        }

    override suspend fun downloadedChapterUrls(sourceId: String, mangaUrl: String): Set<String> =
        withContext(Dispatchers.IO) {
            val sourceKey = SourceKeys.of(sourceId)
            val manga = data.mangaRepository.getMangaByUrlAndSourceId(mangaUrl, sourceKey)
                ?: return@withContext emptySet()
            val rows = data.chapterRepository.getChapterByMangaId(manga.id)
            val completedIds = engine.snapshot.value.chapters
                .filter { it.state == DownloadState.COMPLETED }
                .mapTo(mutableSetOf()) { it.chapterId }
            if (completedIds.isEmpty()) return@withContext emptySet()

            val urls = mutableSetOf<String>()
            for (row in rows) {
                if (row.id !in completedIds) continue
                val onDisk = runCatching { engine.isDownloaded(row.id) }.getOrDefault(false)
                if (onDisk) urls += row.url
            }
            urls
        }

    override suspend fun pause() { engine.pause(); publish() }

    override suspend fun resume() { engine.resume(); publish() }

    override suspend fun cancel(chapterId: Long) { engine.cancel(chapterId); publish() }

    override suspend fun retry(chapterId: Long) { engine.retry(chapterId); publish() }

    override suspend fun remove(chapterId: Long) {
        engine.remove(chapterId)
        runCatching { refreshDownloaded() }
        publish()
    }

    override suspend fun cancelAll() {
        engine.snapshot.value.chapters
            .filter { it.state == DownloadState.QUEUING || it.state == DownloadState.DOWNLOADING }
            .forEach { row -> engine.cancel(row.chapterId) }
        publish()
    }

    override suspend fun removeCompleted() {
        engine.snapshot.value.chapters
            .filter { it.state == DownloadState.COMPLETED }
            .forEach { row -> engine.remove(row.chapterId) }
        runCatching { refreshDownloaded() }
        publish()
    }

    override suspend fun refreshDownloaded() {
        val library = downloadedLibraryEventually() ?: return
        downloaded = library.toUi()
        stateFlow.value = stateFlow.value.copy(downloaded = downloaded)
    }

    /**
     * The engine can report an empty aggregate for a moment while a finished chapter is being
     * finalised on disk; retry briefly instead of publishing "no downloads" and back.
     */
    private suspend fun downloadedLibraryEventually(): DownloadedLibrary? {
        repeat(3) { attempt ->
            val library = runCatching { engine.downloadedLibrary() }.getOrElse { error ->
            JvmLog.log(
                JvmLogLevel.WARN.priority,
                "DownloadsController",
                "downloadedLibrary failed: ${error::class.java.simpleName}: ${error.message}",
            )
                return null
            }
            val hasCompleted = engine.snapshot.value.chapters.any { it.state == DownloadState.COMPLETED }
            if (library.chapterCount > 0 || !hasCompleted || attempt == 2) return library
            kotlinx.coroutines.delay(400)
        }
        return null
    }

    override suspend fun setConcurrency(concurrency: Int) {
        engine.setConcurrency(concurrency)
        runCatching { refreshDownloaded() }
    }

    /** Commands return after the engine mutated; publish at once so an HTTP read sees it. */
    private fun publish() {
        stateFlow.value = engine.snapshot.value.toUi(downloaded)
    }

    // --- resolution -----------------------------------------------------------------------

    private suspend fun ensureManga(details: MangaDetails, sourceKey: Long): Long? {
        data.mangaRepository.getMangaByUrlAndSourceId(details.manga.url, sourceKey)?.let { return it.id }
        // The detail screen normally decorated already; this keeps the button working when it did
        // not (e.g. enqueue triggered from a queue reload edge case).
        runCatching { bridge.decorate(details) }
        return data.mangaRepository.getMangaByUrlAndSourceId(details.manga.url, sourceKey)?.id
    }

    private suspend fun resolveChapterId(
        details: MangaDetails,
        mangaId: Long,
        chapter: ChapterItem,
    ): Long? {
        data.chapterRepository.getChapterByUrlAndMangaId(chapter.url, mangaId)?.let { return it.id }
        runCatching { bridge.decorate(details) }
        return data.chapterRepository.getChapterByUrlAndMangaId(chapter.url, mangaId)?.id
    }
}

// --- mapping ------------------------------------------------------------------------------

private fun tachiyomi.data.download.DownloadSnapshot.toUi(
    downloaded: DownloadedLibraryUi,
): DownloadQueueState = DownloadQueueState(
    paused = paused,
    concurrency = concurrency,
    items = chapters.map { it.toUi() },
    downloaded = downloaded,
)

private fun ChapterDownload.toUi(): DownloadQueueItem = DownloadQueueItem(
    chapterId = chapterId,
    mangaId = mangaId,
    sourceId = sourceId,
    mangaTitle = mangaTitle,
    chapterName = chapterName,
    state = when (state) {
        DownloadState.QUEUING -> DownloadStateUi.QUEUING
        DownloadState.DOWNLOADING -> DownloadStateUi.DOWNLOADING
        DownloadState.COMPLETED -> DownloadStateUi.COMPLETED
        DownloadState.ERROR -> DownloadStateUi.ERROR
        DownloadState.CANCELED -> DownloadStateUi.CANCELED
    },
    downloadedPages = downloadedPages,
    totalPages = totalPages,
    errorKind = errorKind?.name,
    errorMessage = errorMessage,
)

private fun DownloadedLibrary.toUi(): DownloadedLibraryUi = DownloadedLibraryUi(
    groups = mangas.map { group ->
        DownloadedMangaUi(
            mangaId = group.mangaId,
            mangaTitle = group.mangaTitle,
            chapters = group.chapters.map { chapter ->
                DownloadedChapterUi(
                    chapterId = chapter.chapterId,
                    chapterName = chapter.chapterName,
                    pageCount = chapter.pageCount,
                    bytes = chapter.totalBytes,
                )
            },
            totalBytes = group.totalBytes,
        )
    },
    totalBytes = totalBytes,
    chapterCount = chapterCount,
)
