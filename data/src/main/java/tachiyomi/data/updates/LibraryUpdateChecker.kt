package tachiyomi.data.updates

import app.shiori.sourcehost.api.ChapterDto
import app.shiori.sourcehost.api.SourceDto
import app.shiori.sourcehost.api.SourceHostApi
import kotlinx.serialization.json.JsonObject
import logcat.LogPriority
import mihon.core.common.extensions.EMPTY
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.interactor.ShouldUpdateDbChapter
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.chapter.service.ChapterRecognition
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.repository.MangaRepository
import kotlin.coroutines.cancellation.CancellationException

/**
 * One-shot library update check (T11).
 *
 * Flow per shelf manga, mirroring Komikku's `LibraryUpdateJob` but without notifications or a
 * background scheduler:
 *
 * 1. `SourceHostApi.mangaDetails` — the host's `getMangaUpdate(fetchDetails = true)`. A failure
 *    here is how "manga deleted from the source" / "network down" surfaces.
 * 2. `SourceHostApi.chapterList` — `getMangaUpdate(fetchChapters = true)`.
 * 3. Compare against `ChapterRepository` by URL (upstream's identity for a chapter row):
 *    - unknown URL  -> insert as **unread** (`read = false`, `lastPageRead = 0`)
 *    - known URL    -> update fields only when [ShouldUpdateDbChapter] says they changed,
 *                      never touching reading progress
 * 4. Stamp `lastUpdate`/`initialized` on the manga row.
 *
 * Failure isolation: every manga is wrapped individually. One broken extension, one dead
 * source or one network error never aborts the batch — it becomes a [MangaUpdateEntry] with a
 * non-success [MangaUpdateStatus] and the rest keep going.
 *
 * Idempotency: because matching is by URL and nothing is inserted twice, running the check
 * again immediately returns `newChapters = 0` and leaves the chapter table unchanged.
 *
 * The source is only ever reached through [SourceHostApi]; in the app that is
 * `RemoteSourceHost` over IPC, so the UI process never loads extension bytecode.
 */
