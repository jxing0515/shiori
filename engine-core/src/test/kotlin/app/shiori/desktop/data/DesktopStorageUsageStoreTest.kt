package app.shiori.desktop.data

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * T35 acceptance, desktop side: 数据与存储 reports the **measured** size of the four real
 * directories (data root / downloads / cache / logs), not an estimate.
 *
 * The total covers the whole data root, so the three breakdowns must sum into it (plus whatever
 * else lives there, like the database file in this test).
 */
class DesktopStorageUsageStoreTest {

    private fun write(file: File, bytes: Int) {
        file.parentFile.mkdirs()
        file.writeBytes(ByteArray(bytes))
    }

    @Test
    fun measuresTheRealDirectories(@TempDir dir: File) = runBlocking {
        val dataDir = File(dir, "data")
        val downloadsDir = File(dataDir, "downloads")
        val cacheDir = File(dataDir, "cache")
        val logDir = File(dataDir, "logs")

        write(File(dataDir, "library.db"), 4_096)
        write(File(dataDir, "config/preferences.json"), 128)
        write(File(downloadsDir, "chapter-1.zip"), 1_000)
        write(File(cacheDir, "images/cover.img"), 512)
        write(File(logDir, "shiori.log"), 64)

        val usage = DesktopStorageUsageStore(dataDir, logDir, downloadsDir, cacheDir).usage()

        assertNotNull(usage)
        usage!!
        assertEquals(dataDir.absolutePath, usage.dataDirectory)
        assertEquals(logDir.absolutePath, usage.logDirectory)
        assertEquals(downloadsDir.absolutePath, usage.downloadDirectory)
        assertEquals(cacheDir.absolutePath, usage.cacheDirectory)
        assertEquals(4_096 + 128 + 1_000 + 512 + 64L, usage.totalBytes)
        assertEquals(1_000L, usage.downloadBytes)
        assertEquals(512L, usage.cacheBytes)
        assertEquals(64L, usage.logBytes)
    }

    @Test
    fun missingDirectoriesCountAsZeroAndMissingRootIsUnavailable(@TempDir dir: File) = runBlocking {
        val dataDir = File(dir, "data").apply { mkdirs() }
        val store = DesktopStorageUsageStore(
            dataDir = dataDir,
            logDir = File(dataDir, "logs"),
            downloadsDir = File(dataDir, "downloads"),
            cacheDir = File(dataDir, "cache"),
        )

        val usage = store.usage()
        assertNotNull(usage)
        assertEquals(0L, usage!!.totalBytes)
        assertEquals(0L, usage.downloadBytes)
        assertEquals(0L, usage.cacheBytes)
        assertEquals(0L, usage.logBytes)

        // A root that does not exist is reported as "unavailable", never as 0 B.
        val missing = DesktopStorageUsageStore(
            dataDir = File(dir, "gone"),
            logDir = File(dir, "gone/logs"),
            downloadsDir = File(dir, "gone/downloads"),
            cacheDir = File(dir, "gone/cache"),
        )
        assertNull(missing.usage())
    }
}
