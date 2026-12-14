package tachiyomi.data

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import java.io.File
import java.sql.DriverManager

/**
 * Desktop database bootstrap — the JVM replacement for the Android side's
 * `AndroidSqliteDriver` + `AndroidSqliteDriver.Callback` construction in
 * `eu.kanade.tachiyomi.di.AppModule`.
 *
 * - driver: SQLDelight `sqlite-driver` (JDBC) over xerial `sqlite-jdbc` 3.50.3.0
 *   (proven standalone in `_spike/sql`, ADR-0001 D4).
 * - pragmas copied from upstream's onOpen callback: `foreign_keys = ON`,
 *   `journal_mode = WAL`, `synchronous = NORMAL` (+ `busy_timeout` for the desktop process).
 * - schema versioning uses SQLite's `user_version`, so opening an existing 1.x file after a
 *   restart neither recreates nor wipes it.
 * - column adapters are exactly the upstream ones from `DatabaseAdapter.kt`.
 */
object ShioriDatabaseFactory {

    data class Opened(
        val database: Database,
        val driver: SqlDriver,
        val handler: JvmDatabaseHandler,
    )

    fun open(databaseFile: File): Opened {
        databaseFile.parentFile?.mkdirs()

        val schemaVersion = Database.Schema.version
        val existingVersion = readSchemaVersion(databaseFile)

        val driver = JdbcSqliteDriver("jdbc:sqlite:${databaseFile.absolutePath}")
        configurePragmas(driver)

        if (existingVersion == 0L) {
            Database.Schema.create(driver)
            driver.execute(null, "PRAGMA user_version = $schemaVersion", 0)
        } else if (existingVersion < schemaVersion) {
            Database.Schema.migrate(driver, existingVersion, schemaVersion)
            driver.execute(null, "PRAGMA user_version = $schemaVersion", 0)
        }

        val database = Database(
            driver = driver,
            chaptersAdapter = Chapters.Adapter(
                memoAdapter = MemoColumnAdapter,
            ),
            historyAdapter = History.Adapter(
                last_readAdapter = DateColumnAdapter,
            ),
            mangasAdapter = Mangas.Adapter(
                genreAdapter = StringListColumnAdapter,
                update_strategyAdapter = UpdateStrategyColumnAdapter,
                memoAdapter = MemoColumnAdapter,
            ),
        )

        val handler = JvmDatabaseHandler(database, driver)
        return Opened(database, driver, handler)
    }

    fun close(opened: Opened) {
        runCatching { opened.driver.close() }
    }

    private fun configurePragmas(driver: SqlDriver) {
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        driver.execute(null, "PRAGMA journal_mode = WAL", 0)
        driver.execute(null, "PRAGMA synchronous = NORMAL", 0)
        driver.execute(null, "PRAGMA busy_timeout = 5000", 0)
    }

    /**
     * Reads `PRAGMA user_version` with a short-lived JDBC connection before SQLDelight
     * creates its driver, so a restart can tell "brand new file" from "existing library".
     */
    fun readSchemaVersion(databaseFile: File): Long {
        if (!databaseFile.isFile || databaseFile.length() == 0L) return 0L

        return runCatching {
            DriverManager.getConnection("jdbc:sqlite:${databaseFile.absolutePath}").use { connection ->
                connection.createStatement().use { statement ->
                    statement.executeQuery("PRAGMA user_version").use { resultSet ->
                        if (resultSet.next()) resultSet.getLong(1) else 0L
                    }
                }
            }
        }.getOrDefault(0L)
    }
}
