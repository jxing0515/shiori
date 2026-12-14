package tachiyomi.data.backup

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import tachiyomi.data.ShioriDataLayer
import tachiyomi.data.TestFixtures
import java.io.File
import java.nio.file.Files

/**
 * Optional probe: a real end-to-end round trip on **a copy of a real data directory** (one produced
 * by the packaged app / an integration run), skipped unless `SHIORI_BACKUP_REAL_DATA_DIR` is set.
 *
 * Reproduce with:
 *
 * ```powershell
 * $env:SHIORI_BACKUP_REAL_DATA_DIR = '<path>\build\moved\Shiori\data'
 * .\gradlew.bat :data:test --tests "*RealDataBackupRoundTripProbeTest*"
 * ```
 *
 * The probe copies the database (plus preferences/edits if present) into a temp directory, opens it
 * with the real data layer, exports a backup, imports it into a brand-new data directory, and
 * compares rows through the unchanged repository interfaces. The source directory is never modified.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RealDataBackupRoundTripProbeTest {

    @BeforeAll
    fun registerInjekt() = TestFixtures.ensureInjekt()

    @Test
    fun `real library survives an export and restore into a fresh data directory`() = runBlocking {
        val sourcePath = System.getenv("SHIORI_BACKUP_REAL_DATA_DIR")
        assumeTrue(!sourcePath.isNullOrBlank(), "SHIORI_BACKUP_REAL_DATA_DIR not set; skipping real-data probe")
        val sourceDir = File(sourcePath)
        val sourceDatabase = File(sourceDir, "databases/shiori.db")
        assumeTrue(sourceDatabase.isFile, "no databases/shiori.db under $sourceDir")

        val work = Files.createTempDirectory("shiori-t25-real").toFile()
        val copyDir = File(work, "real-copy")
        copyRelative(sourceDir, copyDir, "databases/shiori.db")
        copyRelative(sourceDir, copyDir, "databases/shiori.db-wal")
        copyRelative(sourceDir, copyDir, "databases/shiori.db-shm")
        copyRelative(sourceDir, copyDir, "config/preferences.json")
        copyRelative(sourceDir, copyDir, "custom/edits.json")

        val zip = File(work, "real-backup.zip")
        val source = BackupTestSupport.open(copyDir)
        val sourceCounts: BackupTestSupport.DbCounts
        val favoriteUrls: Set<String>
        val chapterDomain: Set<String>
        val historyDomain: Set<String>
        val categoryNames: Set<String>
        val editsByUrl: Map<String, String>
        val preferences: Map<String, kotlinx.serialization.json.JsonElement>
        try {
            sourceCounts = BackupTestSupport.counts(source)
            assumeTrue(sourceCounts.mangas > 0, "real data directory has no mangas; nothing to prove")

            favoriteUrls = source.mangaRepository.getFavorites().map { it.url }.toSet()
            chapterDomain = source.mangaRepository.getAll().flatMap { manga ->
                source.chapterRepository.getChapterByMangaId(manga.id).map { chapter ->
                    "${manga.url}|${chapter.url}|${chapter.read}|${chapter.lastPageRead}|${chapter.bookmark}"
                }
            }.toSet()
            historyDomain = source.mangaRepository.getAll().flatMap { manga ->
                source.historyRepository.getHistoryByMangaId(manga.id).map { history ->
                    "${manga.url}|${history.chapterId}|${history.readAt?.time}|${history.readDuration}"
                }
            }.toSet()
            categoryNames = source.database.categoriesQueries.getCategoriesForBackup()
                .executeAsList().map { it.name }.toSet()
            editsByUrl = editsByUrl(source)
            preferences = source.preferences.snapshot()

            val manifest = source.backupManager("real-data-probe").export(zip)
            println(
                "REAL_BACKUP_EXPORT appVersion=${manifest.appVersion} schemaVersion=${manifest.schemaVersion} " +
                    "dbSchema=${manifest.databaseSchemaVersion} counts=${manifest.counts}",
            )
        } finally {
            source.close()
        }

        val restored = BackupTestSupport.open(File(work, "restored"))
        try {
            val result = restored.backupManager("real-data-probe").import(zip, ImportMode.OVERWRITE)
            assertEquals(sourceCounts, BackupTestSupport.counts(restored), "row counts must match the real library")
            assertEquals(favoriteUrls, restored.mangaRepository.getFavorites().map { it.url }.toSet())
            assertEquals(
                chapterDomain,
                restored.mangaRepository.getAll().flatMap { manga ->
                    restored.chapterRepository.getChapterByMangaId(manga.id).map { chapter ->
                        "${manga.url}|${chapter.url}|${chapter.read}|${chapter.lastPageRead}|${chapter.bookmark}"
                    }
                }.toSet(),
                "chapter records and reading progress must match",
            )
            assertEquals(
                historyDomain,
                restored.mangaRepository.getAll().flatMap { manga ->
                    restored.historyRepository.getHistoryByMangaId(manga.id).map { history ->
                        "${manga.url}|${history.chapterId}|${history.readAt?.time}|${history.readDuration}"
                    }
                }.toSet(),
                "history must match",
            )
            assertEquals(
                categoryNames,
                restored.database.categoriesQueries.getCategoriesForBackup().executeAsList().map { it.name }.toSet(),
            )
            assertEquals(editsByUrl, editsByUrl(restored), "metadata overrides must match")
            assertEquals(preferences, restored.preferences.snapshot(), "preferences must match")

            println(
                "REAL_BACKUP_ROUNDTRIP result=PASS source=$sourcePath " +
                    "mangas=${sourceCounts.mangas} chapters=${sourceCounts.chapters} " +
                    "categories=${sourceCounts.categories} history=${sourceCounts.history} " +
                    "edits=${sourceCounts.edits} preferences=${sourceCounts.preferences} " +
                    "favorites=${favoriteUrls.size} restoredCounts=${BackupTestSupport.counts(restored)} " +
                    "durationMs=${result.durationMillis}",
            )
        } finally {
            restored.close()
        }
    }

    private suspend fun editsByUrl(layer: ShioriDataLayer): Map<String, String> =
        layer.customMangaEdits.snapshot().mapNotNull { (mangaId, edit) ->
            val manga = layer.database.mangasQueries.getMangaById(mangaId).executeAsOneOrNull()
                ?: return@mapNotNull null
            manga.url to listOf(
                edit.title,
                edit.author,
                edit.artist,
                edit.thumbnailUrl,
                edit.description,
                edit.genre?.joinToString(","),
                edit.status?.toString(),
            ).joinToString("|")
        }.toMap()

    private fun copyRelative(sourceDir: File, targetDir: File, relative: String) {
        val source = File(sourceDir, relative)
        if (!source.isFile) return
        val target = File(targetDir, relative)
        target.parentFile?.mkdirs()
        source.copyTo(target, overwrite = true)
    }
}
