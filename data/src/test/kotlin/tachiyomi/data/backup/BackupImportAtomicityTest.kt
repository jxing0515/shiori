package tachiyomi.data.backup

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.data.backup.BackupTestSupport.APP_VERSION
import tachiyomi.data.backup.BackupTestSupport.NARUTO_URL
import tachiyomi.data.backup.BackupTestSupport.ONE_PIECE_URL
import tachiyomi.data.backup.BackupTestSupport.PREF_BOOLEAN
import tachiyomi.data.backup.BackupTestSupport.SOURCE_ID
import tachiyomi.domain.manga.model.CustomMangaInfo
import java.io.File

/**
 * T25 acceptance: an import that throws at the very end of the transaction (after every row and
 * both JSON stores were written, before the commit) must leave the library exactly as it was.
 */
class BackupImportAtomicityTest {

    @Test
    fun `a mid-import failure restores database, edits and preferences`(@TempDir dir: File) = runBlocking {
        val zip = createBackup(dir)
        val dataDir = File(dir, "target")
        val layer = BackupTestSupport.open(dataDir)
        try {
            BackupTestSupport.seed(layer)

            // Make the target visibly different from the backup, so a half-applied import would show.
            val naruto = layer.mangaRepository.getMangaByUrlAndSourceId(NARUTO_URL, SOURCE_ID)!!
            layer.mangaRepository.deleteManga(naruto.id)
            layer.mangaRepository.insertNetworkManga(
                listOf(
                    BackupTestSupport.manga("https://example.com/manga/target-only", "仅本机漫画"),
                ),
            )
            val onePiece = layer.mangaRepository.getMangaByUrlAndSourceId(ONE_PIECE_URL, SOURCE_ID)!!
            layer.customMangaEdits.set(CustomMangaInfo(id = onePiece.id, title = "本机自定义标题"))
            layer.preferences.getBoolean(PREF_BOOLEAN, false).set(false)

            val before = BackupTestSupport.rawSnapshot(layer)
            val preferencesFile = File(dataDir, "config/preferences.json")
            val editsFile = File(dataDir, "custom/edits.json")
            val beforePreferences = preferencesFile.readText(Charsets.UTF_8)
            val beforeEdits = editsFile.readText(Charsets.UTF_8)

            val manager = layer.backupManager(APP_VERSION)
            val failure = expectFailure<BackupApplyException> {
                manager.import(
                    zip,
                    ImportMode.OVERWRITE,
                    BackupImportCheckpoint {
                        throw IllegalStateException("injected mid-import failure")
                    },
                )
            }
            assertTrue(failure.message!!.contains("导入失败"), failure.message)
            assertTrue(failure.cause is IllegalStateException, "original cause must be preserved")

            // Database rows (including ids and sync bookkeeping) are byte-for-byte identical.
            assertEquals(before, BackupTestSupport.rawSnapshot(layer))
            // Both JSON stores are byte-for-byte identical too.
            assertEquals(beforePreferences, preferencesFile.readText(Charsets.UTF_8))
            assertEquals(beforeEdits, editsFile.readText(Charsets.UTF_8))

            assertNotNull(
                layer.mangaRepository.getMangaByUrlAndSourceId("https://example.com/manga/target-only", SOURCE_ID),
                "target-only manga must still be there",
            )
            assertNull(
                layer.mangaRepository.getMangaByUrlAndSourceId(NARUTO_URL, SOURCE_ID),
                "deleted manga must not be resurrected by a failed import",
            )
            assertEquals(false, layer.preferences.getBoolean(PREF_BOOLEAN, true).get())

            // The transaction/permission state is still healthy: a real import succeeds afterwards.
            manager.import(zip, ImportMode.MERGE)
            assertNotNull(layer.mangaRepository.getMangaByUrlAndSourceId(NARUTO_URL, SOURCE_ID))
        } finally {
            layer.close()
        }
    }

    @Test
    fun `a failure in a fresh data directory leaves no leftover files`(@TempDir dir: File) = runBlocking {
        val zip = createBackup(dir)
        val dataDir = File(dir, "fresh")
        val layer = BackupTestSupport.open(dataDir)
        try {
            assertTrue(!layer.customMangaEdits.editsFileExists())
            assertTrue(!layer.preferences.dataFileExists())

            val manager = layer.backupManager(APP_VERSION)
            expectFailure<BackupApplyException> {
                manager.import(
                    zip,
                    ImportMode.OVERWRITE,
                    BackupImportCheckpoint {
                        throw IllegalStateException("injected mid-import failure")
                    },
                )
            }

            assertEquals(BackupTestSupport.DbCounts(0, 0, 0, 0, 0, 0, 0), BackupTestSupport.counts(layer))
            assertTrue(
                !layer.customMangaEdits.editsFileExists(),
                "a file that did not exist before must not be left behind",
            )
            assertTrue(
                !layer.preferences.dataFileExists(),
                "a preferences file that did not exist before must not be left behind",
            )
        } finally {
            layer.close()
        }
    }

    // --- helpers ------------------------------------------------------------------------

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

    private suspend inline fun <reified T : Throwable> expectFailure(noinline block: suspend () -> Unit): T {
        try {
            block()
        } catch (t: Throwable) {
            if (t is T) return t
            throw AssertionError("expected ${T::class.simpleName} but got ${t.javaClass.name}: ${t.message}", t)
        }
        throw AssertionError("expected ${T::class.simpleName} but nothing was thrown")
    }
}
