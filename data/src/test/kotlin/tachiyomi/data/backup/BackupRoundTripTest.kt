package tachiyomi.data.backup

import eu.kanade.tachiyomi.source.model.UpdateStrategy
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.data.Database
import tachiyomi.data.ShioriDataLayer
import tachiyomi.data.backup.BackupTestSupport.APP_VERSION
import tachiyomi.data.backup.BackupTestSupport.CATEGORY_FINISHED
import tachiyomi.data.backup.BackupTestSupport.CATEGORY_FOLLOWING
import tachiyomi.data.backup.BackupTestSupport.NARUTO_URL
import tachiyomi.data.backup.BackupTestSupport.NON_LIBRARY_URL
import tachiyomi.data.backup.BackupTestSupport.ONE_PIECE_URL
import tachiyomi.data.backup.BackupTestSupport.PREF_BOOLEAN
import tachiyomi.data.backup.BackupTestSupport.PREF_LONG
import tachiyomi.data.backup.BackupTestSupport.PREF_STRING
import tachiyomi.data.backup.BackupTestSupport.SOURCE_ID
import java.io.File
import java.util.zip.ZipFile

/**
 * T25 acceptance: export → wipe the data directory → import → everything is back, and the same zip
 * restores into a *different* data directory (proving the format carries no absolute paths).
 */
class BackupRoundTripTest {

    @Test
    fun `export, wipe the database and import restores the whole library`(@TempDir dir: File) = runBlocking {
        val dataDir = File(dir, "data-a")
        val zip = File(dir, "shiori-backup.zip")

        val layer = BackupTestSupport.open(dataDir)
        val seeded = try {
            BackupTestSupport.seed(layer).also {
                val manager = layer.backupManager(APP_VERSION)
                val manifest = manager.export(zip)
                assertExportedManifest(manager, zip, manifest, dataDir)
            }
        } finally {
            layer.close()
        }

        // The user's data directory is lost / wiped.
        BackupTestSupport.deleteDataFiles(dataDir)

        val restored = BackupTestSupport.open(dataDir)
        try {
            val manager = restored.backupManager(APP_VERSION)
            assertEquals(
                BackupTestSupport.DbCounts(0, 0, 0, 0, 0, 0, 0),
                BackupTestSupport.counts(restored),
                "a reopened database after wiping must start empty",
            )

            val preview = manager.preview(zip, ImportMode.OVERWRITE)
            assertEquals(ImportMode.OVERWRITE, preview.mode)
            assertEquals(3, preview.mangas.added)
            assertEquals(4, preview.chapters.added)
            assertEquals(2, preview.categories.added)
            assertEquals(3, preview.categoryLinks.added)
            assertEquals(2, preview.history.added)
            assertEquals(2, preview.metadataEdits.added)
            assertEquals(3, preview.preferences.added)
            assertEquals(0, preview.totalOverwritten, "nothing exists to be overwritten")

            val result = manager.import(zip, ImportMode.OVERWRITE)
            assertEquals(ImportMode.OVERWRITE, result.mode)
            assertEquals(preview, result.impact)

            assertRestored(restored, seeded)
        } finally {
            restored.close()
        }

        // Restart once more: restore must have been persisted, not kept in memory.
        val afterRestart = BackupTestSupport.open(dataDir)
        try {
            assertRestored(afterRestart, seeded)
        } finally {
            afterRestart.close()
        }
    }

    @Test
    fun `backup imports into a different data directory and carries no absolute paths`(@TempDir dir: File) = runBlocking {
        val sourceDir = File(dir, "source")
        val targetDir = File(dir, "target")
        val zip = File(dir, "portable.zip")

        val source = BackupTestSupport.open(sourceDir)
        val seeded = BackupTestSupport.seed(source)
        try {
            source.backupManager(APP_VERSION).export(zip)
        } finally {
            source.close()
        }

        assertNoMachinePaths(zip, sourceDir)

        val target = BackupTestSupport.open(targetDir)
        try {
            val manager = target.backupManager("9.9.9-different-install")
            val info = manager.inspect(zip)
            assertEquals(APP_VERSION, info.appVersion, "manifest keeps the exporting app version")

            // Merge into an empty database behaves like a full restore.
            val preview = manager.preview(zip, ImportMode.MERGE)
            assertEquals(0, preview.totalOverwritten)
            assertEquals(3, preview.mangas.added)

            manager.import(zip, ImportMode.MERGE)
            assertRestored(target, seeded)
        } finally {
            target.close()
        }
    }

