package tachiyomi.data.updates

/**
 * Result of one manual library update check (T11).
 *
 * Modelled after Komikku's `LibraryUpdateJob` outcome, but returned as data instead of being
 * broadcast to a notification: the Updates screen renders [LibraryUpdateReport.entries] and
 * its counters, and tests assert on them.
 */
enum class MangaUpdateStatus {
    /** Source returned at least one new or changed chapter. */
    UPDATED,

    /** Source call succeeded and the library row is already current. */
    NO_CHANGES,

    /** The manga's source is not installed / the extension failed to load. */
    SOURCE_UNAVAILABLE,

    /** The source answered, but the manga no longer exists there (404/gone). */
    MANGA_GONE,

    /** Network/host failure for this manga; other mangas continue. */
    FAILED,
}

data class MangaUpdateEntry(
    val mangaId: Long,
    val sourceId: Long,
    val title: String,
    val status: MangaUpdateStatus,
    val newChapters: Int = 0,
    val updatedChapters: Int = 0,
    val error: String? = null,
)

/**
 * One-shot summary of [LibraryUpdateService.checkLibrary].
 *
 * All counters are derived from [entries], so a UI can either show the totals or drill into
 * per-manga outcomes without re-querying the database.
 */
data class LibraryUpdateReport(
    val entries: List<MangaUpdateEntry>,
    val startedAtMillis: Long,
    val finishedAtMillis: Long,
) {
    val mangaChecked: Int get() = entries.size
    val mangaUpdated: Int get() = entries.count { it.status == MangaUpdateStatus.UPDATED }
    val newChapters: Int get() = entries.sumOf { it.newChapters }
    val updatedChapters: Int get() = entries.sumOf { it.updatedChapters }

    /** True for mangas that were actually contacted and produced an answer, even if empty. */
    val succeeded: Int get() = entries.count {
        it.status == MangaUpdateStatus.UPDATED || it.status == MangaUpdateStatus.NO_CHANGES
    }

    /** Per-manga failures that the user may want to retry. */
    val failed: Int get() = entries.count {
        it.status == MangaUpdateStatus.FAILED || it.status == MangaUpdateStatus.MANGA_GONE
    }

    /** Mangas skipped because their source/extension is unavailable. */
    val skipped: Int get() = entries.count { it.status == MangaUpdateStatus.SOURCE_UNAVAILABLE }

    val hasChanges: Boolean get() = newChapters > 0 || updatedChapters > 0

    val durationMillis: Long get() = (finishedAtMillis - startedAtMillis).coerceAtLeast(0L)

    fun countByStatus(): Map<MangaUpdateStatus, Int> = entries.groupingBy { it.status }.eachCount()
}

/**
 * Manual, one-shot library update check.
 *
 * Implementations must call sources **only** through the extension host (`SourceHostApi`,
 * i.e. `RemoteSourceHost` over IPC in the app) — never in-process, never bypassing the host.
 * There is no scheduler/cron here on purpose: the desktop first release checks when the user
 * asks it to.
 */
interface LibraryUpdateService {

    /** Checks every manga on the shelf once. Never throws for individual manga failures. */
    suspend fun checkLibrary(): LibraryUpdateReport
}
