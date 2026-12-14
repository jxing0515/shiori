package app.shiori.desktop.data

import app.shiori.ui.data.StorageUsage
import app.shiori.ui.data.StorageUsageStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files

/**
 * T35: 数据与存储 over the **real** directories of the running process.
 *
 * The paths come from the composition root (`ShioriEngine` in `:engine-core`), exactly the ones
 * the database, logger, download engine and Coil cache write into — the page cannot drift from the
 * runtime.
 *
 * Sizes are measured by walking the trees on [Dispatchers.IO]:
 *  - unreadable entries are skipped (a locked log file must not fail the whole page);
 *  - symbolic links are not followed (no cycles, no double counting);
 *  - `totalBytes` covers the whole data root, so downloads/cache/logs are a breakdown of it.
 *
 * `null` means "this environment has no real data root"; the screen then says so instead of
 * printing `0 B`.
 */
class DesktopStorageUsageStore(
    private val dataDir: File,
    private val logDir: File,
    private val downloadsDir: File,
    private val cacheDir: File,
) : StorageUsageStore {

    override suspend fun usage(): StorageUsage? = withContext(Dispatchers.IO) {
        if (!dataDir.exists()) return@withContext null
        StorageUsage(
            dataDirectory = dataDir.absolutePath,
            logDirectory = logDir.absolutePath,
            downloadDirectory = downloadsDir.absolutePath,
            cacheDirectory = cacheDir.absolutePath,
            totalBytes = directorySize(dataDir),
            downloadBytes = directorySize(downloadsDir),
            cacheBytes = directorySize(cacheDir),
            logBytes = directorySize(logDir),
        )
    }

    companion object {
        /** Sum of regular file sizes under [root]; `0` for a missing directory. */
        internal fun directorySize(root: File): Long {
            if (!root.exists()) return 0L
            var total = 0L
            val paths = runCatching {
                Files.walk(root.toPath()).use { stream -> stream.iterator().asSequence().toList() }
            }.getOrElse { return 0L }
            for (path in paths) {
                val file = runCatching { path.toFile() }.getOrNull() ?: continue
                if (!runCatching { file.isFile }.getOrDefault(false)) continue
                if (runCatching { Files.isSymbolicLink(path) }.getOrDefault(false)) continue
                total += runCatching { file.length() }.getOrDefault(0L)
            }
            return total
        }
    }
}
