package app.shiori.desktop.reader

import app.shiori.desktop.data.ChapterFlags
import app.shiori.desktop.data.toShioriStatus
import app.shiori.ui.model.ChapterView
import app.shiori.ui.model.ChapterItem
import app.shiori.ui.model.MangaDetails
import app.shiori.ui.model.MangaEdit
import app.shiori.ui.model.MangaSummary
import app.shiori.ui.model.withEdit
import app.shiori.ui.reader.ReadingDirection
import app.shiori.ui.reader.ReadingMode
import app.shiori.ui.reader.ReaderDisplayMode
import app.shiori.ui.reader.ReaderProgress
import app.shiori.ui.reader.ReaderProgressStore
import app.shiori.ui.reader.ReaderSettings
import app.shiori.ui.settings.SettingsKeys
import app.shiori.ui.settings.TapZoneMode
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import mihon.core.common.extensions.EMPTY
import tachiyomi.data.ShioriDataLayer
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.manga.model.CustomMangaInfo
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import java.util.Date

/**
 * Reader <-> Komikku data layer bridge (T5).
 *
 * Implements the UI seam [ReaderProgressStore] on top of the T3 repositories, so reading progress
 * is part of the same database as the library:
 *
 *  - page position and read flag -> `ChapterRepository.update(ChapterUpdate(lastPageRead, read))`
 *    (exactly the columns upstream's reader writes);
 *  - "what did I read last" -> `HistoryRepository.upsertHistory(HistoryUpdate(...))`;
 *  - reading mode / direction / zoom -> `JvmPreferenceStore` (`preferences.json`).
 *
 * It also mirrors the catalogue's manga+chapters into the database on first detail load
 * ([decorate]); the demo catalogue is not persisted otherwise, and a chapter row must exist
 * before a page position can be stored for it.
 *
 * T6 replaces only the page source and the catalogue binding: this bridge stays as-is because a
 * real source produces the same [MangaDetails]/[ChapterItem] shape.
 */
