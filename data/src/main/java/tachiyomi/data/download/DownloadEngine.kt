package tachiyomi.data.download

import app.shiori.sourcehost.api.SourceHostApi
import app.shiori.sourcehost.api.SourceHostException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.data.DatabaseHandler
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException

/**
 * T12 download engine: an in-app (not daemon) chapter download queue.
 *
 * Responsibilities:
 *  - queue: enqueue / pause / resume / cancel / retry, with a configurable concurrency limit;
 *  - transfer: page list + images exclusively through [SourceHostApi] (IPC in the app), never
 *    in-process extension code;
 *  - storage: `<downloadsRoot>/<sourceId>/<mangaTitle>-<mangaId>/<chapterDir>/`, where
 *    `<chapterDir>` is `<scanlator>_<chapterName>-<chapterId>` (aligned with Komikku, see
 *    [DownloadPaths]); legacy `<chapterName>-<chapterId>` directories and Komikku `.cbz` archives
 *    stay readable and are never renamed/deleted; atomic page writes, resume by "page already on
 *    disk";
 *  - state: QUEUING/DOWNLOADING/COMPLETED/ERROR/CANCELED per chapter + [DownloadSnapshot] for
 *    the whole queue, persisted in SQLite so a restart can resume.
 *
 * Cancellation semantics: user cancel writes CANCELED; engine shutdown (process exit) leaves the
 * row in QUEUING/DOWNLOADING so [restore] picks it up again. Pages are written through a `.tmp`
 * + rename, so a killed process never leaves a truncated page under a real page name.
 */
