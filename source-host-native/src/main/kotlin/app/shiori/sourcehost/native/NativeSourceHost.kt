package app.shiori.sourcehost.native

import app.shiori.sourcehost.api.ChapterDto
import app.shiori.sourcehost.api.CoverUrlResolver
import app.shiori.sourcehost.api.ExtensionInstallResultDto
import app.shiori.sourcehost.api.ExtensionPreferenceScreenDto
import app.shiori.sourcehost.api.ExtensionPreferenceUpdateDto
import app.shiori.sourcehost.api.ExtensionUninstallResultDto
import app.shiori.sourcehost.api.HostInfo
import app.shiori.sourcehost.api.HostDiagnostics
import app.shiori.sourcehost.api.ImagePayload
import app.shiori.sourcehost.api.InstalledExtensionDto
import app.shiori.sourcehost.api.MangaDto
import app.shiori.sourcehost.api.MangaPageDto
import app.shiori.sourcehost.api.PageDto
import app.shiori.sourcehost.api.SourceDto
import app.shiori.sourcehost.api.SourceHostApi
import app.shiori.sourcehost.api.SourceHostException
import app.shiori.sourcehost.api.filters.FilterListDto
import app.shiori.sourcehost.native.extension.ExtensionIconCache
import app.shiori.sourcehost.native.extension.ExtensionInstaller
import app.shiori.sourcehost.native.extension.ExtensionPreferences
import app.shiori.sourcehost.native.filters.SourceFilterMapper
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import java.nio.file.Path

/**
 * `SourceHostApi` backed by directly-held extension `CatalogueSource` objects.
 *
 * This replaces the Suwayomi GraphQL path: no HTTP round-trip, no host database, no
 * library/updater. Every DTO method is a direct call into the extension instance that the
 * lightweight host loaded itself.
 */
