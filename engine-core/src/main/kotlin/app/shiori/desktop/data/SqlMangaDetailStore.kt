package app.shiori.desktop.data

import app.shiori.desktop.source.SourceKeys
import app.shiori.ui.data.MangaDetailStore
import app.shiori.ui.model.ChapterView
import app.shiori.ui.model.LibraryRemoval
import app.shiori.ui.model.MangaEdit
import app.shiori.ui.model.MangaStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import shiori.log.JvmLog
import shiori.log.JvmLogLevel
import tachiyomi.data.ShioriDataLayer
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.manga.model.CustomMangaInfo
import tachiyomi.domain.manga.model.MangaUpdate

/**
 * T24 — [MangaDetailStore] over the existing T3/T12 repositories (no new storage).
 *
 * Mapping (each one is upstream's own write path):
 *
 * | UI action | repository call | upstream equivalent |
 * |---|---|---|
 * | edit metadata | `CustomMangaRepository.set(CustomMangaInfo)` (`edits.json`) | `SetCustomMangaInfo` |
 * | reset metadata | `set` with all-null info (record removed) | `SetCustomMangaInfo` with empty info |
 * | chapter sort/filter | `MangaRepository.update(MangaUpdate(chapterFlags = …))` | `SetMangaChapterFlags` |
 * | batch mark read | `ChapterRepository.updateAll(ChapterUpdate(read = …))` | `MangaScreenModel.markChaptersRead` |
 * | remove data | `ChapterRepository.removeChaptersWithIds` + `DownloadEngine.remove` | `clearManga` / `deleteChapters` |
 *
 * The source columns (`og_title`, `og_author`, …) are never written here: an edit goes to the
 * separate custom-info record, which is exactly the "user override vs source data" split the task
 * asks for. A source refresh can therefore not clobber an edit, and an edit cannot corrupt the
 * source's own metadata.
 */
class SqlMangaDetailStore(
    private val data: ShioriDataLayer,
    /**
     * Deletes one chapter's downloaded files. The composition root passes
     * `DownloadEngine::remove`; tests that do not exercise downloads pass a recorder/no-op.
     * Kept as a function so this class does not depend on the download engine's lifecycle.
     */
    private val deleteDownloadedChapter: suspend (Long) -> Unit = {},
) : MangaDetailStore {

    private val mangaRepository = data.mangaRepository
    private val chapterRepository = data.chapterRepository
    private val customMangaRepository = data.customMangaRepository

    override suspend fun saveEdit(sourceId: String, mangaUrl: String, edit: MangaEdit) = withContext(Dispatchers.IO) {
        val mangaId = mangaIdOf(sourceId, mangaUrl) ?: return@withContext logNoRow("saveEdit")
        if (edit.isEmpty) {
            customMangaRepository.set(CustomMangaInfo(id = mangaId, title = null))
            return@withContext
        }
        customMangaRepository.set(
            CustomMangaInfo(
                id = mangaId,
                title = edit.title,
                author = edit.author,
                artist = edit.artist,
                thumbnailUrl = edit.thumbnailUrl,
                description = edit.description,
                genre = edit.genres,
                status = edit.status?.toUpstreamStatus(),
            ),
        )
    }

    override suspend fun clearEdit(sourceId: String, mangaUrl: String) = withContext(Dispatchers.IO) {
        val mangaId = mangaIdOf(sourceId, mangaUrl) ?: return@withContext logNoRow("clearEdit")
        customMangaRepository.set(CustomMangaInfo(id = mangaId, title = null))
    }

    override suspend fun saveChapterView(
        sourceId: String,
        mangaUrl: String,
        view: ChapterView,
    ) = withContext(Dispatchers.IO) {
        val manga = mangaOf(sourceId, mangaUrl) ?: return@withContext logNoRow("saveChapterView")
        val flags = ChapterFlags.encode(view, manga.chapterFlags)
        if (flags == manga.chapterFlags) return@withContext
        mangaRepository.update(MangaUpdate(id = manga.id, chapterFlags = flags))
    }

    override suspend fun setChaptersRead(
        sourceId: String,
        mangaUrl: String,
        chapterUrls: List<String>,
        read: Boolean,
    ): Int = withContext(Dispatchers.IO) {
        if (chapterUrls.isEmpty()) return@withContext 0
        val mangaId = mangaIdOf(sourceId, mangaUrl) ?: return@withContext 0
        val wanted = chapterUrls.toSet()
        val rows = chapterRepository.getChapterByMangaId(mangaId).filter { it.url in wanted }
        if (rows.isEmpty()) return@withContext 0
        chapterRepository.updateAll(rows.map { ChapterUpdate(id = it.id, read = read) })
        rows.size
    }

    override suspend fun removeMangaData(
        sourceId: String,
        mangaUrl: String,
        removal: LibraryRemoval,
    ) = withContext(Dispatchers.IO) {
        if (!removal.deleteChapters && !removal.deleteDownloads) return@withContext
        val mangaId = mangaIdOf(sourceId, mangaUrl) ?: return@withContext logNoRow("removeMangaData")
        val rows = chapterRepository.getChapterByMangaId(mangaId)

        if (removal.deleteDownloads) {
            rows.forEach { chapter ->
                runCatching { deleteDownloadedChapter(chapter.id) }
                    .onFailure { log("delete download ${chapter.id}", it) }
            }
        }
        if (removal.deleteChapters) {
            // The shelf row itself is NOT deleted here: LibraryStore.remove() clears `favorite`,
            // so reading history stays and re-adding the manga keeps its position.
            chapterRepository.removeChaptersWithIds(rows.map { it.id })
        }
    }

    private suspend fun mangaIdOf(sourceId: String, mangaUrl: String): Long? =
        mangaRepository.getMangaByUrlAndSourceId(mangaUrl, SourceKeys.of(sourceId))?.id

    private suspend fun mangaOf(sourceId: String, mangaUrl: String) =
        mangaRepository.getMangaByUrlAndSourceId(mangaUrl, SourceKeys.of(sourceId))

    private fun logNoRow(action: String) {
        JvmLog.log(
            JvmLogLevel.WARN.priority,
            "SqlMangaDetailStore",
            "$action skipped: the manga is not in the database yet (detail was never decorated)",
        )
    }

    private fun log(action: String, error: Throwable) {
        JvmLog.log(
            JvmLogLevel.ERROR.priority,
            "SqlMangaDetailStore",
            "$action failed: ${error::class.java.simpleName}: ${error.message}",
            error,
        )
    }
}

/** `MangaStatus` -> upstream `SManga` status code (the custom-info record stores the code). */
internal fun MangaStatus.toUpstreamStatus(): Long = when (this) {
    MangaStatus.UNKNOWN -> 0L
    MangaStatus.ONGOING -> 1L
    MangaStatus.COMPLETED -> 2L
    MangaStatus.LICENSED -> 3L
    MangaStatus.PUBLISHING_FINISHED -> 4L
    MangaStatus.CANCELLED -> 5L
    MangaStatus.ON_HIATUS -> 6L
}

/** Upstream `SManga` status code -> `MangaStatus` (unknown codes degrade to UNKNOWN). */
internal fun Long.toShioriStatus(): MangaStatus = when (this) {
    1L -> MangaStatus.ONGOING
    2L -> MangaStatus.COMPLETED
    3L -> MangaStatus.LICENSED
    4L -> MangaStatus.PUBLISHING_FINISHED
    5L -> MangaStatus.CANCELLED
    6L -> MangaStatus.ON_HIATUS
    else -> MangaStatus.UNKNOWN
}

