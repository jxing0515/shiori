package app.shiori.engine.server

import app.shiori.sourcehost.api.ChapterDto
import app.shiori.sourcehost.api.HostInfo
import app.shiori.sourcehost.api.ImagePayload
import app.shiori.sourcehost.api.MangaDto
import app.shiori.sourcehost.api.MangaPageDto
import app.shiori.sourcehost.api.PageDto
import app.shiori.sourcehost.api.SourceDto
import app.shiori.sourcehost.api.SourceHostApi
import app.shiori.sourcehost.api.SourceHostException
import java.awt.Color
import java.awt.Font
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import javax.imageio.ImageIO

/**
 * Built-in deterministic [SourceHostApi] behind `--host-fixture`.
 *
 * Why it exists: the Electron shell must be developed and demoed **without** installing
 * extensions, starting the out-of-process host JVM or touching the network. Injecting a host is
 * the documented offline entry point of `ShioriEngine.start` (T43 §8.3), so this class only has to
 * answer the handful of seam calls the shelf endpoints use.
 *
 * It is a *fixture*, not a fake of every seam: 1 source, 3 mangas, 2 chapters each, [PAGE_COUNT]
 * pages each, and one real portrait PNG per page (drawn on demand, page number included) so the
 * reader's single-page/continuous modes and the `/img/page` proxy are exercised with actual pixels.
 * Numbers are stable so a screenshot/probe can assert on them.
 *
 * T55 bumped the page count from 3 to 24 and replaced the 1×1 transparent pixel with a 640×960
 * page: the continuous reader's ±2-page window and its memory readings need a chapter long enough
 * for the window to be a real subset.
 */
class FixtureSourceHost : SourceHostApi {

    override suspend fun start(): HostInfo = hostInfo()

    override suspend fun hostInfo(): HostInfo = HostInfo(
        apiVersion = 2,
        hostVersion = "fixture",
        serverVersion = "engine-server",
        baseUrl = "",
        port = 0,
        managed = false,
        dataDir = "fixture",
    )

    override suspend fun listSources(): List<SourceDto> = listOf(
        SourceDto(
            id = SOURCE_ID,
            name = "示例源",
            displayName = "示例源（离线夹具）",
            lang = "zh",
            supportsLatest = true,
            contentWarning = "",
            isConfigurable = false,
            iconUrl = null,
            extensionName = "示例扩展",
            extensionPackage = "app.shiori.fixture",
            extensionVersion = "1.0.0",
        ),
    )

    override suspend fun popular(sourceId: String, page: Int): MangaPageDto =
        page(MANGA.indices.toList(), page)

    override suspend fun latest(sourceId: String, page: Int): MangaPageDto =
        page(MANGA.indices.toList(), page)

    override suspend fun search(
        sourceId: String,
        query: String,
        filters: Any?,
        page: Int,
    ): MangaPageDto {
        val hits = MANGA.indices.filter { index ->
            query.isBlank() || MANGA[index].title.contains(query, ignoreCase = true)
        }
        return page(hits, page)
    }

    /**
     * T53: the fixture paginates like a normal extension instead of returning the same three
     * mangas for every page — page 1 has the hits, page 2+ is empty with `hasNextPage=false`.
     * That makes the documented "past the end" response observable in `--host fixture` demos.
     */
    private fun page(indices: List<Int>, page: Int): MangaPageDto {
        val from = (page - 1).coerceAtLeast(0) * FIXTURE_PAGE_SIZE
        val slice = indices.drop(from).take(FIXTURE_PAGE_SIZE)
        return MangaPageDto(
            mangas = slice.map { mangaDto(it) },
            hasNextPage = from + slice.size < indices.size,
        )
    }

    override suspend fun mangaDetails(sourceId: String, url: String): MangaDto {
        val index = MANGA.indexOfFirst { it.url == url }
        if (index < 0) throw SourceHostException("fixture: 未知漫画 $url")
        return mangaDto(index)
    }

    override suspend fun chapterList(sourceId: String, mangaUrl: String): List<ChapterDto> {
        val manga = MANGA.firstOrNull { it.url == mangaUrl }
            ?: throw SourceHostException("fixture: 未知漫画 $mangaUrl")
        return manga.chapters.mapIndexed { index, name ->
            ChapterDto(
                id = (mangaUrl + "/chapter/" + (index + 1)).hashCode(),
                name = name,
                url = mangaUrl + "/chapter/" + (index + 1),
                chapterNumber = (index + 1).toFloat(),
                scanlator = "示例汉化组",
                dateUpload = FIXTURE_UPLOAD_BASE - index * 86_400_000L,
                pageCount = PAGE_COUNT,
            )
        }
    }