class ReaderDataBridge(
    private val data: ShioriDataLayer,
    /**
     * Maps a Shiori source id to the database `Manga.source` value.
     *
     * Default: a stable FNV-1a hash (enough for the demo catalogue, which has no upstream source
     * rows). T6 passes `SourceManager`-style resolution here so real mangas share the same
     * `source` id as the rest of the app — the single wiring point that must change.
     */
    private val sourceKey: (String) -> Long = { sourceKeyOf(it) },
) : ReaderProgressStore {

    private val mangaRepository = data.mangaRepository
    private val chapterRepository = data.chapterRepository
    private val historyRepository = data.historyRepository
    /** T24: the user's metadata overrides (upstream `CustomMangaRepository`, `edits.json`). */
    private val customMangaRepository = data.customMangaRepository
    private val preferences = data.preferences

    // T15: these are the same keys the settings page writes (app.shiori.ui.settings.SettingsKeys).
    // T79: the stored value is one of the six `ReaderDisplayMode` keys; the legacy Compose reader
    // still receives its two-viewer `ReadingMode` + `ReadingDirection` pair in `loadSettings`.
    private val modePreference =
        preferences.getString(SettingsKeys.READER_MODE, ReaderDisplayMode.RIGHT_TO_LEFT.key)
    private val zoomPreference = preferences.getFloat(SettingsKeys.READER_ZOOM, 1f)
    private val maxZoomPreference =
        preferences.getFloat(SettingsKeys.READER_MAX_ZOOM, SettingsKeys.DEFAULT_MAX_ZOOM)
    private val tapZonePreference =
        preferences.getString(SettingsKeys.READER_TAP_ZONE, TapZoneMode.THIRDS.key)

    /**
     * T35: 无痕模式 (upstream `BasePreferences.incognitoMode()`).
     *
     * The reader itself stays unchanged: it always reports the position through
     * [saveProgress], and this bridge is where the three upstream write paths are gated —
     * `Chapter.read`, `Chapter.lastPageRead` and the `history` row. The preference is read on
     * every write, so flipping the More-tab switch applies to the next page turn.
     */
    private val incognitoModePreference =
        preferences.getBoolean(SettingsKeys.INCOGNITO_MODE, false)

    // --- ReaderProgressStore -----------------------------------------------------------

    override suspend fun loadProgress(
        sourceId: String,
        mangaUrl: String,
        chapterUrl: String,
    ): ReaderProgress? = withContext(Dispatchers.IO) {
        val mangaId = mangaIdOf(sourceId, mangaUrl) ?: return@withContext null
        val chapter = chapterRepository.getChapterByUrlAndMangaId(chapterUrl, mangaId)
            ?: return@withContext null
        if (chapter.lastPageRead <= 0L) return@withContext null
        ReaderProgress(
            sourceId = sourceId,
            mangaUrl = mangaUrl,
            chapterUrl = chapterUrl,
            pageIndex = chapter.lastPageRead.toInt(),
            pageCount = 0,
        )
    }

    override suspend fun saveProgress(progress: ReaderProgress) = withContext(Dispatchers.IO) {
        // T35: 无痕模式 — none of the three reading records is written. The reader keeps its
        // in-session position; reopening the chapter restores the last *non-incognito* position,
        // exactly like upstream's reader in incognito mode.
        if (incognitoModePreference.get()) return@withContext

        val mangaId = mangaIdOf(progress.sourceId, progress.mangaUrl) ?: return@withContext
        val chapter = chapterRepository.getChapterByUrlAndMangaId(progress.chapterUrl, mangaId)
            ?: return@withContext

        val reachedEnd = progress.pageCount > 0 && progress.pageIndex >= progress.pageCount - 1
        chapterRepository.update(
            ChapterUpdate(
                id = chapter.id,
                lastPageRead = progress.pageIndex.toLong(),
                // `null` = leave the flag untouched: only ever mark read, never un-read.
                read = if (reachedEnd) true else null,
            ),
        )
        historyRepository.upsertHistory(
            HistoryUpdate(
                chapterId = chapter.id,
                readAt = Date(progress.updatedAt),
                sessionReadDuration = 1,
            ),
        )
    }

    override suspend fun loadSettings(): ReaderSettings = withContext(Dispatchers.IO) {
        val maxZoom = maxZoomPreference.get()
            .coerceIn(MIN_ZOOM, SettingsKeys.MAX_MAX_ZOOM)
        val displayMode = ReaderDisplayMode.fromKey(modePreference.get())
        ReaderSettings(
            // The Compose reader has two viewers; the six-mode preference maps onto them here.
            mode = displayMode.toLegacyReadingMode(),
            direction = displayMode.direction,
            zoom = zoomPreference.get().coerceIn(MIN_ZOOM, maxZoom),
            maxZoom = maxZoom,
            tapZone = TapZoneMode.fromKey(tapZonePreference.get()),
        )
    }

    override suspend fun saveSettings(settings: ReaderSettings) = withContext(Dispatchers.IO) {
        val maxZoom = settings.maxZoom.coerceIn(MIN_ZOOM, SettingsKeys.MAX_MAX_ZOOM)
        modePreference.set(displayModeOf(settings.mode, settings.direction).key)
        zoomPreference.set(settings.zoom.coerceIn(MIN_ZOOM, maxZoom))
        // The reader only reads these two; writing them back keeps the value when a reader
        // toggle round-trips the whole settings object.
        maxZoomPreference.set(maxZoom)
        tapZonePreference.set(settings.tapZone.key)
    }

    /**
     * The inverse of [ReaderDisplayMode.toLegacyReadingMode]: the two-viewer pair the Compose
     * reader holds maps back onto the six-mode preference without inventing a third value.
     */
    private fun displayModeOf(mode: ReadingMode, direction: ReadingDirection): ReaderDisplayMode =
        if (mode == ReadingMode.CONTINUOUS) {
            ReaderDisplayMode.WEBTOON
        } else if (direction == ReadingDirection.RIGHT_TO_LEFT) {
            ReaderDisplayMode.RIGHT_TO_LEFT
        } else {
            ReaderDisplayMode.LEFT_TO_RIGHT
        }

    // --- catalogue decoration ------------------------------------------------------------

    /**
     * Ensures the manga + its chapters exist in the database, then returns the same details with
     * stored read flags / page positions and [MangaDetails.lastReadChapterUrl] filled in.
     *
     * Idempotent: repeated detail loads insert nothing new (chapters are matched by URL, which is
     * also how upstream avoids duplicate chapter rows).
     */
    suspend fun decorate(details: MangaDetails): MangaDetails = withContext(Dispatchers.IO) {
        val mangaId = ensureManga(details.manga)

        val existing = chapterRepository.getChapterByMangaId(mangaId)
        val existingUrls = existing.mapTo(mutableSetOf()) { it.url }
        val missing = details.chapters.withIndex()
            .filter { (_, chapter) -> chapter.url !in existingUrls }
            .map { (index, chapter) -> chapter.toChapter(mangaId, index.toLong()) }
        if (missing.isNotEmpty()) {
            chapterRepository.addAll(missing)
        }

        val rowsByUrl = chapterRepository.getChapterByMangaId(mangaId).associateBy { it.url }
        val chapters = details.chapters.map { item ->
            val row = rowsByUrl[item.url] ?: return@map item
            item.copy(
                read = row.read,
                lastPageRead = row.lastPageRead.toInt(),
            )
        }

        val urlByChapterId = rowsByUrl.values.associate { it.id to it.url }
        val latestReadUrl = historyRepository.getHistoryByMangaId(mangaId)
            .sortedByDescending { it.readAt?.time ?: 0L }
            .firstNotNullOfOrNull { history -> urlByChapterId[history.chapterId] }

        // T24: overlay the user's overrides on the source-provided summary. `sourceManga` keeps
        // the source's own values (`og_*` / the extension DTO), so the edit dialog can show what
        // the source says and "恢复源数据" is a plain copy — no source data is ever destroyed.
        val storedRow = mangaRepository.getMangaByUrlAndSourceId(details.manga.url, sourceKey(details.manga.sourceId))
        val edit = customMangaRepository.get(mangaId).toMangaEdit()
        val sourceSummary = details.manga
        val effective = sourceSummary.withEdit(edit)

        details.copy(
            manga = effective.copy(chapterCount = chapters.size),
            chapters = chapters,
            lastReadChapterUrl = latestReadUrl,
            edit = edit,
            sourceManga = sourceSummary,
            chapterView = storedRow?.let { ChapterFlags.decode(it.chapterFlags) } ?: ChapterView(),
        )
    }

    /** (chapter url, 0-based page) of the most recent history entry, if any. */
    suspend fun lastReadPosition(sourceId: String, mangaUrl: String): Pair<String, Int>? =
        withContext(Dispatchers.IO) {
            val mangaId = mangaIdOf(sourceId, mangaUrl) ?: return@withContext null
            val chapters = chapterRepository.getChapterByMangaId(mangaId).associateBy { it.id }
            historyRepository.getHistoryByMangaId(mangaId)
                .sortedByDescending { it.readAt?.time ?: 0L }
                .firstNotNullOfOrNull { history ->
                    chapters[history.chapterId]?.let { it.url to it.lastPageRead.toInt() }
                }
        }

    private suspend fun mangaIdOf(sourceId: String, mangaUrl: String): Long? =
        mangaRepository.getMangaByUrlAndSourceId(mangaUrl, sourceKey(sourceId))?.id

    // --- T79: per-work reading mode (`mangas.viewer`) -------------------------------------

    /**
     * The work's own mode, or `null` when the manga has no database row yet (a catalogue entry the
     * detail page never decorated). `viewer = 0` is not `null`: it means "inherit the default",
     * which is a real stored state and the reason the two are different types.
     */
    suspend fun mangaDisplayMode(sourceId: String, mangaUrl: String): ReaderDisplayMode? =
        withContext(Dispatchers.IO) {
            val manga = mangaRepository.getMangaByUrlAndSourceId(mangaUrl, sourceKey(sourceId))
                ?: return@withContext null
            // `viewer = 0` is DEFAULT; anything else is the work's own choice.
            ReaderDisplayMode.fromFlagValue(manga.viewerFlags.toInt() and ReaderDisplayMode.VIEWER_MASK)
        }

    /**
     * Writes the work's mode into `mangas.viewer` (the upstream column, same number a Komikku
     * backup carries) and reads it back.
     *
     * Only the mode bits are replaced: anything else already in the column — `ReaderOrientation`
     * bits written by an imported backup — is preserved, so switching modes never resets the
     * rotation preference of that work.
     *
     * @return the stored mode, or `null` when the manga has no row (nothing was written).
     */
    suspend fun setMangaDisplayMode(
        sourceId: String,
        mangaUrl: String,
        mode: ReaderDisplayMode,
    ): ReaderDisplayMode? = withContext(Dispatchers.IO) {
        val manga = mangaRepository.getMangaByUrlAndSourceId(mangaUrl, sourceKey(sourceId))
            ?: return@withContext null
        val preserved = manga.viewerFlags and ReaderDisplayMode.VIEWER_MASK.toLong().inv()
        mangaRepository.update(
            MangaUpdate(
                id = manga.id,
                viewerFlags = preserved or mode.flagValue.toLong(),
            ),
        )
        val stored = mangaRepository.getMangaByUrlAndSourceId(mangaUrl, sourceKey(sourceId))
            ?: return@withContext null
        ReaderDisplayMode.fromFlagValue(stored.viewerFlags.toInt() and ReaderDisplayMode.VIEWER_MASK)
    }

    private suspend fun ensureManga(summary: MangaSummary): Long {
        val key = sourceKey(summary.sourceId)
        mangaRepository.getMangaByUrlAndSourceId(summary.url, key)?.let { return it.id }
        val inserted = mangaRepository.insertNetworkManga(
            listOf(summary.toManga(key)),
            updateInfo = false,
        )
        inserted.singleOrNull()?.let { return it.id }
        return mangaRepository.getMangaByUrlAndSourceId(summary.url, key)?.id ?: -1L
    }

    companion object {
        private const val MIN_ZOOM = 1f
        private const val MAX_ZOOM = 4f

        /**
         * Stable 64-bit key for a Shiori source id (`"demo.mangadex"`, later the extension's
         * source id) — the database column is `Manga.source: Long`, like upstream's
         * `SourceManager.getOrCreateSourceId`.
         *
         * FNV-1a keeps it deterministic across runs and non-negative so it can be used as a
         * primary-ish key without colliding with upstream's negative "local source" ids.
         */
        fun sourceKeyOf(sourceId: String): Long {
            var hash = -0x340d631b7bdddcdbL // FNV-1a 64 offset basis
            for (char in sourceId) {
                hash = hash xor char.code.toLong()
                hash *= 0x100000001b3L
            }
            return hash and Long.MAX_VALUE
        }
    }
}

