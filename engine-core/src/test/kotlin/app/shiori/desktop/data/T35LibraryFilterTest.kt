package app.shiori.desktop.data

import app.shiori.desktop.settings.DesktopSettingsStore
import app.shiori.desktop.source.SourceKeys
import app.shiori.ui.model.MangaSummary
import app.shiori.ui.settings.SettingsKeys
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.core.common.preference.JvmPreferenceStore
import tachiyomi.data.ShioriDataLayer
import java.io.File

/**
 * T35 acceptance, data layer: 仅限已下载内容 really filters the shelf in `SqlLibraryStore`, keeps
 * library membership (`contains`) intact, restores the full shelf when switched off, and the switch
 * itself survives a restart through `preferences.json`.
 *
 * The download engine's aggregation is external, so the test injects the same suspended map the
 * runtime injects (`downloadEngine.downloadedLibrary()`), exactly like `SqlLibraryStoreBadgesTest`.
 */
class T35LibraryFilterTest {

    private fun openData(dir: File): ShioriDataLayer =
        ShioriDataLayer.open(dir).also { it.registerInjekt() }

    private fun summary(url: String, title: String) = MangaSummary(
        sourceId = "100",
        url = url,
        title = title,
        coverSeed = title.hashCode(),
    )

    @Test
    fun downloadedOnlyFiltersTheShelfAndRestoresIt(@TempDir dir: File) = runBlocking {
        val data = openData(dir)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            var counts: Map<Long, Int> = emptyMap()
            val store = SqlLibraryStore(data, scope, downloadedChapterCounts = { counts })

            store.add(summary("https://ex.test/downloaded", "已下载"))
            store.add(summary("https://ex.test/plain", "未下载"))
            val downloadedId = data.mangaRepository
                .getMangaByUrlAndSourceId("https://ex.test/downloaded", SourceKeys.of("100"))!!.id
            counts = mapOf(downloadedId to 3)
            store.refresh()

            assertEquals(2, store.entries.value.size, "both manga are on the shelf")

            store.setDownloadedOnly(true)
            assertEquals(
                listOf("https://ex.test/downloaded"),
                store.entries.value.map { it.url },
                "only the manga with downloaded chapters stays visible",
            )
            // Library membership is not affected by the display filter: the detail screen must
            // still know this manga is on the shelf (otherwise it would offer "add to library").
            assertTrue(store.contains("100", "https://ex.test/plain"))

            store.setDownloadedOnly(false)
            assertEquals(2, store.entries.value.size, "switching it off restores the whole shelf")
        } finally {
            runCatching { scope.cancel() }
            data.close()
        }
    }

    @Test
    fun downloadedOnlySurvivesARestart(@TempDir dir: File) = runBlocking {
        val prefsFile = File(dir, "config/preferences.json")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val data = openData(dir)
        try {
            // First process: the user turns 仅限已下载 on.
            val settings = DesktopSettingsStore(JvmPreferenceStore(prefsFile), null, scope)
            settings.setLibraryDownloadedOnly(true)
            settings.setIncognitoMode(true)

            // Restart: fresh preference store + fresh settings store over the same file.
            val reloaded = DesktopSettingsStore(JvmPreferenceStore(prefsFile), null, scope)
            assertTrue(
                reloaded.settings.value.libraryDownloadedOnly,
                "仅限已下载 must survive a restart",
            )
            assertTrue(
                reloaded.settings.value.incognitoMode,
                "无痕模式 must survive a restart",
            )

            // And the app shell forwards the restored value to the store on startup, which is what
            // produces the filtered shelf on the first frame.
            var counts: Map<Long, Int> = emptyMap()
            val store = SqlLibraryStore(data, scope, downloadedChapterCounts = { counts })
            store.add(summary("https://ex.test/downloaded", "已下载"))
            store.add(summary("https://ex.test/plain", "未下载"))
            val downloadedId = data.mangaRepository
                .getMangaByUrlAndSourceId("https://ex.test/downloaded", SourceKeys.of("100"))!!.id
            counts = mapOf(downloadedId to 1)
            store.setDownloadedOnly(reloaded.settings.value.libraryDownloadedOnly)

            assertEquals(listOf("https://ex.test/downloaded"), store.entries.value.map { it.url })
        } finally {
            runCatching { scope.cancel() }
            data.close()
        }
    }

    @Test
    fun switchesDefaultToOffAndAreStoredUnderTheUpstreamKeys(@TempDir dir: File) {
        val prefsFile = File(dir, "config/preferences.json")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val store = DesktopSettingsStore(JvmPreferenceStore(prefsFile), null, scope)
            assertFalse(store.settings.value.libraryDownloadedOnly)
            assertFalse(store.settings.value.incognitoMode)

            store.setLibraryDownloadedOnly(true)
            store.setIncognitoMode(true)
            val raw = prefsFile.readText()
            assertTrue(raw.contains(SettingsKeys.LIBRARY_DOWNLOADED_ONLY), raw)
            assertTrue(raw.contains(SettingsKeys.INCOGNITO_MODE), raw)
        } finally {
            runCatching { scope.cancel() }
        }
    }
}
