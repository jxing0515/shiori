package tachiyomi.data.download

import kotlinx.coroutines.flow.StateFlow

/**
 * T12 download engine surface.
 *
 * Everything here is suspending/fire-and-forget from the caller's perspective: enqueueing never
 * blocks on a transfer, and [snapshot] is the single observable source for UI (chapter rows plus
 * whole-queue counters).
 *
 * The engine is owned by the application (not a daemon): it lives as long as the UI process.
 * [restore] must be called once on startup to resume chapters left QUEUING/DOWNLOADING by a
 * previous run.
 */
interface DownloadEngine : AutoCloseable {

    /** Whole queue + per-chapter state. Emits after every persisted change. */
    val snapshot: StateFlow<DownloadSnapshot>

    /**
     * Adds chapters to the queue. Chapters that are COMPLETED and still complete on disk are
     * skipped (their row is not touched). Returns how many were queued.
     */
    suspend fun enqueue(chapters: List<DownloadChapter>): Int

    /**
     * Re-queues chapters persisted as QUEUING/DOWNLOADING (a previous process died). Returns how
     * many chapters were restored.
     */
    suspend fun restore(): Int

    /** Stops starting new chapters; in-flight pages finish, queued chapters wait. */
    suspend fun pause()

    suspend fun resume()

    /** Cancels a queued or running chapter; already-written pages stay for resume. */
    suspend fun cancel(chapterId: Long)

    /** Re-queues an ERROR/CANCELED chapter, continuing from the pages already on disk. */
    suspend fun retry(chapterId: Long)

    /** Cancels and deletes the chapter row and its directory. */
    suspend fun remove(chapterId: Long)

    /** Applies to subsequently started chapters (in-flight chapters keep their permit). */
    suspend fun setConcurrency(concurrency: Int)

    /** Waits until no chapter is queued or downloading. */
    suspend fun awaitIdle(timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS)

    suspend fun statusOf(chapterId: Long): ChapterDownload?

    /**
     * Offline reading: true when the chapter is COMPLETED and every page is still on disk.
     * The filesystem is re-checked, so a deleted page makes this false again.
     */
    suspend fun isDownloaded(chapterId: Long): Boolean

    /** Offline reading: pages currently on disk, sorted by page index. */
    suspend fun downloadedPages(chapterId: Long): List<DownloadedPage>

    /**
     * Offline reading: chapter location + pages, or null when nothing was downloaded.
     *
     * The location is either a directory of loose pages or a Komikku-style `.cbz` archive; pages
     * are readable files in both cases.
     */
    suspend fun downloadedChapter(chapterId: Long): DownloadedChapter?

    /**
     * Downloaded-chapters management view (T17): completed chapters grouped by manga plus the
     * real disk usage under the downloads root. The UI must not scan the filesystem itself, so the
     * aggregation lives here.
     */
    suspend fun downloadedLibrary(): DownloadedLibrary

    override fun close()

    companion object {
        const val DEFAULT_TIMEOUT_MILLIS: Long = 120_000
    }
}
