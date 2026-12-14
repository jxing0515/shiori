package app.shiori.desktop.data

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.data.ShioriDataLayer
import java.io.File
import java.sql.DriverManager

/**
 * T16 evidence run on a **copy of a real Shiori library** (never the original): the numbers the
 * statistics screen receives must equal both the repository snapshot and a direct SQL count.
 *
 * Skipped unless `SHIORI_REAL_DB` points at a database file, so the normal suite stays hermetic.
 *
 * ```powershell
 * Copy-Item "<real>/databases/shiori.db" "$env:TEMP\real-copy.db"
 * $env:SHIORI_REAL_DB = "$env:TEMP\real-copy.db"
 * .\gradlew.bat :desktop:test --tests "*SqlStatisticsStoreRealLibraryTest*"
 * ```
 */
class SqlStatisticsStoreRealLibraryTest {

    @Test
    fun `real library numbers match direct SQL`(@TempDir dir: File) = kotlinx.coroutines.runBlocking {
        val realPath = System.getenv("SHIORI_REAL_DB")
        assumeTrue(!realPath.isNullOrBlank(), "SHIORI_REAL_DB not set; skipping real-library probe")
        val source = File(realPath)
        assumeTrue(source.isFile, "not a file: $realPath")

        // ShioriDataLayer.open() expects the *data directory*; put the library copy where the
        // app keeps it so logs/config land next to it instead of inside the database file.
        val dataDir = File(dir, "data")
        File(dataDir, "databases").mkdirs()
        val copy = File(dataDir, "databases/shiori.db")
        source.copyTo(copy, overwrite = true)

        val data = ShioriDataLayer.open(dataDir).also { it.registerInjekt() }
        try {
            val store = SqlStatisticsStore(data).snapshot()
            val repository = data.statisticsRepository.snapshot()

            // Store == repository, field by field.
            assertEquals(repository.libraryMangaCount, store.libraryMangaCount)
            assertEquals(repository.libraryChapterCount, store.chapterCount)
            assertEquals(repository.libraryReadChapterCount, store.readChapterCount)
            assertEquals(repository.libraryUnreadChapterCount, store.unreadChapterCount)
            assertEquals(repository.libraryBookmarkedChapterCount, store.bookmarkedChapterCount)
            assertEquals(repository.historyEntryCount, store.historyEntryCount)
            assertEquals(repository.totalReadDurationMillis, store.readDurationMillis)

            // Store == direct SQL (the "337 chapters is 337" requirement).
            assertEquals(count(copy, "SELECT COUNT(*) FROM mangas WHERE favorite = 1"), store.libraryMangaCount)
            assertEquals(
                count(
                    copy,
                    "SELECT COUNT(*) FROM chapters C INNER JOIN mangas M ON C.manga_id = M._id WHERE M.favorite = 1",
                ),
                store.chapterCount,
            )

            // Distributions are sorted by count and sum to the shelf size.
            assertEquals(store.bySource.sortedByDescending { it.mangaCount }, store.bySource)
            assertEquals(store.byCategory.sortedByDescending { it.mangaCount }, store.byCategory)
            assertTrue(store.byCategory.all { it.mangaCount <= store.libraryMangaCount })

            println(
                "REAL_LIBRARY_STATS manga=${store.libraryMangaCount} chapters=${store.chapterCount} " +
                    "read=${store.readChapterCount} unread=${store.unreadChapterCount} " +
                    "bookmarks=${store.bookmarkedChapterCount} history=${store.historyEntryCount} " +
                    "durationMs=${store.readDurationMillis} " +
                    "sources=${store.bySource.map { it.sourceId to it.mangaCount }} " +
                    "categories=${store.byCategory.map { it.categoryName to it.mangaCount }}",
            )
        } finally {
            data.close()
        }
    }

    private fun count(file: File, sql: String): Int =
        DriverManager.getConnection("jdbc:sqlite:${file.absolutePath}").use { connection ->
            connection.createStatement().use { statement ->
                statement.executeQuery(sql).use { rs ->
                    rs.next()
                    rs.getInt(1)
                }
            }
        }
}
