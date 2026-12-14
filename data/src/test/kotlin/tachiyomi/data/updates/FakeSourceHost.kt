package tachiyomi.data.updates

import app.shiori.sourcehost.api.ChapterDto
import app.shiori.sourcehost.api.HostInfo
import app.shiori.sourcehost.api.ImagePayload
import app.shiori.sourcehost.api.MangaDto
import app.shiori.sourcehost.api.MangaPageDto
import app.shiori.sourcehost.api.PageDto
import app.shiori.sourcehost.api.SourceDto
import app.shiori.sourcehost.api.SourceHostApi
import app.shiori.sourcehost.api.SourceHostException

/**
 * Scriptable in-memory [SourceHostApi] for the T11 update-checker tests.
 *
 * It behaves like the real IPC host from the checker's point of view (suspending calls, typed
 * failures) but lets each test decide what the "source" returns or throws. Nothing here touches
 * extension bytecode, so the tests stay plain JVM.
 */
class FakeSourceHost(
    private val sources: List<SourceDto>,
) : SourceHostApi {

    /** When set, every `listSources()` call fails with this error. */
    var listSourcesError: Throwable? = null

    /** Per manga URL failures, checked before returning details/chapters. */
    val detailErrors = mutableMapOf<String, Throwable>()
    val chapterErrors = mutableMapOf<String, Throwable>()

    /** Per manga URL chapter list returned by the "source". */
    val chapters = mutableMapOf<String, List<ChapterDto>>()

    /** Per manga URL details returned by the "source". */
    val details = mutableMapOf<String, MangaDto>()

    /** Page list per chapter URL (T12). */
    val pages = mutableMapOf<String, List<PageDto>>()

    /** Raw image bytes per page URL (T12). */
    val images = mutableMapOf<String, ByteArray>()

    /** Content type per page URL; defaults to image/jpeg. */
    val contentTypes = mutableMapOf<String, String>()

    /** Per chapter URL page-list failures (T12). */
    val pageListErrors = mutableMapOf<String, Throwable>()

    /** Per page URL image failures (T12). */
    val imageErrors = mutableMapOf<String, Throwable>()

    /** Artificial latency for image downloads, to observe concurrency/cancel. */
    @Volatile
    var imageDelayMillis: Long = 0

    /** Every page-list request, in order (T12 assertions). */
    val pageListRequests: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())

    /** Every successful image request, in order (T12 assertions). */
    val imageRequests: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())

    private val inFlightImages = java.util.concurrent.atomic.AtomicInteger(0)

    @Volatile
    var maxConcurrentImages: Int = 0
        private set

    var chapterListCalls: Int = 0
        private set

    var mangaDetailsCalls: Int = 0
        private set

    override suspend fun start(): HostInfo = hostInfo()

    override suspend fun hostInfo(): HostInfo = HostInfo(
        apiVersion = 1,
        hostVersion = "fake",
        serverVersion = "fake",
        baseUrl = "http://127.0.0.1:0",
        port = 0,
        managed = false,
        dataDir = ".",
    )

    override suspend fun listSources(): List<SourceDto> {
        listSourcesError?.let { throw it }
        return sources
    }

    override suspend fun popular(sourceId: String, page: Int): MangaPageDto =
        throw UnsupportedOperationException("not used by update checks")

    override suspend fun latest(sourceId: String, page: Int): MangaPageDto =
        throw UnsupportedOperationException("not used by update checks")

    override suspend fun search(sourceId: String, query: String, filters: Any?, page: Int): MangaPageDto =
        throw UnsupportedOperationException("not used by update checks")

    override suspend fun mangaDetails(sourceId: String, url: String): MangaDto {
        mangaDetailsCalls++
        detailErrors[url]?.let { throw it }
        return details[url] ?: throw SourceHostException("manga not found: $url")
    }

    override suspend fun chapterList(sourceId: String, mangaUrl: String): List<ChapterDto> {
        chapterListCalls++
        chapterErrors[mangaUrl]?.let { throw it }
        return chapters[mangaUrl].orEmpty()
    }

    override suspend fun pageList(sourceId: String, chapterUrl: String): List<PageDto> {
        pageListRequests += chapterUrl
        pageListErrors[chapterUrl]?.let { throw it }
        return pages[chapterUrl].orEmpty()
    }

    override suspend fun fetchImage(sourceId: String, pageUrl: String): ImagePayload {
        val current = inFlightImages.incrementAndGet()
        maxConcurrentImages = maxOf(maxConcurrentImages, current)
        try {
            if (imageDelayMillis > 0) kotlinx.coroutines.delay(imageDelayMillis)
            imageErrors[pageUrl]?.let { throw it }
            val bytes = images[pageUrl]
                ?: throw SourceHostException("source has no image for $pageUrl")
            imageRequests += pageUrl
            return ImagePayload(
                bytes = bytes,
                contentType = contentTypes[pageUrl] ?: "image/jpeg",
                sourcePath = pageUrl,
            )
        } finally {
            inFlightImages.decrementAndGet()
        }
    }

    override fun close() = Unit
}
