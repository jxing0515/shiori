package tachiyomi.data.stats

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import tachiyomi.data.ShioriDatabaseFactory
import tachiyomi.data.TestFixtures
import java.io.File
import kotlinx.coroutines.runBlocking

/**
 * Optional probe that runs [StatisticsRepositoryImpl] against a **copy of a real Shiori
 * database** (e.g. the one produced by the packaged-app acceptance run).
 *
 * It is skipped unless `SHIORI_REAL_DB` points at a database file, so the normal test run stays
 * hermetic. Reproduce with:
 *
 * ```powershell
 * Copy-Item "$env:APPDATA\Shiori\databases\shiori.db" "$env:TEMP\real-copy.db" -Force
 * $env:SHIORI_REAL_DB = "$env:TEMP\real-copy.db"
 * .\gradlew.bat :data:test --tests "*RealLibraryStatisticsProbeTest*"
 * ```
 *
 * The test prints the snapshot so the numbers can be compared with `sqlite3` and asserts only
 * structural invariants (the point is "real numbers from the real schema", not a fixed snapshot
 * that would break on every app run).
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RealLibraryStatisticsProbeTest {

    @BeforeAll
    fun registerInjekt() = TestFixtures.ensureInjekt()

    @Test
    fun `snapshot on a real copied library`() = runBlocking {
        val path = System.getenv("SHIORI_REAL_DB")
        assumeTrue(!path.isNullOrBlank(), "SHIORI_REAL_DB not set; skipping real-library probe")

        val file = File(path)
        assumeTrue(file.isFile, "SHIORI_REAL_DB does not point at a file: $path")

        val opened = ShioriDatabaseFactory.open(file)
        try {
            val data = ShioriDataLayerForProbe(opened)
            val stats = data.statistics.snapshot()

            println(
                "REAL_LIBRARY_STATS manga=${stats.libraryMangaCount} chapters=${stats.libraryChapterCount} " +
                    "read=${stats.libraryReadChapterCount} bookmarked=${stats.libraryBookmarkedChapterCount} " +
                    "unread=${stats.libraryUnreadChapterCount} history=${stats.historyEntryCount} " +
                    "durationMs=${stats.totalReadDurationMillis} " +
                    "bySource=${stats.bySource} byCategory=${stats.byCategory}",
            )

            assertTrue(stats.libraryMangaCount >= 0)
            assertTrue(stats.libraryChapterCount >= stats.libraryReadChapterCount)
            assertTrue(stats.libraryUnreadChapterCount == stats.libraryChapterCount - stats.libraryReadChapterCount)
            assertTrue(stats.bySource.sumOf { it.mangaCount } <= stats.libraryMangaCount)
        } finally {
            ShioriDatabaseFactory.close(opened)
        }
    }

    /**
     * Minimal wiring so the probe exercises the same class the app uses without opening the
     * whole `ShioriDataLayer` (which would also attach the log file next to the real DB).
     */
    private class ShioriDataLayerForProbe(opened: ShioriDatabaseFactory.Opened) {
        val statistics: StatisticsRepository = StatisticsRepositoryImpl(
            handler = opened.handler,
            categoryRepository = tachiyomi.data.category.CategoryRepositoryImpl(opened.handler),
            historyRepository = tachiyomi.data.history.HistoryRepositoryImpl(opened.handler),
        )
    }
}
