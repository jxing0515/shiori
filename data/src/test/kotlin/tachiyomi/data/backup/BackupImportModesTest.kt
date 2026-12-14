package tachiyomi.data.backup

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.data.ShioriDataLayer
import tachiyomi.data.backup.BackupTestSupport.APP_VERSION
import tachiyomi.data.backup.BackupTestSupport.CATEGORY_FINISHED
import tachiyomi.data.backup.BackupTestSupport.CATEGORY_FOLLOWING
import tachiyomi.data.backup.BackupTestSupport.NARUTO_URL
import tachiyomi.data.backup.BackupTestSupport.NON_LIBRARY_URL
import tachiyomi.data.backup.BackupTestSupport.ONE_PIECE_URL
import tachiyomi.data.backup.BackupTestSupport.PREF_BOOLEAN
import tachiyomi.data.backup.BackupTestSupport.PREF_CURRENT_ONLY
import tachiyomi.data.backup.BackupTestSupport.PREF_LONG
import tachiyomi.data.backup.BackupTestSupport.PREF_STRING
import tachiyomi.data.backup.BackupTestSupport.SOURCE_ID
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.manga.model.CustomMangaInfo
import tachiyomi.domain.manga.model.MangaUpdate
import java.io.File
import java.util.Date

/**
 * T25 acceptance for the two import modes.
 *
 * The "current" database deliberately differs from the backup in every covered dimension:
 * manga metadata, chapters, categories/flags, history values, metadata edits and preferences.
 * Merge must keep all of it; overwrite must replace all of it.
 */
class BackupImportModesTest {

    @Test
    fun `merge keeps existing data and only fills the gaps`(@TempDir dir: File) = runBlocking {
        val zip = createBackup(dir)
        val target = BackupTestSupport.open(File(dir, "target"))
        try {
            seedCurrentDatabase(target)
            val before = BackupTestSupport.counts(target)

            val manager = target.backupManager(APP_VERSION)
            val preview = manager.preview(zip, ImportMode.MERGE)
            assertEquals(0, preview.totalOverwritten, "merge never overwrites")
            assertEquals(2, preview.mangas.added)
            assertEquals(1, preview.mangas.kept)
            assertEquals(3, preview.chapters.added)
            assertEquals(1, preview.chapters.kept)
            assertEquals(1, preview.categories.added)
            assertEquals(1, preview.categories.kept)
            assertEquals(2, preview.categoryLinks.added)
            assertEquals(1, preview.categoryLinks.kept)
            assertEquals(1, preview.history.added)
            assertEquals(1, preview.history.kept)
            assertEquals(1, preview.metadataEdits.added)
            assertEquals(1, preview.metadataEdits.kept)
            assertEquals(2, preview.preferences.added)
            assertEquals(1, preview.preferences.kept)

            val result = manager.import(zip, ImportMode.MERGE)
            assertEquals(preview, result.impact)
            assertEquals(
                BackupTestSupport.DbCounts(
                    mangas = before.mangas + 2,
                    chapters = before.chapters + 3,
                    categories = before.categories + 1,
                    links = before.links + 2,
                    history = before.history + 1,
                    edits = before.edits + 1,
                    preferences = before.preferences + 2,
                ),
                BackupTestSupport.counts(target),
            )

            val onePiece = target.mangaRepository.getMangaByUrlAndSourceId(ONE_PIECE_URL, SOURCE_ID)!!
            assertEquals("当前标题", onePiece.ogTitle, "merge must not overwrite existing metadata")
            assertEquals("当前作者", onePiece.ogAuthor)
            assertEquals(1_690_000_000_001, onePiece.dateAdded, "existing fields stay untouched")
            assertEquals("当前自定义标题", target.customMangaEdits.get(onePiece.id)!!.title)
            assertEquals("当前笔记", onePiece.notes)

            // Existing chapter kept byte-for-byte (still unread), chapters missing from the target added.
            val chapters = target.chapterRepository.getChapterByMangaId(onePiece.id).associateBy { it.url }
            assertEquals(
                setOf("$ONE_PIECE_URL/chapter/1", "$ONE_PIECE_URL/chapter/2", "$ONE_PIECE_URL/chapter/extra"),
                chapters.keys,
            )
            assertFalse(chapters.getValue("$ONE_PIECE_URL/chapter/1").read, "existing read flag kept")
            assertEquals(0L, chapters.getValue("$ONE_PIECE_URL/chapter/1").lastPageRead)
            assertFalse(chapters.getValue("$ONE_PIECE_URL/chapter/2").read, "missing chapter restored with its unread state")

            val naruto = target.mangaRepository.getMangaByUrlAndSourceId(NARUTO_URL, SOURCE_ID)
            assertNotNull(naruto, "missing manga added")
            assertEquals("火影忍者", naruto!!.ogTitle)

            // Category with the same name is reused (not duplicated) and its local settings kept.
            val categories = target.database.categoriesQueries.getCategoriesForBackup().executeAsList()
            assertEquals(setOf(CATEGORY_FOLLOWING, CATEGORY_FINISHED), categories.map { it.name }.toSet())
            val following = categories.single { it.name == CATEGORY_FOLLOWING }
            assertEquals(9L, following.sort, "existing category order kept")
            assertEquals(2L, following.flags, "existing category flags kept")
            assertEquals(1, categories.count { it.name == CATEGORY_FOLLOWING })
            assertEquals(
                setOf(CATEGORY_FOLLOWING, CATEGORY_FINISHED),
                target.categoryRepository.getCategoriesByMangaId(onePiece.id).map { it.name }.toSet(),
            )

            // Existing history row is kept (duration 1), the history-only manga is added.
            val onePieceHistory = target.historyRepository.getHistoryByMangaId(onePiece.id).single()
            assertEquals(1L, onePieceHistory.readDuration)
            assertEquals(Date(1_000), onePieceHistory.readAt)
            assertEquals(56L, target.historyRepository.getTotalReadDuration())

            // Edits: existing kept, missing added. Preferences: existing kept, missing added.
            assertEquals("当前自定义标题", target.customMangaEdits.get(onePiece.id)!!.title)
            val nonLibrary = target.mangaRepository.getMangaByUrlAndSourceId(NON_LIBRARY_URL, SOURCE_ID)!!
            assertEquals("用户写过的简介", target.customMangaEdits.get(nonLibrary.id)!!.description)
            assertFalse(target.preferences.getBoolean(PREF_BOOLEAN, true).get(), "existing pref kept")
            assertEquals("keep-me", target.preferences.getString(PREF_CURRENT_ONLY, "").get())
            assertEquals("backup-value", target.preferences.getString(PREF_STRING, "").get())
            assertEquals(42L, target.preferences.getLong(PREF_LONG, 0L).get())
        } finally {
            target.close()
        }
    }

