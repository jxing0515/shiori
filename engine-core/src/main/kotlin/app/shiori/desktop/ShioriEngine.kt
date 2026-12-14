package app.shiori.desktop

import app.shiori.desktop.data.DesktopBackupStore
import app.shiori.desktop.data.DesktopStorageUsageStore
import app.shiori.desktop.data.DownloadsController
import app.shiori.desktop.data.LibraryUpdateScheduler
import app.shiori.desktop.data.SqlCategoryStore
import app.shiori.desktop.data.SqlHistoryStore
import app.shiori.desktop.data.SqlLibraryStore
import app.shiori.desktop.data.SqlLibraryUpdateErrorStore
import app.shiori.desktop.data.SqlMangaDetailStore
import app.shiori.desktop.data.SqlLibraryUpdateRunner
import app.shiori.desktop.data.SqlSortTagStore
import app.shiori.desktop.data.SqlStatisticsStore
import app.shiori.desktop.data.SqlUpdatesStore
import app.shiori.desktop.reader.ProgressAwareCatalogue
import app.shiori.desktop.reader.ReaderDataBridge
import app.shiori.desktop.reader.ShioriImageLoaders
import app.shiori.desktop.settings.DesktopSettingsActions
import app.shiori.desktop.settings.DesktopSettingsStore
import app.shiori.desktop.settings.ScheduledUpdateSettings
import app.shiori.desktop.settings.SettingsBootstrap
import app.shiori.desktop.source.ExtensionCatalogue
import app.shiori.desktop.source.ExtensionChapterPageSource
import app.shiori.desktop.source.ExtensionDirectory
import app.shiori.desktop.source.OfflineFirstChapterPageSource
import app.shiori.desktop.source.RemoteExtensionManager
import app.shiori.desktop.source.SourceKeys
import app.shiori.desktop.source.SqlChapterIdResolver
import app.shiori.sourcehost.api.SourceHostApi
import app.shiori.sourcehost.ipc.RemoteSourceHost
import app.shiori.ui.model.ShioriBuildInfo
import app.shiori.ui.reader.ChapterPageSource
import app.shiori.ui.reader.ReaderProgressStore
import coil3.ImageLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import shiori.log.JvmLog
import shiori.log.JvmLogLevel
import tachiyomi.data.ShioriDataLayer
import tachiyomi.data.download.DownloadEngine
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

/**
 * The application's engine object graph — everything the app needs **except** the UI (T43).
 *
 * This used to be `ShioriRuntime` inside `:desktop`, which meant the only way to build the graph
 * was a module that also carried Compose and the Compose window. It now lives in `:engine-core`,
 * which has no Compose / `:ui-shiori` / `:ui-komikku` on its classpath, so the same graph can be
 * driven by the future `:engine-server` (HTTP) and by tests with no display at all.
 *
 * Two construction entry points:
 *
 *  - [start] — production: `DataLocator` decides the data directory, extensions resolve exactly as
 *    before (portable marker → `<data>/extensions`, otherwise the platform Suwayomi directory), and
 *    the host is a [RemoteSourceHost] — a client for a **separate JVM**.
 *  - [start] with an explicit `dataDir` / `host` — the injection point. Passing a `SourceHostApi`
 *    means no child host is launched and no network is touched by construction; the engine uses the
 *    supplied host as-is and closes it in [close]. `:engine-server --host-fixture` and the
 *    `:engine-core` tests use this.
 *
 * Process boundary: production `host` is a [RemoteSourceHost]; this class must never import
 * `:source-host-native`, `:source-api` or any androidcompat class. The engine only speaks the
 * framed IPC protocol through [SourceHostApi].
 *
 * Compose-side wiring stays in `:desktop`: `app.shiori.desktop.ShioriWindowContent` reads these
 * fields and provides the CompositionLocals. `close()` order is documented in [close].
 */