class NativeSourceHost(
    private val extensionsDir: Path,
    private val runtime: AndroidCompatRuntime,
) : SourceHostApi, HostDiagnostics {

    /**
     * T29: icons are extracted once per extension version and cached next to the host's own
     * state (`<hostData>/icon-cache`). The resolver only decodes ZIP/`resources.arsc` bytes; the
     * UI gets a `file:` URI and never loads extension classes.
     */
    private val iconCache: ExtensionIconCache by lazy {
        val root = runCatching { runtime.hostDirectories().requestedRoot }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?.let { Path.of(it) }
            ?: extensionsDir
        ExtensionIconCache(root.resolve("icon-cache"))
    }

    private val loader = ExtensionLoader(extensionsDir) { jar, identity ->
        iconCache.resolve(jar, isApk = false, identity = identity).iconUrl
    }
    private var state: ExtensionLoader.LoadResult? = null
    private val filterFailures = mutableListOf<String>()

    /**
     * T22 installer: writes only into [extensionsDir], verifies a staged jar by loading it, then
     * asks this host to hot-reload the very same [ExtensionLoader] (no process restart).
     */
    private val installer = ExtensionInstaller(
        extensionsDir = extensionsDir,
        loader = loader,
        reload = { reloadLocked() },
        closeLoaders = { loader.close() },
    )

    @Synchronized
    private fun reloadLocked(): ExtensionLoader.LoadResult {
        runtime.start()
        val result = loader.loadAll()
        state = result
        synchronized(filterFailures) { filterFailures.clear() }
        return result
    }

    @Synchronized
    private fun loaded(): ExtensionLoader.LoadResult {
        state?.let { return it }
        runtime.start()
        val result = loader.loadAll()
        state = result
        return result
    }

    private fun find(sourceId: String): ExtensionLoader.Loaded =
        loaded().sources.firstOrNull { it.dto.id == sourceId }
            ?: throw SourceHostException(
                "Source $sourceId is not loaded. Loaded: ${loaded().sources.map { it.dto.id + ':' + it.dto.name }}",
            )

    override suspend fun start(): HostInfo = hostInfo()

    override suspend fun hostInfo(): HostInfo {
        loaded()
        return HostInfo(
            apiVersion = API_VERSION,
            hostVersion = HOST_VERSION,
            serverVersion = "androidcompat-only (no Suwayomi server)",
            baseUrl = "",
            port = 0,
            managed = true,
            dataDir = runtime.hostDirectories().requestedRoot ?: extensionsDir.toString(),
        )
    }

    /**
     * T7: where the emulated Android filesystem lives. Only meaningful after [start]/[listSources];
     * `null` before the runtime booted.
     */
    fun hostDirectoriesReport(): String? =
        runCatching { runtime.hostDirectories().report }.getOrNull()

    override suspend fun listSources(): List<SourceDto> = loaded().sources.map { it.dto }

    override fun loadFailures(): List<String> = loaded().failures

    override fun loadDuplicates(): List<String> = loaded().duplicates

    /**
     * T51/H2: debug-level loader notes (e.g. a source class without a no-arg constructor that the
     * entry class/factory already covers). Never part of [loadFailures]; kept separate so the
     * acceptance report can show that the noise was downgraded rather than dropped.
     */
    fun loadWarnings(): List<String> = loaded().warnings

    override fun filterFailures(): List<String> = synchronized(filterFailures) { filterFailures.toList() }

    override suspend fun popular(sourceId: String, page: Int): MangaPageDto =
        find(sourceId).let { it.source.getPopularManga(page).toDto(sourceId, it.source.coverBaseUrl()) }

    override suspend fun latest(sourceId: String, page: Int): MangaPageDto =
        find(sourceId).let { it.source.getLatestUpdates(page).toDto(sourceId, it.source.coverBaseUrl()) }

    /**
     * Reads the source's live filter list and maps it to DTOs. A failure (unknown filter type,
     * extension bug) is recorded and degrades the source to "no filters" — never to a crash.
     */
    override suspend fun filters(sourceId: String): FilterListDto {
        val source = find(sourceId).source
        return runCatching { SourceFilterMapper.serialize(source.getFilterList()) }
            .getOrElse { error ->
                synchronized(filterFailures) {
                    filterFailures += "${sourceId}:${source.name}: " +
                        "${error::class.java.simpleName}: ${error.message}"
                }
                FilterListDto(
                    filters = emptyList(),
                    unsupportedReason = "${error::class.java.simpleName}: ${error.message}",
                )
            }
    }

    override suspend fun search(
        sourceId: String,
        query: String,
        filters: Any?,
        page: Int,
    ): MangaPageDto = searchWithFilters(sourceId, query, filters as? FilterListDto, page)

    /**
     * Applies [filters] onto the source's *original* FilterList (preserving extension-specific
     * value types), then runs the search. If the payload cannot be applied, the source's default
     * filters are used and the problem is recorded — search still works.
     */
    override suspend fun searchWithFilters(
        sourceId: String,
        query: String,
        filters: FilterListDto?,
        page: Int,
    ): MangaPageDto {
        val source = find(sourceId).source
        val base = source.getFilterList()
        val (applied, failure) = SourceFilterMapper.applyOrBase(base, filters)
        if (failure != null) {
            synchronized(filterFailures) {
                filterFailures += "${sourceId}:${source.name}: apply failed, default filters used: $failure"
            }
        }
        return source.getSearchManga(page, query, applied).toDto(sourceId, source.coverBaseUrl())
    }

    override suspend fun mangaDetails(sourceId: String, url: String): MangaDto {
        val source = find(sourceId).source
        return fetchUpdate(source, url, fetchDetails = true, fetchChapters = false).manga.toDto(sourceId, source.coverBaseUrl())
    }

    override suspend fun chapterList(sourceId: String, mangaUrl: String): List<ChapterDto> {
        val source = find(sourceId).source
        return fetchUpdate(source, mangaUrl, fetchDetails = false, fetchChapters = true)
            .chapters.map { it.toDto() }
    }

    override suspend fun pageList(sourceId: String, chapterUrl: String): List<PageDto> {
        val source = find(sourceId).source
        val chapter = SChapter.create().apply {
            url = chapterUrl
            name = ""
        }
        return PageMapping.toDtos(source.getPageList(chapter), chapterUrl)
    }

    override suspend fun fetchImage(sourceId: String, pageUrl: String): ImagePayload {
        val source = find(sourceId).source
        val imageUrl = if (pageUrl.startsWith("http://") || pageUrl.startsWith("https://")) {
            pageUrl
        } else {
            resolveImageUrl(source, pageUrl)
        }
        fetchSourceImage(source as? HttpSource, imageUrl, runtime.network.client).use { response ->
            if (!response.isSuccessful) {
                throw SourceHostException("Image download failed: HTTP ${response.code} for $imageUrl")
            }
            val bytes = response.body.bytes()
            if (bytes.isEmpty()) throw SourceHostException("Empty image for $imageUrl")
            return ImagePayload(
                bytes = bytes,
                contentType = response.header("Content-Type"),
                sourcePath = pageUrl,
            )
        }
    }

    override fun close() {
        state = null
        runCatching { loader.close() }
    }

    // --- T22: extension install / uninstall / inventory -----------------------------------

    override suspend fun installedExtensions(): List<InstalledExtensionDto> =
        installer.installed(loaded())

    override suspend fun installExtension(filePath: String): ExtensionInstallResultDto =
        installer.install(filePath)

    override suspend fun uninstallExtension(packageName: String): ExtensionUninstallResultDto =
        installer.uninstall(packageName)

    // --- T23: extension settings (PreferenceScreen over IPC) ------------------------------

    /**
     * The extension's own settings, read from `setupPreferenceScreen` and its
     * `source_<id>` SharedPreferences. No cache: extensions may build dependent items from the
     * current values.
     */
    override suspend fun extensionPreferences(sourceId: String): ExtensionPreferenceScreenDto =
        ExtensionPreferences(runtime.context).read(find(sourceId).source)

    override suspend fun setExtensionPreference(
        sourceId: String,
        key: String,
        value: String?,
        values: List<String>?,
    ): ExtensionPreferenceUpdateDto =
        ExtensionPreferences(runtime.context).write(find(sourceId).source, key, value, values)

    private suspend fun fetchUpdate(
        source: CatalogueSource,
        mangaUrl: String,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        val manga = SManga.create().apply { url = mangaUrl }
        return source.getMangaUpdate(manga, emptyList(), fetchDetails, fetchChapters)
    }

    private suspend fun resolveImageUrl(source: CatalogueSource, pageUrl: String): String {
        // Extensions usually put the absolute image URL in Page.url (CopyManga does). When a
        // page carries a separate imageUrl, pageList already surfaced it; this fallback keeps
        // the original path untouched rather than guessing a base URL.
        return pageUrl
    }

    private fun MangasPage.toDto(
        sourceId: String,
        coverBaseUrl: String? = null,
    ): MangaPageDto = MangaPageDto(
        mangas = mangas.map { it.toDto(sourceId, coverBaseUrl) },
        hasNextPage = hasNextPage,
    )

    private fun SManga.toDto(sourceId: String, coverBaseUrl: String? = null): MangaDto = MangaDto(
        id = url.hashCode(),
        sourceId = sourceId,
        url = url,
        title = title,
        artist = artist,
        author = author,
        description = description,
        genre = genre?.split(",")?.map { it.trim() }?.filter { it.isNotBlank() } ?: emptyList(),
        status = statusName(status),
        // T19: extensions sometimes store a site-relative cover path; resolve it in the host so
        // the UI process only ever sees absolute URLs (or null -> placeholder).
        thumbnailUrl = CoverUrlResolver.resolve(thumbnail_url, coverBaseUrl),
        initialized = initialized,
        updateStrategy = update_strategy.name,
    )

    private fun SChapter.toDto(): ChapterDto = ChapterDto(
        id = url.hashCode(),
        name = name,
        url = url,
        chapterNumber = chapter_number,
        scanlator = scanlator,
        dateUpload = date_upload,
        pageCount = -1,
    )

    internal object PageMapping {
        fun toDtos(pages: List<Page>, chapterUrl: String): List<PageDto> =
            pages.mapIndexed { position, page ->
                // A plugin may use its server's 1-based page number as Page.index (e.g. Komga).
                // Readers and downloads need the zero-based position, not that server-side label.
                PageDto(
                    index = position,
                    url = page.url,
                    imageUrl = page.imageUrl ?: page.url,
                    chapterId = chapterUrl.hashCode(),
                )
            }
    }

    /** Base URL a relative cover path should be resolved against (HttpSource sources only). */
    private fun CatalogueSource.coverBaseUrl(): String? = (this as? HttpSource)?.baseUrl

    private fun statusName(status: Int): String = when (status) {
        SManga.ONGOING -> "ONGOING"
        SManga.COMPLETED -> "COMPLETED"
        SManga.LICENSED -> "LICENSED"
        SManga.PUBLISHING_FINISHED -> "PUBLISHING_FINISHED"
        SManga.CANCELLED -> "CANCELLED"
        SManga.ON_HIATUS -> "ON_HIATUS"
        else -> "UNKNOWN"
    }

    companion object {
        const val API_VERSION = 2
        const val HOST_VERSION = "0.2.0-native"
    }
}