    @Test
    fun `overwrite replaces everything with the backup`(@TempDir dir: File) = runBlocking {
        val zip = createBackup(dir)
        val target = BackupTestSupport.open(File(dir, "target"))
        try {
            seedCurrentDatabase(target)
            val before = BackupTestSupport.counts(target)

            val manager = target.backupManager(APP_VERSION)
            val preview = manager.preview(zip, ImportMode.OVERWRITE)
            assertEquals(before.mangas, preview.mangas.overwritten)
            assertEquals(before.chapters, preview.chapters.overwritten)
            assertEquals(before.categories, preview.categories.overwritten)
            assertEquals(before.links, preview.categoryLinks.overwritten)
            assertEquals(before.history, preview.history.overwritten)
            assertEquals(before.edits, preview.metadataEdits.overwritten)
            assertEquals(before.preferences, preview.preferences.overwritten)
            assertEquals(3, preview.mangas.added)
            assertEquals(4, preview.chapters.added)

            // Local-only rows keyed by manga/chapter ids must be cleared with the old library:
            // SQLite reuses ids, so a stale download/excluded-scanlator row could otherwise attach
            // itself to an unrelated restored manga.
            val currentOnePieceId = target.mangaRepository
                .getMangaByUrlAndSourceId(ONE_PIECE_URL, SOURCE_ID)!!.id
            val currentChapterId = target.chapterRepository
                .getChapterByUrlAndMangaId("$ONE_PIECE_URL/chapter/1", currentOnePieceId)!!.id
            target.database.downloadQueries.upsert(
                chapterId = currentChapterId,
                mangaId = currentOnePieceId,
                sourceId = SOURCE_ID,
                chapterUrl = "$ONE_PIECE_URL/chapter/1",
                chapterName = "第 1 话",
                mangaTitle = "当前标题",
                state = "COMPLETED",
                queueOrder = 0,
                totalPages = 2,
                downloadedPages = 2,
                directory = null,
                errorKind = null,
                errorMessage = null,
                createdAt = 1,
                updatedAt = 1,
            )
            target.database.excluded_scanlatorsQueries.insert(currentOnePieceId, "本机排除的汉化组")

            manager.import(zip, ImportMode.OVERWRITE)
            assertEquals(
                BackupTestSupport.DbCounts(3, 4, 2, 3, 2, 2, 3),
                BackupTestSupport.counts(target),
            )

            val onePiece = target.mangaRepository.getMangaByUrlAndSourceId(ONE_PIECE_URL, SOURCE_ID)!!
            assertEquals("海贼王", onePiece.ogTitle, "metadata replaced by the backup value")
            assertEquals("测试作者", onePiece.ogAuthor)
            assertEquals("第一卷备注", onePiece.notes)
            assertEquals(1_690_000_000_000, onePiece.dateAdded)
            assertEquals("航海王（自定义）", target.customMangaEdits.get(onePiece.id)!!.title)

            val chapters = target.chapterRepository.getChapterByMangaId(onePiece.id).associateBy { it.url }
            assertEquals(setOf("$ONE_PIECE_URL/chapter/1", "$ONE_PIECE_URL/chapter/2"), chapters.keys)
            assertTrue(chapters.getValue("$ONE_PIECE_URL/chapter/1").read)
            assertEquals(12L, chapters.getValue("$ONE_PIECE_URL/chapter/1").lastPageRead)

            // The target-only category order/flags are gone, replaced by the backup row.
            val categories = target.database.categoriesQueries.getCategoriesForBackup().executeAsList()
            val following = categories.single { it.name == CATEGORY_FOLLOWING }
            assertEquals(1L, following.sort)
            assertEquals(0L, following.flags)
            val finished = categories.single { it.name == CATEGORY_FINISHED }
            assertEquals(1L, finished.hidden)

            // History restored with the backup values, not the local ones.
            val onePieceHistory = target.historyRepository.getHistoryByMangaId(onePiece.id).single()
            assertEquals(301L, onePieceHistory.readDuration)
            assertEquals(Date(1_700_000_000_000), onePieceHistory.readAt)
            assertEquals(356L, target.historyRepository.getTotalReadDuration())

            // Preferences replaced: the local-only key disappears.
            assertEquals(3, target.preferences.snapshot().size)
            assertTrue(target.preferences.getBoolean(PREF_BOOLEAN, false).get())
            assertEquals("backup-value", target.preferences.getString(PREF_STRING, "").get())
            assertEquals(42L, target.preferences.getLong(PREF_LONG, 0L).get())
            assertFalse(target.preferences.getString(PREF_CURRENT_ONLY, "").isSet())

            // The extra local chapter is gone entirely.
            assertNull(
                target.chapterRepository.getChapterByUrlAndMangaId("$ONE_PIECE_URL/chapter/extra", onePiece.id),
            )
            // ... and so are local rows that referenced the old ids.
            assertTrue(target.database.downloadQueries.all().executeAsList().isEmpty())
            assertTrue(
                target.database.excluded_scanlatorsQueries
                    .getExcludedScanlatorsByMangaId(onePiece.id).executeAsList().isEmpty(),
            )
        } finally {
            target.close()
        }
    }

