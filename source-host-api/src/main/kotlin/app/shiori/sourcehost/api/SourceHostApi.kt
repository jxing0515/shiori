package app.shiori.sourcehost.api

import app.shiori.sourcehost.api.filters.FilterListDto

/**
 * Process-level information about the extension host.
 *
 * [baseUrl] is the loopback origin the host is reachable at (e.g. `http://127.0.0.1:4567`);
 * [managed] is true when Shiori started the host process itself and is therefore responsible
 * for stopping it. A reused, externally started host is never killed on exit.
 */
data class HostInfo(
    val apiVersion: Int,
    val hostVersion: String,
    val serverVersion: String,
    val baseUrl: String,
    val port: Int,
    val managed: Boolean,
    val dataDir: String,
)

/**
 * A catalog source exposed by one installed extension.
 *
 * [id] is Suwayomi's stable source id (a Kotlin Long rendered as a string: it exceeds the
 * safe integer range of JSON). Nothing here leaks a source-api type to the UI.
 */
data class SourceDto(
    val id: String,
    val name: String,
    val displayName: String,
    val lang: String,
    val supportsLatest: Boolean,
    val contentWarning: String,
    val isConfigurable: Boolean,
    val iconUrl: String?,
    val extensionName: String?,
    val extensionPackage: String?,
    val extensionVersion: String?,
)

data class MangaDto(
    val id: Int,
    val sourceId: String,
    val url: String,
    val title: String,
    val artist: String?,
    val author: String?,
    val description: String?,
    val genre: List<String>,
    val status: String,
    val thumbnailUrl: String?,
    val initialized: Boolean,
    val updateStrategy: String?,
)

data class MangaPageDto(
    val mangas: List<MangaDto>,
    val hasNextPage: Boolean,
)

data class ChapterDto(
    val id: Int,
    val name: String,
    val url: String,
    val chapterNumber: Float,
    val scanlator: String?,
    val dateUpload: Long,
    val pageCount: Int,
)

/**
 * One reader page. [url] is the host-relative path (what [SourceHostApi.fetchImage] takes);
 * [imageUrl] is the absolute URL the UI may load directly (thumbnails/pages).
 */
data class PageDto(
    val index: Int,
    val url: String,
    val imageUrl: String,
    val chapterId: Int,
)

/** Raw image bytes as returned by the host; the caller owns decoding. */
class ImagePayload(
    val bytes: ByteArray,
    val contentType: String?,
    val sourcePath: String,
) {
    val size: Int get() = bytes.size

    override fun toString(): String = "ImagePayload(size=$size, contentType=$contentType, path=$sourcePath)"
}

/**
 * Optional diagnostics an implementation may expose: which extension jars failed to load and
 * which duplicate versions were skipped.
 *
 * Kept separate from [SourceHostApi] so an adapter can show "source unavailable" reasons without
 * depending on the concrete host class (`:source-host-native`), and so a test/fake host can supply
 * the same information.
 */
interface HostDiagnostics {
    fun loadFailures(): List<String>

    fun loadDuplicates(): List<String> = emptyList()

    /** Sources whose filter tree could not be read (they degrade to "no filters"). */
    fun filterFailures(): List<String> = emptyList()
}

/**
 * ADR-0001 D5 `SourceHostApi`, settled as the desktop implementation of the Komikku
 * `CatalogueSource` contract. Every method is a request/response over loopback HTTP to the
 * Suwayomi child process; callers never see that.
 */
interface SourceHostApi : AutoCloseable {

    /** Starts/attaches the host and returns its identity. Idempotent. */
    suspend fun start(): HostInfo

    /** Current host identity; may start it. */
    suspend fun hostInfo(): HostInfo

    /** Sources of all installed extensions (Suwayomi local source included). */
    suspend fun listSources(): List<SourceDto>

    /** `CatalogueSource.getPopularManga`. */
    suspend fun popular(sourceId: String, page: Int): MangaPageDto

    /** `CatalogueSource.getLatestUpdates`. */
    suspend fun latest(sourceId: String, page: Int): MangaPageDto

    /**
     * `CatalogueSource.getSearchManga`. Backwards-compatible entry point: implementations that
     * understand filtering accept a [FilterListDto] in [filters]; anything else is ignored.
     * Prefer [searchWithFilters] for explicit, typed filter forwarding.
     */
    suspend fun search(sourceId: String, query: String, filters: Any?, page: Int): MangaPageDto