class DownloadEngineImpl(
    private val handler: DatabaseHandler,
    private val chapterRepository: ChapterRepository,
    private val host: SourceHostApi,
    private val downloadsRoot: File,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    concurrency: Int = DEFAULT_CONCURRENCY,
    /** Where pages of `.cbz` chapters are extracted; the app passes its cache directory. */
    archiveCacheRoot: File = defaultArchiveCacheRoot(),
    private val nowProvider: () -> Long = System::currentTimeMillis,
) : DownloadEngine {

    private val store = DownloadStore(handler)
    private val archivePages = ArchivePages(archiveCacheRoot)

    private val paused = MutableStateFlow(false)
    private val refreshMutex = Mutex()

    @Volatile
    private var limit: Int = concurrency.coerceIn(MIN_CONCURRENCY, MAX_CONCURRENCY)

    @Volatile
    private var permits: Semaphore = Semaphore(limit)

    private val jobs = ConcurrentHashMap<Long, Job>()

    private val mutableSnapshot = MutableStateFlow(
        DownloadSnapshot(paused = false, concurrency = limit),
    )

    override val snapshot: StateFlow<DownloadSnapshot> = mutableSnapshot.asStateFlow()

    @Volatile
    private var shuttingDown = false

    override suspend fun enqueue(chapters: List<DownloadChapter>): Int {
        if (chapters.isEmpty()) return 0

        var order = store.maxQueueOrder()
        var queued = 0
        for (chapter in chapters) {
            val existing = store.byChapterId(chapter.chapterId)

            // Fully downloaded and still complete on disk -> never download again.
            if (existing != null && existing.state == DownloadState.COMPLETED && isCompleteOnDisk(existing)) {
                continue
            }

            order += 1
            store.upsert(
                chapter = chapter,
                state = DownloadState.QUEUING,
                queueOrder = order,
                totalPages = existing?.totalPages ?: 0,
                downloadedPages = existing?.downloadedPages ?: 0,
                directory = existing?.directory,
                errorKind = null,
                errorMessage = null,
                createdAt = existing?.updatedAt?.takeIf { it > 0 } ?: nowProvider(),
                now = nowProvider(),
            )
            queued++
            startJob(chapter.chapterId)
        }

        refresh()
        return queued
    }

    override suspend fun restore(): Int {
        val resumable = store.resumable()
        for (row in resumable) {
            // DOWNLOADING means the previous process died mid-chapter.
            store.updateState(row.chapterId, DownloadState.QUEUING, null, null, nowProvider())
            startJob(row.chapterId)
        }
        refresh()
        if (resumable.isNotEmpty()) {
            logcat(LogPriority.INFO) { "Download queue restored: ${resumable.size} chapter(s)" }
        }
        return resumable.size
    }

    override suspend fun pause() {
        paused.value = true
        refresh()
    }

    override suspend fun resume() {
        paused.value = false
        refresh()
    }

    override suspend fun cancel(chapterId: Long) {
        val row = store.byChapterId(chapterId) ?: return
        if (row.state == DownloadState.COMPLETED) return

        jobs[chapterId]?.cancel()
        store.updateState(chapterId, DownloadState.CANCELED, null, null, nowProvider())
        refresh()
    }

    override suspend fun retry(chapterId: Long) {
        val row = store.byChapterId(chapterId) ?: return
        if (row.state == DownloadState.COMPLETED) return

        store.updateState(chapterId, DownloadState.QUEUING, null, null, nowProvider())
        startJob(chapterId)
        refresh()
    }

    override suspend fun remove(chapterId: Long) {
        jobs.remove(chapterId)?.cancel()
        val row = store.byChapterId(chapterId)
        row?.directory?.let { path ->
            runCatching { File(path).deleteRecursively() }
        }
        store.delete(chapterId)
        refresh()
    }

    override suspend fun setConcurrency(concurrency: Int) {
        limit = concurrency.coerceIn(MIN_CONCURRENCY, MAX_CONCURRENCY)
        // New tasks use the new limit; chapters already in flight keep their old permit.
        permits = Semaphore(limit)
        refresh()
    }

    override suspend fun awaitIdle(timeoutMillis: Long) {
        withTimeout(timeoutMillis) {
            while (true) {
                val active = jobs.values.filter { it.isActive }
                if (active.isEmpty()) {
                    refresh()
                    if (mutableSnapshot.value.isIdle) return@withTimeout
                }
                if (active.isEmpty()) delay(20) else active.forEach { it.join() }
            }
        }
    }

    override suspend fun statusOf(chapterId: Long): ChapterDownload? = store.byChapterId(chapterId)

    override suspend fun isDownloaded(chapterId: Long): Boolean {
        val row = store.byChapterId(chapterId) ?: return false
        return row.state == DownloadState.COMPLETED && isCompleteOnDisk(row)
    }

    override suspend fun downloadedPages(chapterId: Long): List<DownloadedPage> {
        val row = store.byChapterId(chapterId) ?: return emptyList()
        return pagesOf(row)
            .map { (index, file) -> DownloadedPage(index, file) }
            .sortedBy { it.index }
    }

    override suspend fun downloadedChapter(chapterId: Long): DownloadedChapter? {
        val row = store.byChapterId(chapterId) ?: return null
        val storage = storageOf(row)
        val pages = pagesOf(storage)
            .map { (index, file) -> DownloadedPage(index, file) }
            .sortedBy { it.index }
        if (pages.isEmpty()) return null
        return DownloadedChapter(chapterId = chapterId, directory = storage.path, pages = pages)
    }

    override suspend fun downloadedLibrary(): DownloadedLibrary = withContext(Dispatchers.IO) {
        val completed = store.all().filter { it.state == DownloadState.COMPLETED }

        val mangas = completed
            .groupBy { it.mangaId }
            .map { (mangaId, rows) ->
                val chapters = rows.mapNotNull { row -> entryOf(row) }.sortedBy { it.chapterName }
                DownloadedMangaGroup(
                    mangaId = mangaId,
                    sourceId = rows.first().sourceId,
                    mangaTitle = rows.first().mangaTitle,
                    chapters = chapters,
                )
            }
            .filter { it.chapters.isNotEmpty() }
            .sortedBy { it.mangaTitle.lowercase() }

        // Exact disk usage: the UI shows this number next to the actual downloads directory, so it
        // is measured from the filesystem (data layer owns filesystem access; the UI does not).
        val totalBytes = if (downloadsRoot.isDirectory) {
            downloadsRoot.walkTopDown()
                .filter { it.isFile }
                .sumOf { it.length() }
        } else {
            0L
        }

        DownloadedLibrary(
            mangas = mangas,
            totalBytes = totalBytes,
            chapterCount = mangas.sumOf { it.chapters.size },
        )
    }

    private suspend fun entryOf(row: ChapterDownload): DownloadedChapterEntry? {
        val storage = storageOf(row)
        val pages = pagesOf(storage)
        if (pages.isEmpty()) return null
        return DownloadedChapterEntry(
            chapterId = row.chapterId,
            chapterName = row.chapterName,
            pageCount = pages.size,
            // An archive occupies its own file size; loose pages are measured file by file.
            totalBytes = if (storage is ChapterStorage.Archive) {
                storage.path.length()
            } else {
                pages.values.sumOf { it.length() }
            },
            directory = storage.path.path,
        )
    }

    override fun close() {
        shuttingDown = true
        scope.cancel()
    }

    // --- internals ---------------------------------------------------------------------------

    private fun startJob(chapterId: Long) {
        if (jobs[chapterId]?.isActive == true) return

        val job = scope.launch {
            // A paused queue holds chapters before they take a concurrency permit.
            paused.first { !it }
            permits.withPermit { processChapter(chapterId) }
        }
        jobs[chapterId] = job
        job.invokeOnCompletion {
            jobs.remove(chapterId, job)
            scope.launch { runCatching { refresh() } }
        }
    }

    private suspend fun processChapter(chapterId: Long) {
        val row = store.byChapterId(chapterId) ?: return
        if (row.state == DownloadState.COMPLETED && isCompleteOnDisk(row)) return

        store.updateState(chapterId, DownloadState.DOWNLOADING, null, null, nowProvider())
        refresh()

        try {
            // The chapter must still exist in the library; its URL is the persisted one, and its
            // scanlator decides the (current-generation) directory name.
            val chapter = chapterRepository.getChapterById(chapterId)
                ?: throw DownloadException(DownloadErrorKind.UNKNOWN, "chapter $chapterId is not in the library")

            val storage = resolveWritableStorage(row, chapter) ?: return
            val directory = storage.path
            directory.mkdirs()
            DownloadPaths.cleanTemporaryFiles(directory)

            val existing = DownloadPaths.existingPages(directory)
            val pages = fetchPageList(row)
            if (pages.isEmpty()) {
                throw DownloadException(
                    DownloadErrorKind.SOURCE_UNAVAILABLE,
                    "source returned no pages for ${row.chapterUrl}",
                )
            }

            var written = existing.keys.count { key -> pages.any { it.index == key } }
            store.updateProgress(chapterId, pages.size, written, directory.path, nowProvider())
            refresh()

            for (page in pages.sortedBy { it.index }) {
                currentCoroutineContext().ensureActive()
                if (existing.containsKey(page.index)) continue // resume: page already on disk

                val payload = try {
                    host.fetchImage(row.sourceId.toString(), page.url)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    throw DownloadException(
                        classify(e),
                        "page ${page.index} failed: ${e.message ?: e::class.simpleName}",
                        e,
                    )
                }

                val target = DownloadPaths.pageFile(directory, page.index, payload.contentType)
                DownloadPaths.writeAtomically(target, payload.bytes)
                written++
                store.updateProgress(chapterId, pages.size, written, directory.path, nowProvider())
                refresh()
            }

            store.updateState(chapterId, DownloadState.COMPLETED, null, null, nowProvider())
            refresh()
        } catch (e: CancellationException) {
            // User cancel is recorded; engine shutdown keeps the row resumable.
            if (!shuttingDown) {
                runCatching {
                    store.updateState(
                        chapterId,
                        DownloadState.CANCELED,
                        null,
                        "canceled",
                        nowProvider(),
                    )
                }
                runCatching { refresh() }
            }
            throw e
        } catch (e: Throwable) {
            val kind = if (e is DownloadException) e.kind else classify(e)
            logcat(LogPriority.ERROR, e) {
                "Download failed for chapter $chapterId ($kind): ${e.message}"
            }
            runCatching {
                store.updateState(
                    chapterId,
                    DownloadState.ERROR,
                    kind,
                    e.message ?: e::class.simpleName,
                    nowProvider(),
                )
            }
            runCatching { refresh() }
        }
    }

    private suspend fun fetchPageList(row: ChapterDownload) =
        try {
            host.pageList(row.sourceId.toString(), row.chapterUrl)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            throw DownloadException(
                classify(e),
                "page list failed: ${e.message ?: e::class.simpleName}",
                e,
            )
        }

    private suspend fun refresh() {
        refreshMutex.withLock {
            val entries = runCatching { store.all() }.getOrElse { error ->
                logcat(LogPriority.ERROR, error) { "Failed to read download queue" }
                return@withLock
            }
            mutableSnapshot.value = DownloadSnapshot(
                paused = paused.value,
                concurrency = limit,
                chapters = entries,
            )
        }
    }

    /**
     * Storage to download into, or `null` when the chapter was already complete as a `.cbz`
     * archive (recorded as COMPLETED here, because an archive is never rewritten or repacked).
     *
     * An unreadable archive is left untouched: it cannot be appended to, so a normal
     * current-generation directory becomes the target instead.
     */
    private suspend fun resolveWritableStorage(row: ChapterDownload, chapter: Chapter): ChapterStorage? {
        val resolved = storageOf(row, chapter)
        if (resolved !is ChapterStorage.Archive) return resolved

        val archived = pagesOf(resolved)
        if (archived.isEmpty()) {
            logcat(LogPriority.WARN) { "Ignoring unreadable chapter archive: ${resolved.path}" }
            return ChapterStorage.Directory(currentChapterDir(row, chapter))
        }

        store.updateProgress(
            row.chapterId,
            archived.size,
            archived.size,
            resolved.path.path,
            nowProvider(),
        )
        store.updateState(row.chapterId, DownloadState.COMPLETED, null, null, nowProvider())
        refresh()
        return null
    }

    /**
     * Where the chapter currently lives.
     *
     * A persisted [ChapterDownload.directory] always wins: it is the path the chapter was actually
     * downloaded to (legacy names included), so nothing is migrated or renamed. Rows without a
     * persisted path (fresh enqueue, queue restored from a backup without its downloads) resolve
     * every candidate name on disk — the Shiori port of Komikku's `findChapterDir`
     * (`DownloadProvider.kt:113-124`) — and fall back to the current-generation directory.
     */
    private suspend fun storageOf(row: ChapterDownload, chapter: Chapter? = null): ChapterStorage {
        row.directory?.takeIf { it.isNotBlank() }?.let { persisted ->
            val path = File(persisted)
            return if (DownloadPaths.isArchive(path)) {
                ChapterStorage.Archive(path)
            } else {
                ChapterStorage.Directory(path)
            }
        }
        val resolved = chapter ?: chapterRepository.getChapterById(row.chapterId)
        return DownloadPaths.chapterStorage(
            downloadsRoot = downloadsRoot,
            sourceId = row.sourceId,
            mangaTitle = row.mangaTitle,
            mangaId = row.mangaId,
            chapterName = resolved?.name ?: row.chapterName,
            scanlator = resolved?.scanlator,
            chapterId = row.chapterId,
        )
    }

    /** Current-generation directory for a chapter (used when an archive cannot be written to). */
    private fun currentChapterDir(row: ChapterDownload, chapter: Chapter?): File =
        DownloadPaths.chapterDir(
            downloadsRoot = downloadsRoot,
            sourceId = row.sourceId,
            mangaTitle = row.mangaTitle,
            mangaId = row.mangaId,
            chapterName = chapter?.name ?: row.chapterName,
            scanlator = chapter?.scanlator,
            chapterId = row.chapterId,
        )

    private fun pagesOf(storage: ChapterStorage): Map<Int, File> = when (storage) {
        is ChapterStorage.Directory -> DownloadPaths.existingPages(storage.directory)
        is ChapterStorage.Archive -> archivePages.pages(storage.archive)
    }

    private suspend fun pagesOf(row: ChapterDownload): Map<Int, File> = pagesOf(storageOf(row))

    private suspend fun isCompleteOnDisk(row: ChapterDownload): Boolean {
        val storage = storageOf(row)
        if (storage is ChapterStorage.Archive) {
            // A chapter stored as `.cbz` is downloaded as long as its image entries are readable.
            return pagesOf(storage).isNotEmpty()
        }
        if (row.totalPages <= 0) return false
        val directory = (storage as ChapterStorage.Directory).directory
        return DownloadPaths.existingPages(directory).size >= row.totalPages
    }

    private fun classify(error: Throwable): DownloadErrorKind {
        if (error is DownloadException) return error.kind

        val message = generateSequence(error as Throwable?) { it.cause }
            .mapNotNull { it.message }
            .joinToString(" ")
            .lowercase()

        return when {
            error is SourceHostException ->
                if (HOST_DOWN_MARKERS.any { message.contains(it) }) {
                    DownloadErrorKind.SOURCE_UNAVAILABLE
                } else {
                    DownloadErrorKind.NETWORK
                }

            error is java.io.IOException -> DownloadErrorKind.STORAGE
            HOST_DOWN_MARKERS.any { message.contains(it) } -> DownloadErrorKind.SOURCE_UNAVAILABLE
            else -> DownloadErrorKind.UNKNOWN
        }
    }

    companion object {
        const val DEFAULT_CONCURRENCY = 3
        const val MIN_CONCURRENCY = 1
        const val MAX_CONCURRENCY = 8

        private val HOST_DOWN_MARKERS = listOf(
            "断开",
            "host",
            "扩展宿主",
            "pipe",
            "extension",
            "not installed",
            "no such source",
        )
    }
}