    // --- fixtures -----------------------------------------------------------------------

    private suspend fun createBackup(dir: File): File {
        val source = BackupTestSupport.open(File(dir, "source"))
        try {
            BackupTestSupport.seed(source)
            val zip = File(dir, "backup.zip")
            source.backupManager(APP_VERSION).export(zip)
            return zip
        } finally {
            source.close()
        }
    }

    private suspend fun seedCurrentDatabase(layer: ShioriDataLayer) {
        val mangaRepo = layer.mangaRepository
        val chapterRepo = layer.chapterRepository
        val historyRepo = layer.historyRepository
        val categoryRepo = layer.categoryRepository

        val current = mangaRepo.insertNetworkManga(
            listOf(
                BackupTestSupport.manga(ONE_PIECE_URL, "当前标题", author = "当前作者")
                    .copy(dateAdded = 1_690_000_000_001),
            ),
        ).single()
        mangaRepo.update(MangaUpdate(id = current.id, notes = "当前笔记"))
        val chapters = chapterRepo.addAll(
            listOf(
                BackupTestSupport.chapter(current.id, "$ONE_PIECE_URL/chapter/1", "第 1 话"),
                BackupTestSupport.chapter(current.id, "$ONE_PIECE_URL/chapter/extra", "额外章节", number = 99.0),
            ),
        ).associateBy { it.url }
        historyRepo.upsertHistory(
            HistoryUpdate(
                chapters.getValue("$ONE_PIECE_URL/chapter/1").id,
                Date(1_000),
                sessionReadDuration = 1,
            ),
        )
        val followingId = categoryRepo.insert(
            Category(id = 0, name = CATEGORY_FOLLOWING, order = 9, flags = 2, hidden = false),
        )
        mangaRepo.setMangaCategories(current.id, listOf(followingId))
        layer.customMangaEdits.set(CustomMangaInfo(id = current.id, title = "当前自定义标题"))
        layer.preferences.getBoolean(PREF_BOOLEAN, false).set(false)
        layer.preferences.getString(PREF_CURRENT_ONLY, "").set("keep-me")
    }
}
