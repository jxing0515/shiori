package tachiyomi.data.download

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.data.Database
import tachiyomi.data.ShioriDatabaseFactory
import java.io.File
import java.sql.DriverManager

/**
 * T12 adds a table, so the schema moves from v47 to v48. This test proves both paths:
 *
 *  - a brand-new database gets `chapter_download` from `download.sq` (Schema.create), and
 *  - an existing v47 library is upgraded by `migrations/47.sqm` without losing library rows.
 *
 * (`:data:verifyMainDatabaseMigration` cannot run here: the SQLDelight Gradle task needs a
 * native sqlitejdbc on the Gradle JVM. This test verifies the same thing through the real
 * application open path instead.)
 */
class DownloadMigrationTest {

    @Test
    fun `new database contains the download table at schema v48`(@TempDir dir: File) {
        val file = File(dir, "shiori.db")
        val opened = ShioriDatabaseFactory.open(file)
        try {
            assertEquals(48L, Database.Schema.version)
            assertEquals(48L, ShioriDatabaseFactory.readSchemaVersion(file))
            assertTrue(tableNames(file).contains("chapter_download"))
        } finally {
            ShioriDatabaseFactory.close(opened)
        }
    }

    @Test
    fun `v47 library is migrated in place and keeps its rows`(@TempDir dir: File) {
        val file = File(dir, "legacy.db")

        // Minimal stand-in for a real v47 database: the migration only creates the new table,
        // so existing data must survive untouched.
        DriverManager.getConnection("jdbc:sqlite:${file.absolutePath}").use { connection ->
            connection.createStatement().use { statement ->
                statement.executeUpdate("CREATE TABLE mangas(_id INTEGER NOT NULL PRIMARY KEY, title TEXT NOT NULL)")
                statement.executeUpdate("INSERT INTO mangas(_id, title) VALUES(1, 'Existing library entry')")
                statement.executeUpdate("PRAGMA user_version = 47")
            }
        }
        assertEquals(47L, ShioriDatabaseFactory.readSchemaVersion(file))

        val opened = ShioriDatabaseFactory.open(file)
        try {
            assertEquals(48L, ShioriDatabaseFactory.readSchemaVersion(file))
            assertTrue(tableNames(file).contains("chapter_download"))

            // The row survived: count through a plain JDBC query to avoid mapper coupling.
            DriverManager.getConnection("jdbc:sqlite:${file.absolutePath}").use { connection ->
                connection.createStatement().use { statement ->
                    statement.executeQuery("SELECT COUNT(*) FROM mangas WHERE title = 'Existing library entry'").use { rs ->
                        rs.next()
                        assertEquals(1, rs.getInt(1))
                    }
                }
            }
        } finally {
            ShioriDatabaseFactory.close(opened)
        }
    }

    private fun tableNames(file: File): Set<String> =
        DriverManager.getConnection("jdbc:sqlite:${file.absolutePath}").use { connection ->
            connection.createStatement().use { statement ->
                statement.executeQuery("SELECT name FROM sqlite_master WHERE type = 'table'").use { rs ->
                    buildSet { while (rs.next()) add(rs.getString(1)) }
                }
            }
        }

    /**
     * Optional evidence run on a **copy of a real library** (never the original): the shipped
     * v47 file must upgrade in place and keep its rows. Skipped unless `SHIORI_REAL_DB` is set.
     */
    @Test
    fun `real library copy keeps its rows across the schema upgrade`(@TempDir dir: File) {
        val realPath = System.getenv("SHIORI_REAL_DB")
        org.junit.jupiter.api.Assumptions.assumeTrue(
            !realPath.isNullOrBlank(),
            "SHIORI_REAL_DB not set; skipping real-library migration probe",
        )
        val source = File(realPath)
        org.junit.jupiter.api.Assumptions.assumeTrue(source.isFile, "not a file: $realPath")

        val copy = File(dir, "real-copy.db")
        source.copyTo(copy, overwrite = true)

        val versionBefore = ShioriDatabaseFactory.readSchemaVersion(copy)
        val mangasBefore = count(copy, "SELECT COUNT(*) FROM mangas")
        val chaptersBefore = count(copy, "SELECT COUNT(*) FROM chapters")

        val opened = ShioriDatabaseFactory.open(copy)
        try {
            assertEquals(48L, ShioriDatabaseFactory.readSchemaVersion(copy))
            assertTrue(tableNames(copy).contains("chapter_download"))
            assertEquals(mangasBefore, count(copy, "SELECT COUNT(*) FROM mangas"))
            assertEquals(chaptersBefore, count(copy, "SELECT COUNT(*) FROM chapters"))

            println(
                "REAL_LIBRARY_MIGRATION fromV=$versionBefore toV=48 mangas=$mangasBefore chapters=$chaptersBefore",
            )
        } finally {
            ShioriDatabaseFactory.close(opened)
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
