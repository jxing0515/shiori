package app.shiori.desktop.data

import app.shiori.desktop.source.SourceKeys
import app.shiori.ui.model.MangaSummary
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
import tachiyomi.data.ShioriDataLayer
import tachiyomi.domain.category.model.Category
import java.io.File

/**
 * T34 acceptance on the real database: the shelf fills the three card-marker fields the UI needs —
 * `categories` (excluding the system "未分类"), `isLocal` (local source id 0) and `downloadCount`
 * (injected from the download engine's real aggregation).
 */
class SqlLibraryStoreBadgesTest {

    private fun openData(dir: File): ShioriDataLayer =
        ShioriDataLayer.open(dir).also { it.registerInjekt() }

    private fun summary(sourceId: Long, url: String, title: String) = MangaSummary(
        sourceId = sourceId.toString(),
        url = url,
        title = title,
        coverSeed = title.hashCode(),
    )

    @Test
    fun `shelf exposes categories local flag and downloaded counts`(@TempDir dir: File) = runBlocking {
        val data = openData(dir)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            // The engine aggregation is external; the test controls it through this map.
            var downloadCounts: Map<Long, Int> = emptyMap()
            val store = SqlLibraryStore(data, scope, downloadedChapterCounts = { downloadCounts })

            val actionId = data.categoryRepository.insert(
                Category(id = -1, name = "Action", order = 0, flags = 0, hidden = false),
            )
            store.add(summary(0L, "https://ex.test/local", "本地作品"))
            store.add(summary(100L, "https://ex.test/network", "网络作品"))

            val localId = data.mangaRepository
                .getMangaByUrlAndSourceId("https://ex.test/local", SourceKeys.of("0"))!!.id
            val networkId = data.mangaRepository
                .getMangaByUrlAndSourceId("https://ex.test/network", SourceKeys.of("100"))!!.id
            data.mangaRepository.setMangaCategories(localId, listOf(actionId))
            downloadCounts = mapOf(localId to 3)

            store.refresh()
            val local = store.entries.value.first { it.url.endsWith("/local") }
            val network = store.entries.value.first { it.url.endsWith("/network") }

            assertEquals(listOf("Action"), local.categories)
            assertFalse(
                local.categories.any { it == "未分类" || it == "Default" },
                "the system category must not appear as a label: ${local.categories}",
            )
            assertTrue(local.isLocal, "source 0 is the local source")
            assertEquals(3, local.downloadCount)

            assertTrue(network.categories.isEmpty())
            assertFalse(network.isLocal)
            assertEquals(0, network.downloadCount)

            // A second refresh is what "刷新书架" does: the injected counts are re-read.
            downloadCounts = mapOf(localId to 5, networkId to 1)
            store.refresh()
            assertEquals(
                5,
                store.entries.value.first { it.url.endsWith("/local") }.downloadCount,
            )
            assertEquals(
                1,
                store.entries.value.first { it.url.endsWith("/network") }.downloadCount,
            )
        } finally {
            runCatching { scope.cancel() }
            data.close()
        }
    }
}
