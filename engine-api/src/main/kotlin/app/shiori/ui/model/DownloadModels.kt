package app.shiori.ui.model

/**
 * Download queue models for the UI (T17).
 *
 * Deliberately independent from `tachiyomi.data.download.*`: `:ui-shiori` must not depend on
 * `:data` (the same rule as `Catalogue`/`LibraryStore`). The desktop composition root maps the
 * real engine snapshot into these models.
 */
enum class DownloadStateUi {
    QUEUING,
    DOWNLOADING,
    COMPLETED,
    ERROR,
    CANCELED,
}

/** One chapter row in the queue. */
data class DownloadQueueItem(
    val chapterId: Long,
    val mangaId: Long,
    val sourceId: Long,
    val mangaTitle: String,
    val chapterName: String,
    val state: DownloadStateUi,
    val downloadedPages: Int,
    val totalPages: Int,
    val errorKind: String? = null,
    val errorMessage: String? = null,
) {
    val progress: Float
        get() = if (totalPages <= 0) 0f else (downloadedPages.toFloat() / totalPages).coerceIn(0f, 1f)

    val isActive: Boolean get() = state == DownloadStateUi.QUEUING || state == DownloadStateUi.DOWNLOADING
    val isComplete: Boolean get() = state == DownloadStateUi.COMPLETED
    val isError: Boolean get() = state == DownloadStateUi.ERROR
    val isCanceled: Boolean get() = state == DownloadStateUi.CANCELED
}

/** One downloaded chapter in the "already downloaded" management section. */
data class DownloadedChapterUi(
    val chapterId: Long,
    val chapterName: String,
    val pageCount: Int,
    val bytes: Long,
)

/** Downloaded chapters of one manga. */
data class DownloadedMangaUi(
    val mangaId: Long,
    val mangaTitle: String,
    val chapters: List<DownloadedChapterUi>,
    val totalBytes: Long,
)

/** "Already downloaded" management view; [totalBytes] is the real directory size. */
data class DownloadedLibraryUi(
    val groups: List<DownloadedMangaUi> = emptyList(),
    val totalBytes: Long = 0L,
    val chapterCount: Int = 0,
) {
    val isEmpty: Boolean get() = chapterCount == 0

    companion object {
        val EMPTY: DownloadedLibraryUi = DownloadedLibraryUi()
    }
}

/** Whole-queue UI state, published as a StateFlow by [app.shiori.ui.data.Downloads]. */
data class DownloadQueueState(
    val paused: Boolean = false,
    val concurrency: Int = 1,
    val items: List<DownloadQueueItem> = emptyList(),
    val downloaded: DownloadedLibraryUi = DownloadedLibraryUi.EMPTY,
) {
    val total: Int get() = items.size
    val queuing: Int get() = items.count { it.state == DownloadStateUi.QUEUING }
    val downloading: Int get() = items.count { it.state == DownloadStateUi.DOWNLOADING }
    val completed: Int get() = items.count { it.isComplete }
    val errors: Int get() = items.count { it.isError }
    val canceled: Int get() = items.count { it.isCanceled }

    /** Chapters not finished yet (queued or in flight). */
    val active: Int get() = queuing + downloading

    val totalPages: Int get() = items.sumOf { it.totalPages }
    val downloadedPages: Int get() = items.sumOf { it.downloadedPages }

    val isIdle: Boolean get() = active == 0

    /** 0..1 across the queue by pages (falls back to chapter counts when pages are unknown). */
    val overallProgress: Float
        get() = when {
            totalPages > 0 -> (downloadedPages.toFloat() / totalPages).coerceIn(0f, 1f)
            total > 0 -> (completed.toFloat() / total).coerceIn(0f, 1f)
            else -> 0f
        }
}
