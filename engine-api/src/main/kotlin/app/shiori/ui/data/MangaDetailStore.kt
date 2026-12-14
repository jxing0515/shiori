package app.shiori.ui.data

import app.shiori.ui.model.ChapterView
import app.shiori.ui.model.LibraryRemoval
import app.shiori.ui.model.MangaEdit

/**
 * T24 — the write side of the manga detail page.
 *
 * `:ui-shiori` cannot depend on `:data`/`:domain`, so the detail page's actions go through this
 * seam; `:desktop` implements it over the existing repositories (no new storage is invented):
 *
 *  - [saveEdit] / [clearEdit] -> `CustomMangaRepository` (`edits.json`, upstream `CustomMangaInfo`),
 *    the same record Komikku reads back through `Manga.title/author/...`. The source's own
 *    `og_*` columns are never written, so a source refresh cannot clobber the user's values and
 *    the user's values cannot overwrite the source's;
 *  - [saveChapterView] -> `MangaRepository.update(MangaUpdate(chapterFlags = ...))`, upstream's
 *    per-manga chapter sort/filter storage;
 *  - [setChaptersRead] -> `ChapterRepository.updateAll(ChapterUpdate(read = ...))` — the reader's
 *    own read flag, so a batch mark is the same fact the reader writes and the library badge reads;
 *  - [removeMangaData] -> optional `ChapterRepository.removeChaptersWithIds` and download-engine
 *    deletion, mirroring upstream `ClearMangaDialog`.
 *
 * Every method has a safe default so previews and UI tests can pass [NoOp] (or the in-memory
 * [InMemoryMangaDetailStore]) without a database. The screen always calls
 * `LibraryStore.remove(...)` itself for the "leave the shelf" part, so the shelf flow refreshes
 * even when this seam is the no-op implementation.
 */
interface MangaDetailStore {

    /** Persists the user's overrides. A blank/`null` field means "use the source value". */
    suspend fun saveEdit(sourceId: String, mangaUrl: String, edit: MangaEdit) = Unit

    /** Drops every override; the detail page shows the source values again. */
    suspend fun clearEdit(sourceId: String, mangaUrl: String) = Unit

    /** Persists the chapter list view (sort + unread filter) for this manga. */
    suspend fun saveChapterView(sourceId: String, mangaUrl: String, view: ChapterView) = Unit

    /**
     * Batch-marks [chapterUrls] read/unread through `ChapterRepository`.
     *
     * @return how many chapter rows actually changed (urls the database does not know are skipped).
     */
    suspend fun setChaptersRead(
        sourceId: String,
        mangaUrl: String,
        chapterUrls: List<String>,
        read: Boolean,
    ): Int = 0

    /** Optional teardown when the manga leaves the library. Only runs what [removal] asks for. */
    suspend fun removeMangaData(sourceId: String, mangaUrl: String, removal: LibraryRemoval) = Unit

    companion object {
        /** Previews / screens without a data layer. Never pretends something was written. */
        val NoOp: MangaDetailStore = object : MangaDetailStore {}
    }
}

/**
 * In-memory implementation for previews and UI tests (the same role `DemoLibraryStore` plays for
 * the shelf). It keeps what was written so a test can verify the call and re-read the state, but
 * it never pretends to be the production store.
 */
class InMemoryMangaDetailStore : MangaDetailStore {

    private val edits = mutableMapOf<String, MangaEdit>()
    private val chapterViews = mutableMapOf<String, ChapterView>()
    private val readOverrides = mutableMapOf<String, Boolean>()
    private val removals = mutableListOf<RemovalRecord>()

    /** chapter URLs passed to [setChaptersRead], newest last. */
    val readCalls = mutableListOf<ReadCall>()

    /** Removal requests, newest last. */
    val removalCalls: List<RemovalRecord> get() = removals.toList()

    override suspend fun saveEdit(sourceId: String, mangaUrl: String, edit: MangaEdit) {
        if (edit.isEmpty) {
            edits.remove(key(sourceId, mangaUrl))
        } else {
            edits[key(sourceId, mangaUrl)] = edit
        }
    }

    override suspend fun clearEdit(sourceId: String, mangaUrl: String) {
        edits.remove(key(sourceId, mangaUrl))
    }

    override suspend fun saveChapterView(sourceId: String, mangaUrl: String, view: ChapterView) {
        chapterViews[key(sourceId, mangaUrl)] = view
    }

    override suspend fun setChaptersRead(
        sourceId: String,
        mangaUrl: String,
        chapterUrls: List<String>,
        read: Boolean,
    ): Int {
        readCalls += ReadCall(sourceId, mangaUrl, chapterUrls.toList(), read)
        chapterUrls.forEach { readOverrides[chapterKey(sourceId, mangaUrl, it)] = read }
        return chapterUrls.size
    }

    override suspend fun removeMangaData(sourceId: String, mangaUrl: String, removal: LibraryRemoval) {
        removals += RemovalRecord(sourceId, mangaUrl, removal)
    }

    fun edit(sourceId: String, mangaUrl: String): MangaEdit =
        edits[key(sourceId, mangaUrl)] ?: MangaEdit()

    fun chapterView(sourceId: String, mangaUrl: String): ChapterView =
        chapterViews[key(sourceId, mangaUrl)] ?: ChapterView()

    /** Last batch-read flag written for [chapterUrl], or `null` when untouched. */
    fun readState(sourceId: String, mangaUrl: String, chapterUrl: String): Boolean? =
        readOverrides[chapterKey(sourceId, mangaUrl, chapterUrl)]

    data class ReadCall(
        val sourceId: String,
        val mangaUrl: String,
        val chapterUrls: List<String>,
        val read: Boolean,
    )

    data class RemovalRecord(
        val sourceId: String,
        val mangaUrl: String,
        val removal: LibraryRemoval,
    )

    private fun key(sourceId: String, mangaUrl: String) = "$sourceId\u0000$mangaUrl"

    private fun chapterKey(sourceId: String, mangaUrl: String, chapterUrl: String) =
        "$sourceId\u0000$mangaUrl\u0000$chapterUrl"
}
