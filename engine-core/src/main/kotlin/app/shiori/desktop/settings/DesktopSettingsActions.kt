package app.shiori.desktop.settings

import app.shiori.ui.data.HistoryStore
import app.shiori.ui.settings.SettingsActions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import shiori.log.JvmLog
import shiori.log.JvmLogLevel
import tachiyomi.data.ShioriDataLayer
import java.io.File

/**
 * Advanced-page side effects on the desktop (T15).
 *
 * - data/log/download paths come from the running composition root (no duplicated path logic);
 * - clear history goes through the existing `HistoryRepository` and then reloads the History tab
 *   store, so the deleted rows disappear immediately instead of on the next app start;
 * - clear cache deletes the Coil disk cache directory and reports the freed bytes.
 */
class DesktopSettingsActions(
    private val data: ShioriDataLayer,
    private val historyStore: HistoryStore,
    private val dataDir: File,
    private val cacheDir: File,
    private val downloadsDir: File,
) : SettingsActions {

    override val dataDirectory: String = dataDir.absolutePath
    override val logDirectory: String = File(dataDir, LOGS_DIR_NAME).absolutePath
    override val downloadDirectory: String = downloadsDir.absolutePath

    override suspend fun clearHistory(): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val cleared = data.historyRepository.deleteAllHistory()
            if (cleared) {
                runCatching { historyStore.refresh() }
            }
            cleared
        }.onFailure {
            JvmLog.log(
                JvmLogLevel.ERROR.priority,
                "DesktopSettingsActions",
                "clear history failed: ${it::class.java.simpleName}: ${it.message}",
            )
        }.getOrDefault(false)
    }

    override suspend fun clearCache(): Long = withContext(Dispatchers.IO) {
        if (!cacheDir.exists()) return@withContext 0L
        var freed = 0L
        cacheDir.walkBottomUp().forEach { file ->
            if (file.isFile) {
                val length = file.length()
                if (runCatching { file.delete() }.getOrDefault(false)) {
                    freed += length
                }
            } else if (file != cacheDir) {
                runCatching { file.delete() }
            }
        }
        freed
    }

    private companion object {
        const val LOGS_DIR_NAME = "logs"
    }
}
