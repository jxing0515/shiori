package tachiyomi.data

import app.shiori.sourcehost.api.SourceHostApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import shiori.log.JvmLog
import tachiyomi.core.common.preference.JvmPreferenceStore
import tachiyomi.data.backup.BackupManager
import tachiyomi.data.category.CategoryRepositoryImpl
import tachiyomi.data.chapter.ChapterRepositoryImpl
import tachiyomi.data.download.DownloadEngine
import tachiyomi.data.download.DownloadEngineImpl
import tachiyomi.data.download.defaultArchiveCacheRoot
import tachiyomi.data.history.HistoryRepositoryImpl
import tachiyomi.data.libraryUpdateError.LibraryUpdateErrorRepositoryImpl
import tachiyomi.data.libraryUpdateError.LibraryUpdateErrorWithRelationsRepositoryImpl
import tachiyomi.data.libraryUpdateErrorMessage.LibraryUpdateErrorMessageRepositoryImpl
import tachiyomi.data.manga.CustomMangaRepositoryImpl
import tachiyomi.data.manga.FavoritesEntryRepositoryImpl
import tachiyomi.data.manga.MangaMergeRepositoryImpl
import tachiyomi.data.manga.MangaMetadataRepositoryImpl
import tachiyomi.data.manga.MangaRepositoryImpl
import tachiyomi.data.source.FeedSavedSearchRepositoryImpl
import tachiyomi.data.source.SavedSearchRepositoryImpl
import tachiyomi.data.source.StubSourceRepositoryImpl
import tachiyomi.data.track.TrackRepositoryImpl
import tachiyomi.data.stats.StatisticsRepository
import tachiyomi.data.stats.StatisticsRepositoryImpl
import tachiyomi.data.updates.LibraryUpdateChecker
import tachiyomi.data.updates.UpdatesRepositoryImpl
import tachiyomi.domain.category.repository.CategoryRepository
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.libraryUpdateError.repository.LibraryUpdateErrorRepository
import tachiyomi.domain.libraryUpdateError.repository.LibraryUpdateErrorWithRelationsRepository
import tachiyomi.domain.libraryUpdateErrorMessage.repository.LibraryUpdateErrorMessageRepository
import tachiyomi.domain.manga.interactor.GetCustomMangaInfo
import tachiyomi.domain.manga.repository.CustomMangaRepository
import tachiyomi.domain.manga.repository.FavoritesEntryRepository
import tachiyomi.domain.manga.repository.MangaMergeRepository
import tachiyomi.domain.manga.repository.MangaMetadataRepository
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.repository.FeedSavedSearchRepository
import tachiyomi.domain.source.repository.SavedSearchRepository
import tachiyomi.domain.source.repository.StubSourceRepository
import tachiyomi.domain.track.repository.TrackRepository
import tachiyomi.domain.updates.repository.UpdatesRepository
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingletonFactory
import java.io.File

/**
 * Desktop composition root for the data layer (T3).
 *
 * One instance per process:
 *
 * ```kotlin
 * val data = ShioriDataLayer.open(File(System.getenv("APPDATA"), "Shiori"))
 * data.registerInjekt()
 * // ... UI uses data.mangaRepository / data.chapterRepository / ...
 * data.close()
 * ```
 *
 * It wires the pieces that used to be Android-only in `eu.kanade.tachiyomi.di.AppModule`:
 * preference store (SharedPreferences -> [JvmPreferenceStore]), SQLDelight JDBC database
 * ([ShioriDatabaseFactory]), the JVM database handler and every repository implementation,
 * plus the JVM logging file sink.
 *
 * Not wired here: `SourceRepositoryImpl` needs `tachiyomi.domain.source.service.SourceManager`,
 * which is owned by the extension host (ADR-0001 D5, T2). `ReleaseServiceImpl` /
 * extension-store repositories are deferred (see data/PORT_MANIFEST.md).
 */
