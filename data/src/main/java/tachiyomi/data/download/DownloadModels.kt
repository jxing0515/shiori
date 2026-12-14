package tachiyomi.data.download

import java.io.File

/**
 * T12 download engine models.
 *
 * Two levels of state, as the task asks:
 *  - per chapter: [ChapterDownload] / [DownloadState]
 *  - whole queue: [DownloadSnapshot] (counts + paused + concurrency), exposed as a StateFlow so
 *    the UI can observe it without polling.
 */
enum class DownloadState {
    QUEUING,
    DOWNLOADING,
    COMPLETED,
    ERROR,
    CANCELED,
    ;

    companion object {
        fun fromDb(value: String): DownloadState =
            entries.firstOrNull { it.name == value } ?: QUEUING
    }
}

/**
 * Why a chapter download failed. The task requires distinguishing at least network, unavailable
 * source and disk write failures, because the UI offers different actions for each.
 */
enum class DownloadErrorKind {
    /** Source reachable but the transfer failed (timeout, HTTP error inside the extension). */
    NETWORK,

    /** The extension host is gone/restarting, the source is missing, or it returned no pages. */
    SOURCE_UNAVAILABLE,

    /** Writing to the downloads directory failed (permissions, full disk, path is a file). */
    STORAGE,

    UNKNOWN,
}

/** Thrown inside the engine to carry a classified failure; never escapes the queue. */
class DownloadException(
    val kind: DownloadErrorKind,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/** What a caller enqueues; everything else (pages, files) is resolved by the engine. */
data class DownloadChapter(
    val chapterId: Long,
    val mangaId: Long,
    val sourceId: Long,
    val chapterUrl: String,
    val chapterName: String,
    val mangaTitle: String,
)

/** One row of the persistent queue. */
data class ChapterDownload(
    val chapterId: Long,
    val mangaId: Long,
    val sourceId: Long,
    val chapterUrl: String,
    val chapterName: String,
    val mangaTitle: String,
    val state: DownloadState,
    val totalPages: Int,
    val downloadedPages: Int,
    val directory: String?,
    val errorKind: DownloadErrorKind?,
    val errorMessage: String?,
    val updatedAt: Long,
) {
    val progress: Float
        get() = if (totalPages <= 0) 0f else (downloadedPages.toFloat() / totalPages).coerceIn(0f, 1f)

    val isComplete: Boolean get() = state == DownloadState.COMPLETED
}

/** Whole-queue view; [chapters] is ordered by queue position. */
data class DownloadSnapshot(
    val paused: Boolean,
    val concurrency: Int,
    val chapters: List<ChapterDownload> = emptyList(),
) {
    val queuing: Int get() = count(DownloadState.QUEUING)
    val downloading: Int get() = count(DownloadState.DOWNLOADING)
    val completed: Int get() = count(DownloadState.COMPLETED)
    val errors: Int get() = count(DownloadState.ERROR)
    val canceled: Int get() = count(DownloadState.CANCELED)

    /** Chapters not finished yet (queued or in flight). */
    val active: Int get() = queuing + downloading

    val totalPages: Int get() = chapters.sumOf { it.totalPages }
    val downloadedPages: Int get() = chapters.sumOf { it.downloadedPages }

    val isIdle: Boolean get() = active == 0

    fun count(state: DownloadState): Int = chapters.count { it.state == state }
}

/** One page on disk. */
data class DownloadedPage(
    val index: Int,
    val file: File,
) {
    val size: Long get() = file.length()
}

/** All pages of a downloaded chapter, sorted by page index. */
data class DownloadedChapter(
    val chapterId: Long,
    /**
     * Where the chapter lives: a directory of loose page images, or a Komikku-style `.cbz`
     * archive file (see [ChapterStorage]). Pages are always readable files either way.
     */
    val directory: File,
    val pages: List<DownloadedPage>,
) {
    val totalPages: Int get() = pages.size
    val totalBytes: Long get() = pages.sumOf { it.size }
}

/** One completed chapter inside a per-manga group (T17 download management view). */
data class DownloadedChapterEntry(
    val chapterId: Long,
    val chapterName: String,
    val pageCount: Int,
    val totalBytes: Long,
    /** Chapter directory, or the `.cbz` archive path when the chapter is stored as an archive. */
    val directory: String?,
)

/** Completed chapters of one manga, with the bytes they actually occupy on disk. */
data class DownloadedMangaGroup(
    val mangaId: Long,
    val sourceId: Long,
    val mangaTitle: String,
    val chapters: List<DownloadedChapterEntry>,
) {
    val totalBytes: Long get() = chapters.sumOf { it.totalBytes }
}

/**
 * "Already downloaded" management view.
 *
 * [totalBytes] is measured from the filesystem under the downloads root, so it matches what the
 * `downloads/` directory actually occupies (the UI must not scan files itself — T17 constraint).
 */
data class DownloadedLibrary(
    val mangas: List<DownloadedMangaGroup>,
    val totalBytes: Long,
    val chapterCount: Int,
) {
    val isEmpty: Boolean get() = chapterCount == 0

    companion object {
        val EMPTY: DownloadedLibrary = DownloadedLibrary(emptyList(), 0L, 0)
    }
}
