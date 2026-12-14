package tachiyomi.data.download

import tachiyomi.data.Chapter_download
import tachiyomi.data.DatabaseHandler

/**
 * Persistence for the download queue (`download.sq`, schema v48).
 *
 * A thin layer over [DatabaseHandler] so the engine never touches SQLDelight query objects
 * directly and every row maps in one place.
 */
internal class DownloadStore(
    private val handler: DatabaseHandler,
) {

    suspend fun all(): List<ChapterDownload> =
        handler.awaitList { downloadQueries.all() }.map { it.toModel() }

    suspend fun resumable(): List<ChapterDownload> =
        handler.awaitList { downloadQueries.resumable() }.map { it.toModel() }

    suspend fun byChapterId(chapterId: Long): ChapterDownload? =
        handler.awaitOneOrNull { downloadQueries.byChapterId(chapterId) }?.toModel()

    suspend fun maxQueueOrder(): Long =
        handler.awaitList { downloadQueries.all() }.maxOfOrNull { it.queue_order } ?: 0L

    suspend fun upsert(
        chapter: DownloadChapter,
        state: DownloadState,
        queueOrder: Long,
        totalPages: Int,
        downloadedPages: Int,
        directory: String?,
        errorKind: DownloadErrorKind?,
        errorMessage: String?,
        createdAt: Long,
        now: Long,
    ) {
        handler.await {
            downloadQueries.upsert(
                chapterId = chapter.chapterId,
                mangaId = chapter.mangaId,
                sourceId = chapter.sourceId,
                chapterUrl = chapter.chapterUrl,
                chapterName = chapter.chapterName,
                mangaTitle = chapter.mangaTitle,
                state = state.name,
                queueOrder = queueOrder,
                totalPages = totalPages.toLong(),
                downloadedPages = downloadedPages.toLong(),
                directory = directory,
                errorKind = errorKind?.name,
                errorMessage = errorMessage,
                createdAt = createdAt,
                updatedAt = now,
            )
        }
    }

    suspend fun updateState(
        chapterId: Long,
        state: DownloadState,
        errorKind: DownloadErrorKind?,
        errorMessage: String?,
        now: Long,
    ) {
        handler.await {
            downloadQueries.updateState(
                state = state.name,
                errorKind = errorKind?.name,
                errorMessage = errorMessage?.take(MAX_ERROR_LENGTH),
                updatedAt = now,
                chapterId = chapterId,
            )
        }
    }

    suspend fun updateProgress(
        chapterId: Long,
        totalPages: Int,
        downloadedPages: Int,
        directory: String?,
        now: Long,
    ) {
        handler.await {
            downloadQueries.updateProgress(
                totalPages = totalPages.toLong(),
                downloadedPages = downloadedPages.toLong(),
                directory = directory,
                updatedAt = now,
                chapterId = chapterId,
            )
        }
    }

    suspend fun delete(chapterId: Long) {
        handler.await { downloadQueries.delete(chapterId) }
    }

    private fun Chapter_download.toModel(): ChapterDownload = ChapterDownload(
        chapterId = chapter_id,
        mangaId = manga_id,
        sourceId = source_id,
        chapterUrl = chapter_url,
        chapterName = chapter_name,
        mangaTitle = manga_title,
        state = DownloadState.fromDb(state),
        totalPages = total_pages.toInt(),
        downloadedPages = downloaded_pages.toInt(),
        directory = directory,
        errorKind = error_kind?.let { raw -> DownloadErrorKind.entries.firstOrNull { it.name == raw } },
        errorMessage = error_message,
        updatedAt = updated_at,
    )

    private companion object {
        const val MAX_ERROR_LENGTH = 500
    }
}
