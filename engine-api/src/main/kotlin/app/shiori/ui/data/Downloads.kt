package app.shiori.ui.data

import app.shiori.ui.model.ChapterItem
import app.shiori.ui.model.DownloadQueueState
import app.shiori.ui.model.MangaDetails
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * UI seam over the T12 download engine (T17).
 *
 * `:ui-shiori` cannot depend on `:data`, so the queue screen and the manga detail's download button
 * talk to this interface; the desktop composition root implements it over `DownloadEngine`
 * (`DownloadsController`). Everything is observable through [state] (a StateFlow fed by the
 * engine's own StateFlow), so the screen never polls or refreshes manually.
 */
interface Downloads {

    /** Whole queue + downloaded-library aggregate. Emits on every engine change. */
    val state: StateFlow<DownloadQueueState>

    /**
     * Adds one chapter to the queue.
     *
     * Resolves the database chapter id from `(sourceId, mangaUrl, chapterUrl)` internally; returns
     * `true` when a new download was queued, `false` when it was already downloaded/queued.
     */
    suspend fun enqueueChapter(details: MangaDetails, chapter: ChapterItem): Boolean

    /** Chapter URLs of [mangaUrl] that are fully downloaded (offline marker in the chapter list). */
    suspend fun downloadedChapterUrls(sourceId: String, mangaUrl: String): Set<String>

    suspend fun pause()

    suspend fun resume()

    suspend fun cancel(chapterId: Long)

    suspend fun retry(chapterId: Long)

    /** Cancels and deletes the chapter row + its files. */
    suspend fun remove(chapterId: Long)

    /** Cancels every queued/running chapter (keeps completed entries). */
    suspend fun cancelAll()

    /** Removes every completed entry and its files. */
    suspend fun removeCompleted()

    /** Re-reads the downloaded-library aggregate (disk usage + groups). */
    suspend fun refreshDownloaded()

    suspend fun setConcurrency(concurrency: Int)

    companion object {
        /** Preview/test default: empty queue, all operations no-ops. */
        val Unavailable: Downloads = object : Downloads {
            private val empty = MutableStateFlow(DownloadQueueState())
            override val state: StateFlow<DownloadQueueState> = empty.asStateFlow()
            override suspend fun enqueueChapter(details: MangaDetails, chapter: ChapterItem) = false
            override suspend fun downloadedChapterUrls(sourceId: String, mangaUrl: String): Set<String> = emptySet()
            override suspend fun pause() = Unit
            override suspend fun resume() = Unit
            override suspend fun cancel(chapterId: Long) = Unit
            override suspend fun retry(chapterId: Long) = Unit
            override suspend fun remove(chapterId: Long) = Unit
            override suspend fun cancelAll() = Unit
            override suspend fun removeCompleted() = Unit
            override suspend fun refreshDownloaded() = Unit
            override suspend fun setConcurrency(concurrency: Int) = Unit
        }
    }
}