// --- mappings -----------------------------------------------------------------------------

/**
 * T24: upstream `CustomMangaInfo` -> the UI's [MangaEdit].
 *
 * Blank strings become `null` ("no override"): the edit dialog never writes blanks, but
 * `edits.json` from an older/other client could contain them, and a blank title must not replace
 * the source title.
 */
internal fun CustomMangaInfo?.toMangaEdit(): MangaEdit {
    if (this == null) return MangaEdit()
    fun nonBlank(value: String?): String? = value?.takeIf { it.isNotBlank() }
    return MangaEdit(
        title = nonBlank(title),
        author = nonBlank(author),
        artist = nonBlank(artist),
        thumbnailUrl = nonBlank(thumbnailUrl),
        description = nonBlank(description),
        genres = genre?.takeIf { it.isNotEmpty() },
        status = status?.toShioriStatus(),
    )
}

internal fun MangaSummary.toManga(sourceKey: Long): Manga = Manga(
    id = -1,
    source = sourceKey,
    favorite = false,
    lastUpdate = 0,
    nextUpdate = 0,
    fetchInterval = 0,
    dateAdded = System.currentTimeMillis(),
    viewerFlags = 0,
    chapterFlags = 0,
    coverLastModified = 0,
    url = url,
    ogTitle = title,
    ogArtist = artist,
    ogAuthor = author,
    ogThumbnailUrl = thumbnailUrl,
    ogDescription = description,
    ogGenre = genres,
    ogStatus = status.ordinal.toLong(),
    updateStrategy = UpdateStrategy.ALWAYS_UPDATE,
    initialized = true,
    lastModifiedAt = 0,
    favoriteModifiedAt = null,
    version = 0,
    notes = "",
    memo = JsonObject.EMPTY,
)

internal fun ChapterItem.toChapter(mangaId: Long, sourceOrder: Long): Chapter = Chapter(
    id = -1,
    mangaId = mangaId,
    read = read,
    bookmark = bookmark,
    lastPageRead = lastPageRead.toLong(),
    dateFetch = 0,
    sourceOrder = sourceOrder,
    url = url,
    name = name,
    dateUpload = uploadedAt,
    chapterNumber = chapterNumber?.toDouble() ?: -1.0,
    scanlator = scanlator,
    lastModifiedAt = 0,
    version = 0,
    memo = JsonObject.EMPTY,
)

