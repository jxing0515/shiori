package app.shiori.desktop.data

import app.shiori.desktop.source.SourceKeys
import app.shiori.ui.model.LibrarySort
import app.shiori.ui.model.LibrarySortType
import app.shiori.ui.model.MangaSummary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.data.ShioriDataLayer
import tachiyomi.domain.manga.model.MangaUpdate
import java.io.File

/**
 * T33 acceptance on the real database: the shelf's two time-based sort dimensions come from the
 * manga rows (`lastUpdate`, `dateAdded`), `refresh()` re-reads them, and the UI's sort model
 * orders the result the user sees. Tracking is not connected, so the tracker score stays null
 * (upstream's -1 sentinel applies at sort time).
 */
class SqlLibraryStoreSortFieldsTest {

    private fun openData(dir: File): ShioriDataLayer =
        ShioriDataLayer.open(dir).also { it.registerInjekt() }

    private fun summary(url: String, title: String) = MangaSummary(
        sourceId = SOURCE_ID.toString(),
        url = url,
        title = title,
        coverSeed = title.hashCode(),
    )

    @Test
    fun `shelf exposes last update and date added and refresh re-reads the database`(@TempDir dir: File) =
        runBlocking {
            val data = openData(dir)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                val store = SqlLibraryStore(data, scope)
                val timestamps = mapOf(
                    "https://ex.test/b" to (200L to 300L),
                    "https://ex.test/a" to (100L to 100L),
                    "https://ex.test/c" to (300L to 200L),
                )
                timestamps.forEach { (url, _) -> store.add(summary(url, url.substringAfterLast('/').uppercase())) }
                timestamps.forEach { (url, times) ->
                    val row = data.mangaRepository.getMangaByUrlAndSourceId(url, SourceKeys.of(SOURCE_ID.toString()))!!
                    data.mangaRepository.update(
                        MangaUpdate(
                            id = row.id,
                            lastUpdate = times.first,
                            dateAdded = times.second,
                        ),
                    )
                }

                store.refresh()
                val entries = store.entries.value
                assertEquals(3, entries.size)
                assertEquals(100L, entries.first { it.url.endsWith("/a") }.lastUpdate)
                assertEquals(300L, entries.first { it.url.endsWith("/b") }.dateAdded)
                assertNull(
                    entries.first().trackerScore,
                    "tracking is not connected; the UI applies the upstream -1 sentinel",
                )

                // 最近更新 ascending: A(100) → B(200) → C(300).
                assertEquals(
                    listOf("A", "B", "C"),
                    LibrarySort(LibrarySortType.LAST_UPDATE, ascending = true).apply(entries).map { it.title },
                )
                // 最近入库 descending: B(300) → C(200) → A(100).
                assertEquals(
                    listOf("B", "C", "A"),
                    LibrarySort(LibrarySortType.DATE_ADDED, ascending = false).apply(entries).map { it.title },
                )

                // 刷新书架: a later write is visible after refresh(), i.e. the menu action re-reads.
                val idA = data.mangaRepository
                    .getMangaByUrlAndSourceId("https://ex.test/a", SourceKeys.of(SOURCE_ID.toString()))!!.id
                data.mangaRepository.update(MangaUpdate(id = idA, lastUpdate = 999L))
                store.refresh()
                assertEquals(
                    999L,
                    store.entries.value.first { it.url.endsWith("/a") }.lastUpdate,
                )
                assertEquals(
                    listOf("B", "C", "A"),
                    LibrarySort(LibrarySortType.LAST_UPDATE, ascending = true)
                        .apply(store.entries.value)
                        .map { it.title },
                )
            } finally {
                runCatching { scope.cancel() }
                data.close()
            }
        }

    private companion object {
        const val SOURCE_ID = 100L
    }
}