class LibraryUpdateChecker(
    private val host: SourceHostApi,
    private val mangaRepository: MangaRepository,
    private val chapterRepository: ChapterRepository,
    private val shouldUpdateDbChapter: ShouldUpdateDbChapter = ShouldUpdateDbChapter(),
    private val nowProvider: () -> Long = System::currentTimeMillis,
) : LibraryUpdateService {

    override suspend fun checkLibrary(): LibraryUpdateReport {
        val startedAt = nowProvider()
        val library = mangaRepository.getFavorites()
        if (library.isEmpty()) {
            logcat(LogPriority.DEBUG) { "Library update: shelf is empty, nothing to check" }
            return LibraryUpdateReport(emptyList(), startedAt, nowProvider())
        }

        val sources = try {
            host.listSources()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Library update: extension host unavailable" }
            val reason = "extension host unavailable: ${e.message ?: e::class.simpleName}"
            return LibraryUpdateReport(
                entries = library.map {
                    entry(it, MangaUpdateStatus.SOURCE_UNAVAILABLE, error = reason)
                },
                startedAtMillis = startedAt,
                finishedAtMillis = nowProvider(),
            )
        }

        val sourcesById = sources.associateBy { it.id }
        logcat(LogPriority.DEBUG) {
            "Library update: checking ${library.size} manga(s) against ${sources.size} source(s)"
        }

        val entries = library.map { manga -> checkManga(manga, sourcesById) }

        val report = LibraryUpdateReport(entries, startedAt, nowProvider())
        logcat(LogPriority.INFO) {
            "Library update finished: checked=${report.mangaChecked} updated=${report.mangaUpdated} " +
                "newChapters=${report.newChapters} skipped=${report.skipped} failed=${report.failed}"
        }
        return report
    }

    private suspend fun checkManga(
        manga: Manga,
        sourcesById: Map<String, SourceDto>,
    ): MangaUpdateEntry {
        val sourceKey = manga.source.toString()
        if (sourcesById[sourceKey] == null) {
            return entry(
                manga,
                MangaUpdateStatus.SOURCE_UNAVAILABLE,
                error = "source $sourceKey is not installed (extension missing or failed to load)",
            )
        }

        return try {
            // getMangaUpdate(fetchDetails = true): also the cheapest way to detect a 404.
            host.mangaDetails(sourceKey, manga.url)

            // getMangaUpdate(fetchChapters = true)
            val remoteChapters = host.chapterList(sourceKey, manga.url)

            val now = nowProvider()
            val dbChapters = chapterRepository.getChapterByMangaId(manga.id)
            val dbByUrl = dbChapters.associateBy { it.url }
            val remoteUnique = remoteChapters.distinctBy { it.url }

            val newChapters = mutableListOf<Chapter>()
            val changedChapters = mutableListOf<ChapterUpdate>()

            remoteUnique.forEachIndexed { index, dto ->
                val chapterNumber = chapterNumber(manga, dto)
                val existing = dbByUrl[dto.url]
                if (existing == null) {
                    newChapters += Chapter(
                        id = -1,
                        mangaId = manga.id,
                        // New chapters always land unread, with no reading position.
                        read = false,
                        bookmark = false,
                        lastPageRead = 0,
                        dateFetch = now,
                        sourceOrder = index.toLong(),
                        url = dto.url,
                        name = dto.name,
                        dateUpload = dto.dateUpload,
                        chapterNumber = chapterNumber,
                        scanlator = dto.scanlator,
                        lastModifiedAt = now,
                        version = 0,
                        memo = JsonObject.EMPTY,
                    )
                } else {
                    val incoming = existing.copy(
                        sourceOrder = index.toLong(),
                        name = dto.name,
                        dateUpload = dto.dateUpload,
                        chapterNumber = chapterNumber,
                        scanlator = dto.scanlator,
                    )
                    if (shouldUpdateDbChapter.await(existing, incoming)) {
                        changedChapters += ChapterUpdate(
                            id = existing.id,
                            name = dto.name,
                            scanlator = dto.scanlator,
                            chapterNumber = chapterNumber,
                            dateUpload = dto.dateUpload,
                            sourceOrder = index.toLong(),
                        )
                    }
                }
            }

            if (newChapters.isNotEmpty()) {
                chapterRepository.addAll(newChapters)
            }
            if (changedChapters.isNotEmpty()) {
                chapterRepository.updateAll(changedChapters)
            }

            mangaRepository.update(
                MangaUpdate(
                    id = manga.id,
                    lastUpdate = now,
                    initialized = true,
                ),
            )

            val status = if (newChapters.isNotEmpty() || changedChapters.isNotEmpty()) {
                MangaUpdateStatus.UPDATED
            } else {
                MangaUpdateStatus.NO_CHANGES
            }
            entry(
                manga = manga,
                status = status,
                newChapters = newChapters.size,
                updatedChapters = changedChapters.size,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val status = classify(e)
            logcat(LogPriority.ERROR, e) {
                "Library update failed for manga ${manga.id} (${manga.url}) -> $status"
            }
            entry(manga, status, error = e.message ?: e::class.simpleName)
        }
    }

    private fun chapterNumber(manga: Manga, dto: ChapterDto): Double {
        val fromSource = dto.chapterNumber.toDouble().takeIf { it > -1.0 }
        return ChapterRecognition.parseChapterNumber(manga.title, dto.name, fromSource)
    }

    private fun entry(
        manga: Manga,
        status: MangaUpdateStatus,
        newChapters: Int = 0,
        updatedChapters: Int = 0,
        error: String? = null,
    ): MangaUpdateEntry = MangaUpdateEntry(
        mangaId = manga.id,
        sourceId = manga.source,
        title = manga.title,
        status = status,
        newChapters = newChapters,
        updatedChapters = updatedChapters,
        error = error,
    )

    /**
     * Turns a thrown source/host error into a coarse status. The distinction matters for the
     * UI ("manga removed from source" is actionable differently from "network timeout"), but it
     * is only ever based on the message the host already humanised — no HTTP internals leak here.
     */
    private fun classify(error: Throwable): MangaUpdateStatus {
        val message = buildString {
            var current: Throwable? = error
            while (current != null) {
                append(current.message ?: "")
                append(' ')
                current = current.cause
            }
        }.lowercase()

        val goneMarkers = listOf(
            "404",
            "not found",
            "no longer",
            "removed",
            "does not exist",
            "gone",
            "deleted",
        )
        return if (goneMarkers.any { message.contains(it) }) {
            MangaUpdateStatus.MANGA_GONE
        } else {
            MangaUpdateStatus.FAILED
        }
    }
}