    // --- assertions ---------------------------------------------------------------------

    private suspend fun assertExportedManifest(
        manager: BackupManager,
        zip: File,
        manifest: BackupManifest,
        dataDir: File,
    ) {
        assertTrue(zip.isFile, "export must produce a zip file")
        assertEquals(BackupFormat.FORMAT, manifest.format)
        assertEquals(BackupFormat.SCHEMA_VERSION, manifest.schemaVersion)
        assertEquals(APP_VERSION, manifest.appVersion)
        assertEquals(Database.Schema.version, manifest.databaseSchemaVersion)
        assertTrue(manifest.createdAt > 0)
        assertTrue(manifest.createdAtIso.isNotBlank())

        assertEquals(3, manifest.counts.mangas)
        assertEquals(4, manifest.counts.chapters)
        assertEquals(2, manifest.counts.categories)
        assertEquals(3, manifest.counts.categoryLinks)
        assertEquals(2, manifest.counts.history)
        assertEquals(2, manifest.counts.metadataEdits)
        assertEquals(3, manifest.counts.preferences)

        val info = manager.inspect(zip)
        assertEquals(manifest.counts, info.counts)
        assertTrue(info.isSupported)

        ZipFile(zip).use { zf ->
            val names = zf.entries().toList().map { it.name }.toSet()
            assertTrue(names.containsAll(BackupFormat.EXPORTED_ENTRIES), "zip entries: $names")

            val library = zf.getInputStream(zf.getEntry(BackupFormat.ENTRY_LIBRARY))
                .readBytes().toString(Charsets.UTF_8)
            assertTrue(library.contains("\"updateStrategy\": \"ONLY_FETCH_ONCE\""), "enum name must be readable")
            assertTrue(library.contains("\"source\": $SOURCE_ID"))
            assertTrue(library.contains(ONE_PIECE_URL))
            assertTrue(!library.contains("\"_id\""), "local row ids must not leak into the backup")

            val preferences = zf.getInputStream(zf.getEntry(BackupFormat.ENTRY_PREFERENCES))
                .readBytes().toString(Charsets.UTF_8)
            assertTrue(preferences.contains("\"$PREF_BOOLEAN\": true"), "booleans stay booleans: $preferences")
            assertTrue(preferences.contains("\"$PREF_LONG\": 42"))
        }

        assertNoMachinePaths(zip, dataDir)
    }

    private fun assertNoMachinePaths(zip: File, dataDir: File) {
        val needles = setOf(dataDir.absolutePath, dataDir.canonicalPath, dataDir.absolutePath.replace('\\', '/'))
        ZipFile(zip).use { zf ->
            zf.entries().toList().forEach { entry ->
                val text = zf.getInputStream(entry).readBytes().toString(Charsets.UTF_8)
                needles.forEach { needle ->
                    assertFalse(
                        text.contains(needle),
                        "entry ${entry.name} must not contain the machine path '$needle'",
                    )
                }
            }
        }
    }

