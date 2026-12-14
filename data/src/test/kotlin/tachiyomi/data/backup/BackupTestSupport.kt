package tachiyomi.data.backup

import eu.kanade.tachiyomi.source.model.UpdateStrategy
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import tachiyomi.data.ShioriDataLayer
import tachiyomi.data.TestFixtures
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.manga.model.CustomMangaInfo
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import java.io.File
import java.util.Date

/**
 * Shared fixtures for the T25 backup tests.
 *
 * Everything goes through the real SQLDelight/JDBC database, the real JSON preference store and
 * the real `edits.json` repository — the point of these tests is that a backup can be produced from
 * and restored into an actual data directory, not from an in-memory model.
 */
internal object BackupTestSupport {

    const val APP_VERSION = "1.0.0-test"

    const val SOURCE_ID = 7L
    const val ONE_PIECE_URL = "https://example.com/manga/one-piece"
    const val NARUTO_URL = "https://example.com/manga/naruto"
    const val NON_LIBRARY_URL = "https://example.com/manga/read-but-not-in-library"

    const val CATEGORY_FOLLOWING = "在追"
    const val CATEGORY_FINISHED = "已完结"

    const val PREF_BOOLEAN = "t25.test.boolean"
    const val PREF_STRING = "t25.test.string"
    const val PREF_LONG = "t25.test.long"
    const val PREF_CURRENT_ONLY = "t25.test.current-only"

    fun open(dir: File): ShioriDataLayer {
        TestFixtures.ensureInjekt()
        return TestFixtures.openDataLayer(dir)
    }

    fun manga(
        url: String,
        title: String,
        favorite: Boolean = true,
        source: Long = SOURCE_ID,
        author: String? = "测试作者",
        genre: List<String> = listOf("冒险", "热血"),
        status: Long = 1,
        memo: JsonObject = JsonObject(emptyMap()),
    ) = Manga(
        id = -1,
        source = source,
        favorite = favorite,
        lastUpdate = 1_700_000_000_000,
        nextUpdate = 1_700_100_000_000,
        fetchInterval = 1234,
        dateAdded = 1_690_000_000_000,
        viewerFlags = 2,
        chapterFlags = 3,
        coverLastModified = 171,
        url = url,
        ogTitle = title,
        ogArtist = "测试画师",
        ogAuthor = author,
        ogThumbnailUrl = "https://example.com/cover/${url.substringAfterLast('/')}.jpg",
        ogDescription = "由源提供的简介",
        ogGenre = genre,
        ogStatus = status,
        updateStrategy = UpdateStrategy.ONLY_FETCH_ONCE,
        initialized = true,
        lastModifiedAt = 0,
        favoriteModifiedAt = null,
        version = 0,
        notes = "",
        memo = memo,
    )

    fun chapter(
        mangaId: Long,
        url: String,
        name: String,
        number: Double = 1.0,
        read: Boolean = false,
        bookmark: Boolean = false,
        lastPageRead: Long = 0,
    ) = Chapter(
        id = -1,
        mangaId = mangaId,
        read = read,
        bookmark = bookmark,
        lastPageRead = lastPageRead,
        dateFetch = 1_700_000_050_000,
        sourceOrder = number.toLong(),
        url = url,
        name = name,
        dateUpload = 1_690_000_000_000,
        chapterNumber = number,
        scanlator = "测试汉化组",
        lastModifiedAt = 0,
        version = 0,
        memo = buildJsonObject { put("pages", 18) },
    )

    data class SeededLibrary(
        val onePieceId: Long,
        val narutoId: Long,
        val nonLibraryId: Long,
        val followingId: Long,
        val finishedId: Long,
        val onePieceChapterUrls: List<String>,
    )

