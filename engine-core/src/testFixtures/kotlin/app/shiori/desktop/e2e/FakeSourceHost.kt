package app.shiori.desktop.e2e

import app.shiori.sourcehost.api.ChapterDto
import app.shiori.sourcehost.api.HostDiagnostics
import app.shiori.sourcehost.api.HostInfo
import app.shiori.sourcehost.api.ImagePayload
import app.shiori.sourcehost.api.MangaDto
import app.shiori.sourcehost.api.MangaPageDto
import app.shiori.sourcehost.api.PageDto
import app.shiori.sourcehost.api.SourceDto
import app.shiori.sourcehost.api.SourceHostApi
import app.shiori.sourcehost.api.SourceHostException
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

/**
 * Deterministic `SourceHostApi` for the offline end-to-end tests.
 *
 * It reproduces exactly what the real lightweight host (T2R) returns — numeric source id, DTO
 * shapes, chapter URLs that must round-trip unchanged — but without network access. The image
 * bytes are real PNGs so the Coil/Skia decode path is exercised, and the host page URLs go through
 * the same `HostPageUrls` -> `HostPageFetcher` route as in the app.
 *
 * Two consecutive chapters are exposed so chapter-boundary paging can be exercised too.
 */
class FakeSourceHost(
    val mangaTitle: String = "测试漫画 · 全链路",
    /** Extension failures surfaced through [HostDiagnostics] (drives the "source unavailable" UI). */
    private val failures: List<String> = listOf("broken-extension.jar: NoSuchMethodException: init()"),
    /** T30: duplicate extension versions the loader skipped (full file names, diagnostics only). */
    private val duplicates: List<String> = emptyList(),
    /**
     * Scanlator (汉化组) put on every chapter. Non-null exercises the Komikku-aligned chapter
     * directory name (`<scanlator>_<chapterName>-<chapterId>`); default keeps the old fixtures.
     */
    private val chapterScanlator: String? = null,
) : SourceHostApi, HostDiagnostics {

    val sourceId: String = "424242"
    val mangaUrl: String = "test://manga/full-chain"
    val chapterUrls: List<String> = listOf(
        "test://manga/full-chain/chapter/1",
        "test://manga/full-chain/chapter/2",
    )
    val chapterNames: List<String> = listOf("第 1 话 全链路", "第 2 话 最后一页")
    val pageCount: Int = 4

    /**
     * T13: simulates "the extension host process is gone".
     *
     * Page listing and image fetches fail with the same [SourceHostException] the real IPC throws
     * when its child JVM died; everything else (sources, search, details, chapter list) keeps
     * working so a test can reach the reader and then go offline.
     */
    @Volatile
    var offline: Boolean = false

    /** How often the host was asked for pages/images — proves offline reads never touch it. */
    @Volatile
    var pageListCalls: Int = 0

    @Volatile
    var imageCalls: Int = 0

    private fun ensureOnline(operation: String) {
        if (offline) {
            throw SourceHostException("扩展宿主已断开：$operation（测试模拟离线）")
        }
    }

    override fun loadFailures(): List<String> = failures

    override fun loadDuplicates(): List<String> = duplicates

    override suspend fun start(): HostInfo = hostInfo()

    override suspend fun hostInfo(): HostInfo = HostInfo(
        apiVersion = 2,
        hostVersion = "fake",
        serverVersion = "test",
        baseUrl = "",
        port = 0,
        managed = true,
        dataDir = "memory",
    )

    override suspend fun listSources(): List<SourceDto> = listOf(
        SourceDto(
            id = sourceId,
            name = "测试源",
            displayName = "测试源",
            lang = "zh",
            supportsLatest = true,
            contentWarning = "",
            isConfigurable = false,
            iconUrl = null,
            extensionName = "测试扩展",
            extensionPackage = "test.extension",
            extensionVersion = "1.0.0",
        ),
    )

    override suspend fun popular(sourceId: String, page: Int): MangaPageDto =
        MangaPageDto(mangas = listOf(mangaDto()), hasNextPage = false)

    override suspend fun latest(sourceId: String, page: Int): MangaPageDto =
        MangaPageDto(mangas = listOf(mangaDto()), hasNextPage = false)

    override suspend fun search(
        sourceId: String,
        query: String,
        filters: Any?,
        page: Int,
    ): MangaPageDto {
        val hit = mangaTitle.contains(query, ignoreCase = true) || query.isBlank() ||
            "测试".contains(query)
        return MangaPageDto(mangas = if (hit) listOf(mangaDto()) else emptyList(), hasNextPage = false)
    }

    override suspend fun mangaDetails(sourceId: String, url: String): MangaDto = mangaDto()

    override suspend fun chapterList(sourceId: String, mangaUrl: String): List<ChapterDto> =
        chapterUrls.mapIndexed { index, url ->
            ChapterDto(
                id = url.hashCode(),
                name = chapterNames[index],
                url = url,
                chapterNumber = (index + 1).toFloat(),
                scanlator = chapterScanlator,
                dateUpload = 1_700_000_000_000L - index * 86_400_000L,
                pageCount = pageCount,
            )
        }

    override suspend fun pageList(sourceId: String, chapterUrl: String): List<PageDto> {
        pageListCalls++
        ensureOnline("pageList")
        return (0 until pageCount).map { index ->
            PageDto(
                index = index,
                url = "https://images.test.invalid/$chapterUrl/page-$index.webp",
                imageUrl = "https://images.test.invalid/$chapterUrl/page-$index.webp",
                chapterId = chapterUrl.hashCode(),
            )
        }
    }

    override suspend fun fetchImage(sourceId: String, pageUrl: String): ImagePayload {
        imageCalls++
        ensureOnline("fetchImage")
        return ImagePayload(bytes = pngBytes(), contentType = "image/png", sourcePath = pageUrl)
    }

    override fun close() = Unit

    private fun mangaDto(): MangaDto = MangaDto(
        id = mangaUrl.hashCode(),
        sourceId = sourceId,
        url = mangaUrl,
        title = mangaTitle,
        artist = null,
        author = "测试作者",
        description = "离线端到端测试使用的假源；真实链路见 :desktop:runE2E。",
        genre = listOf("测试"),
        status = "ONGOING",
        thumbnailUrl = null,
        initialized = true,
        updateStrategy = "ALWAYS_UPDATE",
    )

    /** A small but real PNG (300x450) so Coil decodes actual pixels. */
    private fun pngBytes(): ByteArray {
        val image = BufferedImage(300, 450, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        try {
            g.color = Color(40, 80, 140)
            g.fillRect(0, 0, 300, 450)
            g.color = Color.WHITE
            g.drawString("Shiori e2e", 90, 220)
        } finally {
            g.dispose()
        }
        val out = ByteArrayOutputStream()
        ImageIO.write(image, "png", out)
        return out.toByteArray()
    }

    companion object {
        const val SOURCE_KEY: Long = 424242L
    }
}

