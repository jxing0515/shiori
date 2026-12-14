package app.shiori.ui.model

/**
 * One row of the History tab: the latest chapter read of a manga (upstream's `historyView`
 * already collapses to one row per manga, keyed by the newest `last_read`).
 *
 * [id] is the history row id (`history._id`), which is what `HistoryRepository.resetHistory`
 * expects; [mangaId] + [sourceId] + [mangaUrl] are enough to open the detail screen.
 */
data class HistoryEntry(
    val id: Long,
    val mangaId: Long,
    val sourceId: String,
    val mangaUrl: String,
    val title: String,
    val chapterName: String,
    val readAt: Long,
    val thumbnailUrl: String? = null,
    val coverSeed: Int = 0,
    val read: Boolean = false,
    val lastPageRead: Long = 0,
) {
    val key: String get() = "history-$id"
}

/**
 * One row of the Updates tab: a shelf manga whose chapters changed, with the newest chapter
 * timestamp and how many chapters are unread.
 *
 * Chapter-level update rows (`UpdatesWithRelations`) are intentionally not used: on the desktop
 * the chapter table is only populated when a detail screen or the update checker fetched it, so
 * a manga-level row keeps "what changed on my shelf" honest without inventing chapter rows.
 */
data class UpdateEntry(
    val mangaId: Long,
    val sourceId: String,
    val mangaUrl: String,
    val title: String,
    val latestUpload: Long,
    val unreadCount: Int,
    val chapterCount: Int,
    val lastReadAt: Long = 0,
    val thumbnailUrl: String? = null,
    val coverSeed: Int = 0,
) {
    val key: String get() = "update-$mangaId"
}

/**
 * UI view of one manual library check (T11 `LibraryUpdateReport`).
 *
 * Totals only — the screen shows increments and *how many mangas failed*, because a partial
 * failure must not look like a clean success (T11 contract: per-manga try/catch, report carries
 * `countByStatus`).
 */
data class LibraryUpdateOutcome(
    val mangaChecked: Int,
    val mangaUpdated: Int,
    val newChapters: Int,
    val updatedChapters: Int,
    val failed: Int,
    val skipped: Int,
    val durationMillis: Long,
    /** Short human reasons for failed/skipped mangas, for the result snackbar and diagnostics. */
    val failureSummaries: List<String> = emptyList(),
) {
    val hasFailures: Boolean get() = failed > 0 || skipped > 0
}

/**
 * T26 — why one shelf manga failed its update check.
 *
 * Upstream stores a free-text `libraryUpdateErrorMessage` per manga and groups the error screen by
 * that message. The port keeps the same storage, but prefixes the message with one of these stable
 * labels so the UI can group by *reason* (源不可用 / 网络 / 已下架) without re-parsing exception
 * text. [label] is the exact prefix written by `SqlLibraryUpdateRunner`.
 */
enum class LibraryUpdateFailureReason(val label: String) {
    SOURCE_UNAVAILABLE("源不可用"),
    NETWORK("网络错误"),
    MANGA_GONE("已从源下架"),
    UNKNOWN("更新失败"),
    ;

    /** The message text stored in `libraryUpdateErrorMessage` for this reason. */
    fun messageFor(detail: String?): String {
        val trimmed = detail?.trim()?.takeIf { it.isNotEmpty() }
        return if (trimmed == null) label else "$label：$trimmed"
    }

    companion object {
        /** Parses a stored message back into a reason (first matching label wins). */
        fun fromMessage(message: String): LibraryUpdateFailureReason =
            entries.firstOrNull { message.startsWith(it.label) } ?: UNKNOWN
    }
}

/**
 * One row of 更新失败列表 (upstream `LibraryUpdateErrorWithRelations` + its message).
 *
 * Read from the same `library_update_error` / `library_update_error_message` tables upstream
 * writes, so the list survives a restart and a successful re-check clears the row (the runner
 * removes it, exactly like `LibraryUpdateJob.clearErrorFromDB`).
 */
data class LibraryUpdateFailure(
    val errorId: Long,
    val mangaId: Long,
    val mangaTitle: String,
    /** `null` when the manga row is gone (the view only keeps favourites, so this is rare). */
    val mangaUrl: String?,
    val sourceId: String,
    val sourceName: String,
    val reason: LibraryUpdateFailureReason,
    /** Stored message, including the [LibraryUpdateFailureReason.label] prefix. */
    val message: String,
    val lastUpdate: Long,
    val thumbnailUrl: String? = null,
    val coverSeed: Int = mangaTitle.hashCode(),
) {
    val key: String get() = "update-error-$errorId"

    /** The stored message without the reason prefix (what the detail line shows). */
    val detail: String
        get() = message.removePrefix(reason.label).trim().removePrefix("：").trim()
}