    /**
     * Two shelf mangas, one history-only manga, two categories, reading progress, history,
     * metadata edits, filtered scanlators, notes/memo and three preferences.
     */
    suspend fun seed(layer: ShioriDataLayer): SeededLibrary {
        val mangaRepo = layer.mangaRepository
        val chapterRepo = layer.chapterRepository
        val historyRepo = layer.historyRepository
        val categoryRepo = layer.categoryRepository

        val inserted = mangaRepo.insertNetworkManga(
            listOf(
                manga(ONE_PIECE_URL, "海贼王"),
                manga(NARUTO_URL, "火影忍者"),
                manga(NON_LIBRARY_URL, "看过但未入架", favorite = false),
            ),
        )
        val onePiece = inserted.first { it.url == ONE_PIECE_URL }
        val naruto = inserted.first { it.url == NARUTO_URL }
        val nonLibrary = inserted.first { it.url == NON_LIBRARY_URL }

        val onePieceChapters = listOf(
            chapter(onePiece.id, "$ONE_PIECE_URL/chapter/1", "第 1 话", number = 1.0),
            chapter(onePiece.id, "$ONE_PIECE_URL/chapter/2", "第 2 话", number = 2.0),
        )
        val narutoChapters = listOf(
            chapter(naruto.id, "$NARUTO_URL/chapter/1", "第 1 话", number = 1.0),
        )
        val nonLibraryChapters = listOf(
            chapter(nonLibrary.id, "$NON_LIBRARY_URL/chapter/1", "第 1 话", number = 1.0),
        )
        val allChapters = chapterRepo.addAll(onePieceChapters + narutoChapters + nonLibraryChapters)
            .associateBy { it.url }

        val onePieceChapter = allChapters.getValue("$ONE_PIECE_URL/chapter/1")
        chapterRepo.update(
            ChapterUpdate(id = onePieceChapter.id, read = true, lastPageRead = 12, bookmark = true),
        )
        val narutoChapter = allChapters.getValue("$NARUTO_URL/chapter/1")
        chapterRepo.update(ChapterUpdate(id = narutoChapter.id, read = true, lastPageRead = 3))
        val nonLibraryChapter = allChapters.getValue("$NON_LIBRARY_URL/chapter/1")
        chapterRepo.update(ChapterUpdate(id = nonLibraryChapter.id, read = true, lastPageRead = 7))

        historyRepo.upsertHistory(
            HistoryUpdate(onePieceChapter.id, Date(1_700_000_000_000), sessionReadDuration = 301),
        )
        historyRepo.upsertHistory(
            HistoryUpdate(nonLibraryChapter.id, Date(1_700_000_100_000), sessionReadDuration = 55),
        )

        val followingId = categoryRepo.insert(
            Category(id = 0, name = CATEGORY_FOLLOWING, order = 1, flags = 0, hidden = false),
        )
        val finishedId = categoryRepo.insert(
            Category(id = 0, name = CATEGORY_FINISHED, order = 2, flags = 4, hidden = true),
        )
        mangaRepo.setMangaCategories(onePiece.id, listOf(followingId, finishedId))
        mangaRepo.setMangaCategories(naruto.id, listOf(followingId))

        mangaRepo.update(
            MangaUpdate(
                id = onePiece.id,
                notes = "第一卷备注",
                memo = buildJsonObject { put("userNote", "memo 也要备份") },
            ),
        )
        layer.database.mangasQueries.updateFilteredScanlators("测试汉化组", onePiece.id)

        layer.customMangaEdits.set(
            CustomMangaInfo(
                id = onePiece.id,
                title = "航海王（自定义）",
                author = "尾田荣一郎（自定义）",
            ),
        )
        layer.customMangaEdits.set(
            CustomMangaInfo(id = nonLibrary.id, title = null, description = "用户写过的简介"),
        )

        layer.preferences.getBoolean(PREF_BOOLEAN, false).set(true)
        layer.preferences.getString(PREF_STRING, "").set("backup-value")
        layer.preferences.getLong(PREF_LONG, 0L).set(42L)

        return SeededLibrary(
            onePieceId = onePiece.id,
            narutoId = naruto.id,
            nonLibraryId = nonLibrary.id,
            followingId = followingId,
            finishedId = finishedId,
            onePieceChapterUrls = onePieceChapters.map { it.url },
        )
    }

