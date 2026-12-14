package app.shiori.desktop.source

import app.shiori.sourcehost.api.ChapterDto
import app.shiori.sourcehost.api.MangaDto
import app.shiori.sourcehost.api.MangaPageDto
import app.shiori.sourcehost.api.HostDiagnostics
import app.shiori.sourcehost.api.SourceHostApi
import app.shiori.ui.data.Catalogue
import app.shiori.ui.data.CatalogueDiagnostics
import app.shiori.ui.data.CatalogueException
import app.shiori.ui.data.ExtensionDiagnostics
import app.shiori.ui.model.BrowseOrder
import app.shiori.ui.model.CataloguePage
import app.shiori.ui.model.ChapterItem
import app.shiori.ui.model.MangaDetails
import app.shiori.ui.model.MangaStatus
import app.shiori.ui.model.MangaSummary
import app.shiori.ui.model.SourceRef
import shiori.log.JvmLog
import shiori.log.JvmLogLevel
import java.io.File

/**
 * `Catalogue` backed by the lightweight extension host (T2R / `:source-host-native`).
 *
 * This is the T6 replacement for `DemoCatalogue`: the screens do not change, only the binding in
 * `Main.kt`. Every value crossing this class is a `SourceHostApi` DTO or a Shiori UI model — no
 * `CatalogueSource`, no `android.*`, no Suwayomi class.
 *
 * Chapter URLs are forwarded **verbatim** ([ChapterDto.url] -> [ChapterItem.url]). That is a
 * correctness requirement, not cosmetics: `ReaderDataBridge` stores reading progress keyed by
 * `(manga url, chapter url)` in the database, so any normalisation here would make the reader
 * save progress for a chapter the detail screen cannot find again.
 *
 * T30: diagnostics are split by audience. The browse screen gets one summary line
 * ([ExtensionDiagnostics.summary]); the full load-failure text, skipped duplicate versions and
 * the extension directory are exposed through [CatalogueDiagnostics] and rendered in
 * 设置 → 高级 → 扩展诊断. Extensions whose classes cannot be instantiated on a bare JVM are
 * still counted in the summary — a failed extension must not look like a missing one.
 */