    /**
     * The source's filter tree as pure DTO data. Empty (with or without
     * [FilterListDto.unsupportedReason]) means "no filter UI" — the source either has no
     * filters or its filter list could not be read.
     *
     * Default implementation returns [FilterListDto.EMPTY] so existing hosts/adapters keep
     * compiling; the native host overrides it.
     */
    suspend fun filters(sourceId: String): FilterListDto = FilterListDto.EMPTY

    /**
     * `getSearchManga` with a filter tree. [filters] is applied onto the source's *live*
     * FilterList, so extension-specific value types and closures are preserved. When [filters]
     * is null/empty or cannot be applied, the source's default filters are used (search never
     * fails because of a filter problem).
     *
     * Default implementation falls back to [search] for hosts that do not support filters.
     */
    suspend fun searchWithFilters(
        sourceId: String,
        query: String,
        filters: FilterListDto?,
        page: Int,
    ): MangaPageDto = search(sourceId, query, filters, page)

    /** `CatalogueSource.getMangaUpdate(fetchDetails = true)`. */
    suspend fun mangaDetails(sourceId: String, url: String): MangaDto

    /** `CatalogueSource.getMangaUpdate(fetchChapters = true)`. */
    suspend fun chapterList(sourceId: String, mangaUrl: String): List<ChapterDto>

    /** `CatalogueSource.getPageList`. */
    suspend fun pageList(sourceId: String, chapterUrl: String): List<PageDto>

    /** Downloads one page image from the host (used by the reader / page cache). */
    suspend fun fetchImage(sourceId: String, pageUrl: String): ImagePayload

    // --- T22: extension install / uninstall / inventory -----------------------------------
    //
    // The UI never touches extension files itself: the path of the picked `.apk`/`.jar` is sent
    // to the host, which parses, converts (APK -> dex2jar -> jar), verifies, writes atomically
    // and hot-reloads its extension loader. Default implementations keep older/fake hosts
    // (and tests) source-compatible while still failing loudly instead of pretending.

    /**
     * Extensions currently present in the extension directory, including ones that failed to
     * load (with [InstalledExtensionDto.loadError]).
     */
    suspend fun installedExtensions(): List<InstalledExtensionDto> = emptyList()

    /**
     * Installs a `.apk` or `.jar` picked by the user. Never restarts the host process: the
     * extension loader rescans in place. The returned code distinguishes duplicate, downgrade,
     * corrupt file, broken manifest, conversion failure and class-load failure.
     */
    suspend fun installExtension(filePath: String): ExtensionInstallResultDto =
        throw SourceHostException("当前扩展宿主不支持界面安装（$filePath）")

    /** Removes every jar of [packageName] and hot-reloads the source list. */
    suspend fun uninstallExtension(packageName: String): ExtensionUninstallResultDto =
        throw SourceHostException("当前扩展宿主不支持卸载（$packageName）")

    // --- T23: extension-specific settings ------------------------------------------------
    //
    // The host reads the extension's own PreferenceScreen and the values in its `source_<id>`
    // SharedPreferences. Writing goes through that same SharedPreferences, so the extension sees
    // the new value on its next request without a host/UI restart.

    /** Settings tree of [sourceId]; [ExtensionPreferenceScreenDto.supported] is false when none. */
    suspend fun extensionPreferences(sourceId: String): ExtensionPreferenceScreenDto =
        ExtensionPreferenceScreenDto.unsupported(sourceId, "", "当前扩展宿主不支持扩展设置")

    /**
     * Writes one preference. [value] is used for BOOLEAN/LIST/TEXT, [values] for MULTI_SELECT.
     * Returns the refreshed screen so the UI can re-render dependent items.
     */
    suspend fun setExtensionPreference(
        sourceId: String,
        key: String,
        value: String?,
        values: List<String>? = null,
    ): ExtensionPreferenceUpdateDto = ExtensionPreferenceUpdateDto(
        ok = false,
        code = ExtensionPreferenceUpdateCode.NOT_CONFIGURABLE,
        message = "当前扩展宿主不支持扩展设置",
    )
}

/** Transport/host-level failure, already translated out of GraphQL/Suwayomi terms. */
open class SourceHostException(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

/**
 * The host's fixed loopback port is taken by something that is not a healthy Suwayomi
 * instance. Suwayomi's own instance mutex watches 4567, so it refuses to start on a
 * fallback port while another process owns that port - the message tells the user what to
 * free instead of surfacing a raw bind failure.
 */
class PortConflictException(
    val port: Int,
    message: String,
    cause: Throwable? = null,
) : SourceHostException(message, cause)