    override suspend fun pageList(sourceId: String, chapterUrl: String): List<PageDto> {
        val chapterId = chapterUrl.hashCode()
        return (0 until PAGE_COUNT).map { index ->
            PageDto(
                index = index,
                url = "https://fixture.invalid/page/$chapterId/$index.png",
                imageUrl = "https://fixture.invalid/page/$chapterId/$index.png",
                chapterId = chapterId,
            )
        }
    }

    override suspend fun fetchImage(sourceId: String, pageUrl: String): ImagePayload =
        ImagePayload(bytes = pagePng(pageUrl), contentType = "image/png", sourcePath = pageUrl)

    /**
     * One deterministic 640×960 page per URL, cached for the process lifetime.
     *
     * Drawing the page number makes the reader screenshots readable ("which page am I on") without
     * putting any screenshot-only branch into the reader itself; the reader only ever sees real PNG
     * bytes through `/img/page`.
     */
    private fun pagePng(pageUrl: String): ByteArray = PAGE_CACHE.computeIfAbsent(pageUrl) { url ->
        val index = url.substringAfterLast('/').substringBefore('.').toIntOrNull() ?: 0
        val image = BufferedImage(PAGE_WIDTH, PAGE_HEIGHT, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        try {
            g.color = Color(26, 26, 31)
            g.fillRect(0, 0, PAGE_WIDTH, PAGE_HEIGHT)
            g.color = Color.getHSBColor((0.72f + index * 0.017f) % 1f, 0.34f, 0.30f)
            g.fillRect(48, 48, PAGE_WIDTH - 96, PAGE_HEIGHT - 96)
            g.color = Color(233, 228, 234)
            g.font = Font("SansSerif", Font.BOLD, 168)
            val label = (index + 1).toString()
            val metrics = g.fontMetrics
            g.drawString(
                label,
                (PAGE_WIDTH - metrics.stringWidth(label)) / 2,
                PAGE_HEIGHT / 2 + metrics.ascent / 3,
            )
            g.font = Font("SansSerif", Font.PLAIN, 30)
            g.drawString("Shiori fixture", 64, PAGE_HEIGHT - 84)
            g.drawString("page ${index + 1} / $PAGE_COUNT", PAGE_WIDTH - 300, PAGE_HEIGHT - 84)
        } finally {
            g.dispose()
        }
        val out = ByteArrayOutputStream()
        ImageIO.write(image, "png", out)
        out.toByteArray()
    }

    /** In-process fixture: nothing to release. */
    override fun close() = Unit

    private fun mangaDto(index: Int): MangaDto {
        val manga = MANGA[index]
        return MangaDto(
            id = index + 1,
            sourceId = SOURCE_ID,
            url = manga.url,
            title = manga.title,
            artist = null,
            author = "Shiori",
            description = "engine-server --host-fixture 的内置示例数据，用于在没有扩展与网络时联调书架页。",
            genre = listOf("示例"),
            status = manga.status,
            thumbnailUrl = "https://fixture.invalid/cover/${index + 1}.png",
            initialized = true,
            updateStrategy = "ALWAYS_UPDATE",
        )
    }

    private data class FixtureManga(
        val url: String,
        val title: String,
        val status: String,
        val chapters: List<String>,
    )

    companion object {
        /** Numeric id, like every real extension source (the DB keys mangas by `source: Long`). */
        const val SOURCE_ID: String = "1"

        /** T55: long enough that the continuous reader's ±2-page window is a real subset. */
        const val PAGE_COUNT: Int = 24

        /** Page bitmap size; 2:3 portrait, the shape manga pages actually have. */
        const val PAGE_WIDTH: Int = 640
        const val PAGE_HEIGHT: Int = 960

        /** T53: page size of the fixture listings (the three demo mangas fit on page 1). */
        const val FIXTURE_PAGE_SIZE: Int = 20

        private const val FIXTURE_UPLOAD_BASE = 1_700_000_000_000L

        /** Rendered page bytes per page URL; ~24 pages × a few dozen KB, freed with the process. */
        private val PAGE_CACHE = ConcurrentHashMap<String, ByteArray>()

        private val MANGA: List<FixtureManga> = listOf(
            FixtureManga(
                url = "fixture://manga/1",
                title = "示例漫画 一",
                status = "ONGOING",
                chapters = listOf("第 1 话 出发", "第 2 话 到站"),
            ),
            FixtureManga(
                url = "fixture://manga/2",
                title = "示例漫画 二",
                status = "ONGOING",
                chapters = listOf("第 1 话 雨", "第 2 话 晴"),
            ),
            FixtureManga(
                url = "fixture://manga/3",
                title = "示例漫画 三",
                status = "COMPLETED",
                chapters = listOf("第 1 话 起点", "第 2 话 终点"),
            ),
        )
    }
}