    private suspend fun assertRestored(layer: ShioriDataLayer, seeded: BackupTestSupport.SeededLibrary) {
        val favorites = layer.mangaRepository.getFavorites().associateBy { it.url }
        assertEquals(setOf(ONE_PIECE_URL, NARUTO_URL), favorites.keys, "shelf titles must come back")

        val onePiece = favorites.getValue(ONE_PIECE_URL)
        assertEquals("海贼王", onePiece.ogTitle)
        assertEquals("测试作者", onePiece.ogAuthor)
        assertEquals(listOf("冒险", "热血"), onePiece.ogGenre)
        assertEquals(UpdateStrategy.ONLY_FETCH_ONCE, onePiece.updateStrategy)
        assertEquals(2L, onePiece.viewerFlags)
        assertEquals(3L, onePiece.chapterFlags)
        assertEquals(171L, onePiece.coverLastModified)
        assertEquals(1_690_000_000_000, onePiece.dateAdded)
        assertEquals(1234, onePiece.fetchInterval)
        assertEquals("第一卷备注", onePiece.notes)
        assertEquals(buildJsonObject { put("userNote", "memo 也要备份") }, onePiece.memo)

        val rawOnePiece = layer.database.mangasQueries.getMangaById(onePiece.id).executeAsOne()
        assertEquals("测试汉化组", rawOnePiece.filtered_scanlators)

        val onePieceChapters = layer.chapterRepository.getChapterByMangaId(onePiece.id)
            .associateBy { it.url }
        assertEquals(seeded.onePieceChapterUrls.toSet(), onePieceChapters.keys)
        val chapter1 = onePieceChapters.getValue("$ONE_PIECE_URL/chapter/1")
        assertTrue(chapter1.read)
        assertTrue(chapter1.bookmark)
        assertEquals(12L, chapter1.lastPageRead)
        assertEquals(buildJsonObject { put("pages", 18) }, chapter1.memo)
        val chapter2 = onePieceChapters.getValue("$ONE_PIECE_URL/chapter/2")
        assertFalse(chapter2.read)
        assertEquals(0L, chapter2.lastPageRead)

        val naruto = favorites.getValue(NARUTO_URL)
        val narutoChapter = layer.chapterRepository.getChapterByUrlAndMangaId(
            "$NARUTO_URL/chapter/1",
            naruto.id,
        )
        assertNotNull(narutoChapter)
        assertTrue(narutoChapter!!.read)
        assertEquals(3L, narutoChapter.lastPageRead)

        // History-only manga (favorite = false) must survive because the backup includes it.
        val nonLibrary = layer.mangaRepository.getMangaByUrlAndSourceId(NON_LIBRARY_URL, SOURCE_ID)
        assertNotNull(nonLibrary, "a history-referenced non-library manga must be restored")
        assertFalse(nonLibrary!!.favorite)
        val nonLibraryChapter = layer.chapterRepository.getChapterByUrlAndMangaId(
            "$NON_LIBRARY_URL/chapter/1",
            nonLibrary.id,
        )
        assertNotNull(nonLibraryChapter)
        assertTrue(nonLibraryChapter!!.read)
        assertEquals(7L, nonLibraryChapter.lastPageRead)

        // Categories + membership.
        val categories = layer.database.categoriesQueries.getCategoriesForBackup().executeAsList()
        assertEquals(setOf(CATEGORY_FOLLOWING, CATEGORY_FINISHED), categories.map { it.name }.toSet())
        val finished = categories.single { it.name == CATEGORY_FINISHED }
        assertEquals(4L, finished.flags)
        assertEquals(1L, finished.hidden)
        assertEquals(
            setOf(CATEGORY_FOLLOWING, CATEGORY_FINISHED),
            layer.categoryRepository.getCategoriesByMangaId(onePiece.id).map { it.name }.toSet(),
        )
        assertEquals(
            setOf(CATEGORY_FOLLOWING),
            layer.categoryRepository.getCategoriesByMangaId(naruto.id).map { it.name }.toSet(),
        )

        // History rows (with duration) for both the shelf and the history-only manga.
        val onePieceHistory = layer.historyRepository.getHistoryByMangaId(onePiece.id).single()
        assertEquals(chapter1.id, onePieceHistory.chapterId)
        assertEquals(301L, onePieceHistory.readDuration)
        val nonLibraryHistory = layer.historyRepository.getHistoryByMangaId(nonLibrary.id).single()
        assertEquals(nonLibraryChapter.id, nonLibraryHistory.chapterId)
        assertEquals(55L, nonLibraryHistory.readDuration)
        assertEquals(356L, layer.historyRepository.getTotalReadDuration())

        // User metadata overrides.
        val edit = layer.customMangaEdits.get(onePiece.id)
        assertNotNull(edit)
        assertEquals("航海王（自定义）", edit!!.title)
        assertEquals("尾田荣一郎（自定义）", edit.author)
        assertEquals("用户写过的简介", layer.customMangaEdits.get(nonLibrary.id)!!.description)

        // Preferences, with their JSON types intact.
        assertTrue(layer.preferences.getBoolean(PREF_BOOLEAN, false).get())
        assertEquals("backup-value", layer.preferences.getString(PREF_STRING, "").get())
        assertEquals(42L, layer.preferences.getLong(PREF_LONG, 0L).get())
    }
}