class ShioriEngine private constructor(
    val dataDir: File,
    val extensions: ExtensionDirectory.Resolved,
    val data: ShioriDataLayer,
    /**
     * The extension-host seam. Production value is a [RemoteSourceHost] (out-of-process); tests and
     * `:engine-server --host-fixture` inject their own [SourceHostApi] — see [start].
     */
    val host: SourceHostApi,
    val catalogue: ProgressAwareCatalogue,
    val libraryStore: SqlLibraryStore,
    val historyStore: SqlHistoryStore,
    val updatesStore: SqlUpdatesStore,
    /** T16: statistics screen over StatisticsRepository.snapshot(). */
    val statisticsStore: SqlStatisticsStore,
    /** T14: category management + sort tags over the existing repositories/preferences. */
    val categoryStore: SqlCategoryStore,
    val sortTagStore: SqlSortTagStore,
    val settingsStore: DesktopSettingsStore,
    val settingsActions: DesktopSettingsActions,
    val updateRunner: SqlLibraryUpdateRunner,
    /** T42: periodic update check settings (switch + interval + persisted next run time). */
    val scheduledUpdateSettings: ScheduledUpdateSettings,
    /** T42: the coroutine scheduler that calls [updateRunner] on its saved schedule. */
    val libraryUpdateScheduler: LibraryUpdateScheduler,
    /** T26: 更新失败列表 over `library_update_error` + `library_update_error_message`. */
    val libraryUpdateErrorStore: SqlLibraryUpdateErrorStore,
    val pageSource: ChapterPageSource,
    val progressStore: ReaderProgressStore,
    /** T78: decorate source details (manga + chapter rows) so local-source reading saves progress. */
    val readerBridge: ReaderDataBridge,
    /** T13: offline reading — owns the download queue the reader prefers over the host. */
    val downloadEngine: DownloadEngine,
    /** T17: download queue/management UI seam over [downloadEngine]. */
    val downloads: DownloadsController,
    /** T24: detail-page write side (edits / chapter flags / batch read / removal teardown). */
    val mangaDetailStore: SqlMangaDetailStore,
    val imageLoader: ImageLoader,
    val buildInfo: ShioriBuildInfo,
    /** T35: 数据与存储 — measures the four real directories on demand. */
    val storageUsage: DesktopStorageUsageStore,
    /** T38: 备份与恢复 — the T25 engine behind the `:ui-shiori` port (file IO stays here). */
    val backupStore: DesktopBackupStore,
    /** T22: install/upgrade/uninstall over the out-of-process host (never loads extension code). */
    val extensionManager: RemoteExtensionManager,
    private val appScope: CoroutineScope,
) : AutoCloseable {

    /** Human-readable extension status for the browse screen. */
    val extensionHint: String = ExtensionDirectory.installHint(extensions)

    val sourceHost: SourceHostApi get() = host

    /**
     * Shuts the graph down in dependency order (T43 — the same order as the old `ShioriRuntime`):
     *
     *  1. [libraryUpdateScheduler] — stop scheduling before the database/host it uses go away;
     *  2. [downloadEngine] — it writes through the database handler that [data] closes last;
     *  3. [host] — the child JVM (no-op for an injected host);
     *  4. [appScope] — cancel the store/controller coroutines;
     *  5. [imageLoader] — after the UI stopped asking for pages, before the data dir disappears;
     *  6. [data] — the SQLDelight layer.
     *
     * Every step is `runCatching`: a failure in one does not skip the rest. Calling `close()` twice
     * is safe (every step is idempotent or swallows the second call).
     */
    override fun close() {
        // Stop scheduling before the database/host it uses go away.
        runCatching { libraryUpdateScheduler.close() }
        // Downloads first: the engine writes through the database handler that close() below shuts.
        runCatching { downloadEngine.close() }
        runCatching { host.close() }
        runCatching { appScope.cancel() }
        runCatching { imageLoader.shutdown() }
        runCatching { data.close() }
    }

    companion object {
        /**
         * Production entry point: process defaults from [DataLocator] + a [RemoteSourceHost] child
         * JVM (started lazily on the first host call, exactly as before T43).
         */
        fun start(): ShioriEngine {
            val dataDir = DataLocator.ensureDataDir()
            val portable = DataLocator.mode == DataLocator.Mode.PORTABLE
            val extensions = ExtensionDirectory.resolve(dataDir, portable = portable)
            return build(dataDir = dataDir, extensions = extensions, injectedHost = null)
        }

        /**
         * Explicit entry point for `:engine-server` and tests.
         *
         * @param dataDir the data root; created if missing. When nothing else is passed the engine
         *   still resolves extensions like the app does and still creates a [RemoteSourceHost].
         * @param host inject a [SourceHostApi] (test fake, in-process host, HTTP-host fixture) to
         *   keep the construction fully offline: **no child JVM is spawned and no network call is
         *   made by building the graph**. The engine takes ownership and closes it.
         * @param extensionsDir explicit extension directory (jar scanning only); `null` resolves via
         *   [ExtensionDirectory.resolve] against [dataDir].
         */
        fun start(
            dataDir: Path,
            host: SourceHostApi? = null,
            extensionsDir: Path? = null,
        ): ShioriEngine {
            val dir = Files.createDirectories(dataDir)
            val extensions = extensionsDir
                ?.let(ExtensionDirectory::resolveExplicit)
                ?: ExtensionDirectory.resolve(dir, portable = false)
            return build(dataDir = dir, extensions = extensions, injectedHost = host)
        }

        private fun build(
            dataDir: Path,
            extensions: ExtensionDirectory.Resolved,
            injectedHost: SourceHostApi?,
        ): ShioriEngine {
            val dataDirFile = dataDir.toFile()
            val data = ShioriDataLayer.open(dataDirFile)
            // Upstream entities resolve custom-manga edits lazily through Injekt; register first.
            data.registerInjekt()

            // T7: in portable mode the package-local `data/extensions` wins even when empty, so a
            // moved zip never reaches for %LOCALAPPDATA%\Tachidesk. [start] resolves that above.
            val extensionHint = ExtensionDirectory.installHint(extensions)

            // Out-of-process host by default: nothing Android/Suwayomi is linked into this JVM.
            // An injected host (tests / :engine-server fixture) never spawns the child JVM.
            val host: SourceHostApi = injectedHost
                ?: RemoteSourceHost(dataDir = dataDir, extensionsDir = extensions.directory)
            val extensionCatalogue = ExtensionCatalogue(
                host = host,
                extensionListStatus = extensionHint,
                extensionDirectory = extensions.directory.toString(),
            )
            val bridge = ReaderDataBridge(data, sourceKey = SourceKeys.resolver())
            val catalogue = ProgressAwareCatalogue(extensionCatalogue, bridge)

            val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            // T13: offline reading. Downloaded chapters are served from
            // `<dataDir>/downloads` and never touch the host; everything else keeps going through
            // the extension host exactly as before.
            // T15: the download directory and concurrency are user settings. The directory is read
            // once here (a change applies on the next start); concurrency is also applied at
            // runtime through DownloadEngine.setConcurrency when the settings page changes it.
            val settingsPreferences = data.preferences
            val downloadsRoot = Files.createDirectories(dataDir.resolve(DataLocator.DOWNLOADS_DIR_NAME))
                .toFile()
            val downloadsDir = SettingsBootstrap.downloadsDir(
                preferences = settingsPreferences,
                defaultDir = downloadsRoot,
            )
            val initialConcurrency = SettingsBootstrap.downloadConcurrency(settingsPreferences)
            val downloadEngine = data.downloadEngine(
                host = host,
                downloadsRoot = downloadsDir,
                concurrency = initialConcurrency,
                // Pages of Komikku-style `.cbz` chapters are extracted here; it lives under the
                // app cache so "清除缓存" also clears it.
                archiveCacheRoot = File(dataDirFile, "cache/archive-pages"),
            )
            // Resume chapters a previous process left QUEUING/DOWNLOADING. Fire-and-forget: this
            // only schedules work, it does not wait for a transfer.
            runBlocking { downloadEngine.restore() }
            // T17: UI-facing queue seam (real-time snapshot + downloaded aggregation).
            val downloads = DownloadsController(
                engine = downloadEngine,
                data = data,
                bridge = bridge,
                scope = appScope,
            )
            // T24: edits (`edits.json`), chapter flags and batch read/write over the same
            // repositories the reader and the shelf use — no second store.
            val mangaDetailStore = SqlMangaDetailStore(
                data = data,
                deleteDownloadedChapter = { chapterId -> downloadEngine.remove(chapterId) },
            )
            val pageSource: ChapterPageSource = OfflineFirstChapterPageSource(
                remote = ExtensionChapterPageSource(host),
                downloads = downloadEngine,
                chapterIds = SqlChapterIdResolver(
                    mangaRepository = data.mangaRepository,
                    chapterRepository = data.chapterRepository,
                    sourceKey = SourceKeys.resolver(),
                ),
            )

            // T34: the "已下载的章节数" badge asks the download engine, which owns what is really
            // on disk (T17 aggregation), instead of the shelf scanning the filesystem.
            val libraryStore = SqlLibraryStore(
                data = data,
                scope = appScope,
                downloadedChapterCounts = {
                    downloadEngine.downloadedLibrary().mangas.associate { it.mangaId to it.chapters.size }
                },
            )
            // T10: history / updates / manual update check, all over the existing repositories.
            val historyStore = SqlHistoryStore(data, appScope)
            // T15: settings + advanced-page side effects (real paths and repositories).
            val settingsStore = DesktopSettingsStore(
                preferences = data.preferences,
                downloadEngine = downloadEngine,
                scope = appScope,
            )
            val settingsActions = DesktopSettingsActions(
                data = data,
                historyStore = historyStore,
                dataDir = dataDirFile,
                cacheDir = File(dataDirFile, "cache"),
                downloadsDir = downloadsDir,
            )
            val updatesStore = SqlUpdatesStore(data, appScope)
            val statisticsStore = SqlStatisticsStore(data)
            // T14: categories live in `categories`/`mangas_categories`; sort tags in the library
            // preferences (upstream format). No extra storage.
            val categoryStore = SqlCategoryStore(data)
            val sortTagStore = SqlSortTagStore(data)
            appScope.launch {
                runCatching { categoryStore.refresh() }
                runCatching { sortTagStore.refresh() }
            }
            val updateRunner = SqlLibraryUpdateRunner(data, host)
            // T42: periodic update check — the desktop replacement for Komikku's WorkManager job
            // (`LibraryUpdateJob`). Both the switch/interval and the next run time are persisted;
            // the loop shares `updateRunner` with the manual "检查更新" button, whose single-flight
            // guard means the two can never hit the sources at the same time.
            val scheduledUpdateSettings = ScheduledUpdateSettings(settingsPreferences)
            val libraryUpdateScheduler = LibraryUpdateScheduler(
                settings = scheduledUpdateSettings,
                runner = updateRunner,
                scope = appScope,
            )
            libraryUpdateScheduler.start()
            // T26: failure rows the runner writes, read back for 更新失败列表.
            val libraryUpdateErrorStore = SqlLibraryUpdateErrorStore(
                data = data,
                host = host,
                scope = appScope,
            )
            val imageLoader = ShioriImageLoaders.build(
                cacheDir = File(dataDirFile, "cache/images"),
                hostDownload = { sourceId, pageUrl -> host.fetchImage(sourceId, pageUrl).bytes },
            )
            val buildInfo = ShioriAppInfo.buildInfo(dataDir)
            // T35: the same paths the database, logger, download engine and Coil cache use.
            val storageUsage = DesktopStorageUsageStore(
                dataDir = dataDirFile,
                logDir = File(dataDirFile, "logs"),
                downloadsDir = downloadsDir,
                cacheDir = File(dataDirFile, "cache"),
            )
            val extensionManager = RemoteExtensionManager(host, extensions.directory.toString())
            // T38: the backup engine over this data directory. The UI only sees the port; the zip
            // and database work happens on IO inside DesktopBackupStore.
            val backupStore = DesktopBackupStore(data.backupManager(ShioriAppInfo.VERSION))

            val injected = injectedHost != null
            JvmLog.log(
                JvmLogLevel.INFO.priority,
                "ShioriEngine",
                "Shiori ${ShioriAppInfo.VERSION} ${dataDirReport(dataDir, injected)} | " +
                    "${extensions.report} | " +
                    "host=${if (injected) "injected(${host::class.simpleName})" else "out-of-process(remote)"}",
            )

            return ShioriEngine(
                dataDir = dataDirFile,
                extensions = extensions,
                data = data,
                host = host,
                catalogue = catalogue,
                libraryStore = libraryStore,
                historyStore = historyStore,
                updatesStore = updatesStore,
                statisticsStore = statisticsStore,
                categoryStore = categoryStore,
                sortTagStore = sortTagStore,
                settingsStore = settingsStore,
                settingsActions = settingsActions,
                updateRunner = updateRunner,
                scheduledUpdateSettings = scheduledUpdateSettings,
                libraryUpdateScheduler = libraryUpdateScheduler,
                libraryUpdateErrorStore = libraryUpdateErrorStore,
                pageSource = pageSource,
                progressStore = bridge,
                readerBridge = bridge,
                downloadEngine = downloadEngine,
                downloads = downloads,
                mangaDetailStore = mangaDetailStore,
                imageLoader = imageLoader,
                buildInfo = buildInfo,
                storageUsage = storageUsage,
                backupStore = backupStore,
                extensionManager = extensionManager,
                appScope = appScope,
            )
        }

        /**
         * The startup log line keeps reporting how the data root was chosen. For an injected
         * `dataDir` (engine-server / tests) the process-level [DataLocator] would describe a
         * different directory, so report the effective one instead of a lie.
         */
        private fun dataDirReport(dataDir: Path, injected: Boolean): String = if (injected) {
            "dataDir=$dataDir mode=explicit"
        } else {
            DataLocator.resolve().report
        }
    }
}