    /** Counts read straight from the covered tables, independent of the backup code. */
    data class DbCounts(
        val mangas: Int,
        val chapters: Int,
        val categories: Int,
        val links: Int,
        val history: Int,
        val edits: Int,
        val preferences: Int,
    )

    fun counts(layer: ShioriDataLayer): DbCounts = DbCounts(
        mangas = layer.database.mangasQueries.getAllManga().executeAsList().size,
        chapters = layer.database.chaptersQueries.getAllChapters().executeAsList().size,
        categories = layer.database.categoriesQueries.getCategoriesForBackup().executeAsList().size,
        links = layer.database.mangas_categoriesQueries.getAllMangasCategories().executeAsList().size,
        history = layer.database.historyQueries.getAllHistory().executeAsList().size,
        edits = layer.customMangaEdits.snapshot().size,
        preferences = layer.preferences.snapshot().size,
    )

    fun deleteDataFiles(dataDir: File) {
        listOf(
            "databases/shiori.db",
            "databases/shiori.db-wal",
            "databases/shiori.db-shm",
            "config/preferences.json",
            "custom/edits.json",
        ).forEach { relative -> File(dataDir, relative).delete() }
    }

    /**
     * Canonical dump of everything the backup covers, used to prove "unchanged" after a refused or
     * rolled-back import. Row ids and the sync bookkeeping columns are included on purpose: a
     * half-applied import would shift them.
     */
    fun rawSnapshot(layer: ShioriDataLayer): String = buildString {
        layer.database.mangasQueries.getAllManga().executeAsList()
            .sortedBy { it._id }
            .forEach { m ->
                appendLine(
                    "manga|${m._id}|${m.source}|${m.url}|${m.artist}|${m.author}|${m.description}|" +
                        "${m.genre}|${m.title}|${m.status}|${m.thumbnail_url}|${m.favorite}|" +
                        "${m.last_update}|${m.next_update}|${m.initialized}|${m.viewer}|" +
                        "${m.chapter_flags}|${m.cover_last_modified}|${m.date_added}|" +
                        "${m.filtered_scanlators}|${m.update_strategy}|${m.calculate_interval}|" +
                        "${m.notes}|${m.memo}",
                )
            }
        layer.database.chaptersQueries.getAllChapters().executeAsList()
            .sortedBy { it._id }
            .forEach { c ->
                appendLine(
                    "chapter|${c._id}|${c.manga_id}|${c.url}|${c.name}|${c.scanlator}|${c.read}|" +
                        "${c.bookmark}|${c.last_page_read}|${c.chapter_number}|${c.source_order}|" +
                        "${c.date_fetch}|${c.date_upload}|${c.memo}",
                )
            }
        layer.database.categoriesQueries.getCategoriesForBackup().executeAsList()
            .sortedBy { it._id }
            .forEach { c -> appendLine("category|${c._id}|${c.name}|${c.sort}|${c.flags}|${c.hidden}") }
        layer.database.mangas_categoriesQueries.getAllMangasCategories().executeAsList()
            .sortedWith(compareBy({ it.manga_id }, { it.category_id }))
            .forEach { l -> appendLine("link|${l.manga_id}|${l.category_id}") }
        layer.database.historyQueries.getAllHistory().executeAsList()
            .sortedBy { it.chapter_id }
            .forEach { h -> appendLine("history|${h.chapter_id}|${h.last_read?.time}|${h.time_read}") }
        appendLine("preferences|" + layer.preferences.snapshot())
        appendLine("edits|" + layer.customMangaEdits.snapshot().toSortedMap())
    }
}