class ExtensionCatalogue(
    private val host: SourceHostApi,
    /** One-line description of the extension directory (diagnostics page only since T30). */
    private val extensionListStatus: String? = null,
    /** Directory the host reads extensions from; shown on the diagnostics page. */
    private val extensionDirectory: String? = null,
) : Catalogue, CatalogueDiagnostics {

    override val description: String = "扩展宿主 · AndroidCompat 轻量加载器（无 Suwayomi 服务）"

    override val isDemo: Boolean = false

    @Volatile
    private var cachedNotices: List<String> = emptyList()

    /** Console/acceptance-facing lines; the browse UI no longer renders these (T30). */
    override val notices: List<String> get() = cachedNotices

    @Volatile
    private var cachedDiagnostics: ExtensionDiagnostics? = null

    override val diagnostics: ExtensionDiagnostics? get() = cachedDiagnostics

    override suspend fun sources(): List<SourceRef> = guard("读取扩展源") {
        val dtos = host.listSources()
        val diagnostics = host as? HostDiagnostics
        val failures = diagnostics?.loadFailures().orEmpty()
        val duplicates = diagnostics?.loadDuplicates().orEmpty()
        val filterFailures = diagnostics?.filterFailures().orEmpty()

        cachedNotices = buildList {
            extensionListStatus?.let(::add)
            if (dtos.isEmpty()) {
                add("未发现任何扩展源：可在 设置 → 扩展 选择 .apk/.jar 安装（安装后无需重启）")
            }
        }
        cachedDiagnostics = ExtensionDiagnostics(
            availableSources = dtos.size,
            failures = failures,
            duplicates = duplicates,
            filterFailures = filterFailures,
            extensionDirectory = extensionDirectory,
            extensionStatus = extensionListStatus,
            summary = summaryLine(dtos.size, failures.size, duplicates.size),
        )
        dtos.map { it.toRef() }
    }

    override suspend fun refreshDiagnostics(): ExtensionDiagnostics? {
        sources()
        return cachedDiagnostics
    }

    override suspend fun popular(sourceId: String, page: Int): CataloguePage =
        guard("加载热门（源 $sourceId）") { host.popular(sourceId, page).toPage() }

    override suspend fun latest(sourceId: String, page: Int): CataloguePage =
        guard("加载最新（源 $sourceId）") { host.latest(sourceId, page).toPage() }

    override suspend fun search(sourceId: String, query: String, page: Int): CataloguePage =
        guard("搜索「$query」（源 $sourceId）") { host.search(sourceId, query, null, page).toPage() }

    override suspend fun details(sourceId: String, mangaUrl: String): MangaDetails =
        guard("加载详情（源 $sourceId）") {
            val manga = host.mangaDetails(sourceId, mangaUrl)
            val chapters = host.chapterList(sourceId, manga.url.ifBlank { mangaUrl })
            MangaDetails(
                manga = manga.toSummary().copy(chapterCount = chapters.size),
                chapters = chapters.map { it.toItem() },
            )
        }

    private fun ChapterDto.toItem(): ChapterItem = ChapterItem(
        url = url,
        name = name.ifBlank { "Chapter" },
        chapterNumber = chapterNumber.takeIf { it > 0f },
        scanlator = scanlator,
        uploadedAt = dateUpload,
        pageCount = pageCount.coerceAtLeast(0),
    )

    private fun app.shiori.sourcehost.api.SourceDto.toRef(): SourceRef = SourceRef(
        id = id,
        name = name,
        lang = lang,
        // Suwayomi's extension identity ("tachiyomi-zh.copymanga") groups the sources list; fall
        // back to a readable label rather than an empty group header.
        extension = extensionName ?: extensionPackage ?: "未知扩展",
        supportsLatest = supportsLatest,
        iconUrl = iconUrl,
    )

    private fun MangaPageDto.toPage(): CataloguePage =
        CataloguePage(items = mangas.map { it.toSummary() }, hasNextPage = hasNextPage)

    private fun MangaDto.toSummary(): MangaSummary = MangaSummary(
        sourceId = sourceId,
        url = url,
        title = title,
        author = author,
        artist = artist,
        description = description,
        genres = genre,
        status = status.toMangaStatus(),
        thumbnailUrl = thumbnailUrl,
        coverSeed = title.hashCode(),
        inLibrary = false,
    )

    private fun String.toMangaStatus(): MangaStatus = when (trim().uppercase()) {
        "ONGOING" -> MangaStatus.ONGOING
        "COMPLETED" -> MangaStatus.COMPLETED
        "LICENSED" -> MangaStatus.LICENSED
        "PUBLISHING_FINISHED" -> MangaStatus.PUBLISHING_FINISHED
        "CANCELLED" -> MangaStatus.CANCELLED
        "ON_HIATUS" -> MangaStatus.ON_HIATUS
        else -> MangaStatus.UNKNOWN
    }

    private inline fun <T> guard(action: String, block: () -> T): T = try {
        block()
    } catch (e: CatalogueException) {
        throw e
    } catch (t: Throwable) {
        JvmLog.log(
            JvmLogLevel.ERROR.priority,
            "ExtensionCatalogue",
            "$action 失败：${t::class.java.simpleName}: ${t.message}",
            t,
        )
        throw CatalogueException("$action 失败：${t.message ?: t::class.java.simpleName}", t)
    }

    /** Page/order helper used by screens that delegate through [Catalogue.page]. */
    override suspend fun page(sourceId: String, order: BrowseOrder, page: Int): CataloguePage =
        when (order) {
            BrowseOrder.POPULAR -> popular(sourceId, page)
            BrowseOrder.LATEST -> latest(sourceId, page)
        }

    companion object {
        /** Builds the notices line for a page cache directory (diagnostics only). */
        fun cacheDescription(dir: File): String = "页面缓存：$dir"

        /**
         * The single browse status line: source count plus only the *count* of problems — the
         * details belong on the diagnostics page.
         */
        fun summaryLine(availableSources: Int, failures: Int, duplicates: Int): String =
            buildList {
                if (availableSources == 0 && failures == 0) {
                    add("未发现任何扩展源：可在 设置 → 扩展 安装 .apk/.jar")
                } else {
                    add("$availableSources 个源可用")
                }
                if (failures > 0) add("$failures 个扩展不可用")
                if (duplicates > 0) add("$duplicates 个重复版本已跳过")
            }.joinToString(" · ")
    }
}

/**
 * Extension-dir status for messages when the host has no sources.
 *
 * T22 installs extensions from 设置 → 扩展; the browse screen stays informational.
 */
internal fun noInstallerNotice(directoryReport: String): String =
    "扩展安装：设置 → 扩展 可安装 .apk/.jar（$directoryReport）"