class ShioriDataLayer private constructor(
    val dataDir: File,
    val preferences: JvmPreferenceStore,
    val opened: ShioriDatabaseFactory.Opened,
    private val customMangaRepositoryImpl: CustomMangaRepositoryImpl,
) : AutoCloseable {

    val database: Database get() = opened.database
    val driver get() = opened.driver
    val handler: DatabaseHandler get() = opened.handler

    /** User metadata overrides (`custom/edits.json`) — the concrete type also powers T25 backups. */
    val customMangaEdits: CustomMangaRepositoryImpl get() = customMangaRepositoryImpl
    val customMangaRepository: CustomMangaRepository get() = customMangaRepositoryImpl

    val mangaRepository: MangaRepository = MangaRepositoryImpl(handler)
    val chapterRepository: ChapterRepository = ChapterRepositoryImpl(handler)
    val historyRepository: HistoryRepository = HistoryRepositoryImpl(handler)
    val categoryRepository: CategoryRepository = CategoryRepositoryImpl(handler)
    val trackRepository: TrackRepository = TrackRepositoryImpl(handler)
    val updatesRepository: UpdatesRepository = UpdatesRepositoryImpl(handler)
    val mangaMergeRepository: MangaMergeRepository = MangaMergeRepositoryImpl(handler)
    val mangaMetadataRepository: MangaMetadataRepository = MangaMetadataRepositoryImpl(handler)
    val favoritesEntryRepository: FavoritesEntryRepository = FavoritesEntryRepositoryImpl(handler)
    val savedSearchRepository: SavedSearchRepository = SavedSearchRepositoryImpl(handler)
    val feedSavedSearchRepository: FeedSavedSearchRepository = FeedSavedSearchRepositoryImpl(handler)
    val stubSourceRepository: StubSourceRepository = StubSourceRepositoryImpl(handler)
    val libraryUpdateErrorRepository: LibraryUpdateErrorRepository = LibraryUpdateErrorRepositoryImpl(handler)
    val libraryUpdateErrorWithRelationsRepository: LibraryUpdateErrorWithRelationsRepository =
        LibraryUpdateErrorWithRelationsRepositoryImpl(handler)
    val libraryUpdateErrorMessageRepository: LibraryUpdateErrorMessageRepository =
        LibraryUpdateErrorMessageRepositoryImpl(handler)

    /**
     * T11: aggregate counters for the Statistics screen (real SQL aggregates, no UI coupling).
     */
    val statisticsRepository: StatisticsRepository = StatisticsRepositoryImpl(
        handler = handler,
        categoryRepository = categoryRepository,
        historyRepository = historyRepository,
    )

    /**
     * T11: builds a one-shot library update checker on top of the given host.
     *
     * The caller passes the same `SourceHostApi` the rest of the app uses (`RemoteSourceHost`
     * over IPC on desktop), so the check never loads extension code in-process. A new checker
     * per check is fine — it is stateless.
     */
    fun libraryUpdateChecker(host: SourceHostApi): LibraryUpdateChecker = LibraryUpdateChecker(
        host = host,
        mangaRepository = mangaRepository,
        chapterRepository = chapterRepository,
    )

    /**
     * T12: builds the download engine.
     *
     * @param downloadsRoot `<DataLocator.dataDir>/downloads` (portable mode resolves inside the
     *   application folder, so this stays the single path source).
     * @param concurrency how many chapters may download at once (1–8, default 3).
     * @param scope lifecycle owner; [DownloadEngine.close] cancels it.
     * @param archiveCacheRoot where pages of Komikku-style `.cbz` chapters are extracted; the app
     *   passes its cache directory, tests/embedded uses get the OS temp directory.
     */
    fun downloadEngine(
        host: SourceHostApi,
        downloadsRoot: File,
        concurrency: Int = DownloadEngineImpl.DEFAULT_CONCURRENCY,
        scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        archiveCacheRoot: File = defaultArchiveCacheRoot(),
    ): DownloadEngine = DownloadEngineImpl(
        handler = handler,
        chapterRepository = chapterRepository,
        host = host,
        downloadsRoot = downloadsRoot,
        scope = scope,
        concurrency = concurrency,
        archiveCacheRoot = archiveCacheRoot,
    )

    /**
     * T25: builds the local backup/restore engine for this data directory.
     *
     * @param appVersion version recorded in the backup manifest (e.g. `ShioriAppInfo.VERSION`).
     *   `:data` must not depend on the desktop module, so the caller passes it in.
     */
    fun backupManager(appVersion: String): BackupManager = BackupManager(
        database = database,
        handler = handler,
        preferences = preferences,
        customManga = customMangaRepositoryImpl,
        appVersion = appVersion,
    )

    /**
     * Registers the runtime dependencies that upstream entities pull through `injectLazy`
     * (`Manga`/`MangaCover`/`HistoryWithRelations` -> custom manga edits). Call once, before
     * constructing or reading any `Manga`, otherwise those lazy lookups throw.
     */
    fun registerInjekt() {
        runCatching { Injekt.addSingletonFactory { GetCustomMangaInfo(customMangaRepository) } }
    }

    override fun close() {
        ShioriDatabaseFactory.close(opened)
        JvmLog.detachFile()
    }

    companion object {
        /**
         * @param dataDir desktop data directory (`%APPDATA%\Shiori` on Windows).
         */
        fun open(dataDir: File): ShioriDataLayer {
            dataDir.mkdirs()

            JvmLog.attachFile(File(dataDir, "logs/shiori.log"))
            JvmLog.setMinimumLevel(shiori.log.JvmLogLevel.DEBUG)

            val preferences = JvmPreferenceStore(File(dataDir, "config/preferences.json"))
            val opened = ShioriDatabaseFactory.open(File(dataDir, "databases/shiori.db"))
            val customMangaRepository = CustomMangaRepositoryImpl(File(dataDir, "custom"))

            return ShioriDataLayer(
                dataDir = dataDir,
                preferences = preferences,
                opened = opened,
                customMangaRepositoryImpl = customMangaRepository,
            )
        }
    }
}
