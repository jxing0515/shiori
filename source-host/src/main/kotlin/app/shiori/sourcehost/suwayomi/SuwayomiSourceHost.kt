package app.shiori.sourcehost.suwayomi

import app.shiori.sourcehost.api.ChapterDto
import app.shiori.sourcehost.api.HostInfo
import app.shiori.sourcehost.api.ImagePayload
import app.shiori.sourcehost.api.MangaDto
import app.shiori.sourcehost.api.MangaPageDto
import app.shiori.sourcehost.api.PageDto
import app.shiori.sourcehost.api.SourceDto
import app.shiori.sourcehost.api.SourceHostApi
import app.shiori.sourcehost.api.SourceHostException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * `SourceHostApi` backed by a Suwayomi-Server child process.
 *
 * The only place in Shiori that speaks Suwayomi's GraphQL. Everything above it receives
 * `app.shiori.sourcehost.api` DTOs, so neither UI nor domain code has to know Suwayomi
 * exists (ADR-0001 D5). Queries are kept in this file on purpose: they are an implementation
 * detail of this adapter, not a product API.
 */
class SuwayomiSourceHost(
    private val process: SuwayomiProcess,
    private val apiVersion: Int = API_VERSION,
) : SourceHostApi {

    private var client: SuwayomiClient? = null
    private var info: HostInfo? = null

    override suspend fun start(): HostInfo {
        info?.let { return it }

        val port = process.ensureStarted()
        val baseUrl = "http://127.0.0.1:$port"
        client = SuwayomiClient(baseUrl)
        val runningInfo = HostInfo(
            apiVersion = apiVersion,
            hostVersion = HOST_VERSION,
            serverVersion = process.serverVersion ?: "unknown",
            baseUrl = baseUrl,
            port = port,
            managed = process.managed,
            dataDir = process.dataDir.toString(),
        )
        info = runningInfo
        return runningInfo
    }

    override suspend fun hostInfo(): HostInfo = start()

    private fun requireClient(): SuwayomiClient =
        client ?: throw SourceHostException("Source host is not started; call start() first")

    override suspend fun listSources(): List<SourceDto> {
        start()
        val data = requireClient().graphql(SOURCES_QUERY)
        val nodes = data.path("sources", "nodes")?.jsonArray ?: JsonArray(emptyList())
        return nodes.map { node ->
            val obj = node.jsonObject
            val extension = obj["extension"]?.jsonObject
            SourceDto(
                id = obj.requiredString("id"),
                name = obj.string("name").orEmpty(),
                displayName = obj.string("displayName") ?: obj.string("name").orEmpty(),
                lang = obj.string("lang").orEmpty(),
                supportsLatest = obj.bool("supportsLatest") ?: false,
                contentWarning = obj.string("contentWarning").orEmpty(),
                isConfigurable = obj.bool("isConfigurable") ?: false,
                iconUrl = absolute(obj.string("iconUrl")),
                extensionName = extension?.string("name"),
                extensionPackage = extension?.string("pkgName"),
                extensionVersion = extension?.string("versionName"),
            )
        }
    }

    override suspend fun popular(sourceId: String, page: Int): MangaPageDto =
        fetchSourceManga(sourceId, "POPULAR", null, page)

    override suspend fun latest(sourceId: String, page: Int): MangaPageDto =
        fetchSourceManga(sourceId, "LATEST", null, page)

    override suspend fun search(
        sourceId: String,
        query: String,
        filters: Any?,
        page: Int,
    ): MangaPageDto = fetchSourceManga(sourceId, "SEARCH", query, page)

    private suspend fun fetchSourceManga(
        sourceId: String,
        type: String,
        query: String?,
        page: Int,
    ): MangaPageDto {
        start()
        val data = requireClient().graphql(
            FETCH_SOURCE_MANGA,
            mapOf(
                "source" to JsonPrimitive(sourceId),
                "type" to JsonPrimitive(type),
                "page" to JsonPrimitive(page),
                "query" to JsonPrimitive(query),
            ),
        )
        val payload = data["fetchSourceManga"]?.jsonObject
            ?: throw SourceHostException("Suwayomi returned no fetchSourceManga payload")
        val mangas = payload["mangas"]?.jsonArray
            ?: throw SourceHostException("Suwayomi returned no mangas list")
        return MangaPageDto(
            mangas = mangas.map { it.jsonObject.toMangaDto() },
            hasNextPage = payload.bool("hasNextPage") ?: false,
        )
    }

    override suspend fun mangaDetails(sourceId: String, url: String): MangaDto {
        start()
        val mangaId = lookupMangaId(sourceId, url)
        val data = requireClient().graphql(
            FETCH_MANGA_AND_CHAPTERS,
            mapOf(
                "id" to JsonPrimitive(mangaId),
                "fetchManga" to JsonPrimitive(true),
                "fetchChapters" to JsonPrimitive(false),
            ),
        )
        val manga = data.path("fetchMangaAndChapters", "manga")?.jsonObject
            ?: throw SourceHostException("Suwayomi returned no manga for $url")
        return manga.toMangaDto()
    }

    override suspend fun chapterList(sourceId: String, mangaUrl: String): List<ChapterDto> {
        start()
        val mangaId = lookupMangaId(sourceId, mangaUrl)
        val data = requireClient().graphql(
            FETCH_MANGA_AND_CHAPTERS,
            mapOf(
                "id" to JsonPrimitive(mangaId),
                "fetchManga" to JsonPrimitive(false),
                "fetchChapters" to JsonPrimitive(true),
            ),
        )
        val chapters = data.path("fetchMangaAndChapters", "chapters")?.jsonArray
            ?: throw SourceHostException("Suwayomi returned no chapter list for $mangaUrl")
        return chapters.map { it.jsonObject.toChapterDto() }
    }

    override suspend fun pageList(sourceId: String, chapterUrl: String): List<PageDto> {
        start()
        val chapterId = lookupChapterId(chapterUrl)
        val data = requireClient().graphql(
            FETCH_CHAPTER_PAGES,
            mapOf("chapterId" to JsonPrimitive(chapterId)),
        )
        val payload = data["fetchChapterPages"]?.jsonObject
            ?: throw SourceHostException("Suwayomi returned no fetchChapterPages payload")
        val pages = payload["pages"]?.jsonArray
            ?: throw SourceHostException("Suwayomi returned no pages for $chapterUrl")
        return pages.mapIndexed { index, element ->
            val path = element.jsonPrimitive.content
            PageDto(
                index = index,
                url = path,
                imageUrl = absolute(path) ?: path,
                chapterId = chapterId,
            )
        }
    }

    override suspend fun fetchImage(sourceId: String, pageUrl: String): ImagePayload {
        start()
        val (bytes, contentType) = requireClient().getBytes(pageUrl)
        if (bytes.isEmpty()) {
            throw SourceHostException("Host returned an empty image for $pageUrl (source $sourceId)")
        }
        return ImagePayload(bytes = bytes, contentType = contentType, sourcePath = pageUrl)
    }

    override fun close() {
        process.stop()
        client = null
        info = null
    }

    private suspend fun lookupMangaId(sourceId: String, url: String): Int {
        val data = requireClient().graphql(
            MANGA_BY_URL,
            mapOf(
                "sourceId" to JsonPrimitive(sourceId),
                "url" to JsonPrimitive(url),
            ),
        )
        val nodes = data.path("mangas", "nodes")?.jsonArray ?: JsonArray(emptyList())
        val id = nodes.firstOrNull()?.jsonObject?.int("id")
            ?: throw SourceHostException(
                "Manga not present in the host database: source=$sourceId url=$url. " +
                    "Browse or search it first so Suwayomi registers it.",
            )
        return id
    }

    private suspend fun lookupChapterId(url: String): Int {
        val data = requireClient().graphql(
            CHAPTER_BY_URL,
            mapOf("url" to JsonPrimitive(url)),
        )
        val nodes = data.path("chapters", "nodes")?.jsonArray ?: JsonArray(emptyList())
        return nodes.firstOrNull()?.jsonObject?.int("id")
            ?: throw SourceHostException(
                "Chapter not present in the host database: url=$url. " +
                    "Fetch the manga's chapter list first.",
            )
    }

    private fun JsonObject.toMangaDto(): MangaDto {
        val id = int("id") ?: throw SourceHostException("Manga without id: $this")
        return MangaDto(
            id = id,
            sourceId = requiredString("sourceId"),
            url = requiredString("url"),
            title = requiredString("title"),
            artist = string("artist"),
            author = string("author"),
            description = string("description"),
            genre = (this["genre"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                ?: emptyList(),
            status = string("status").orEmpty(),
            thumbnailUrl = absolute(string("thumbnailUrl")),
            initialized = bool("initialized") ?: false,
            updateStrategy = string("updateStrategy"),
        )
    }

    private fun JsonObject.toChapterDto(): ChapterDto {
        val id = int("id") ?: throw SourceHostException("Chapter without id: $this")
        return ChapterDto(
            id = id,
            name = string("name").orEmpty(),
            url = requiredString("url"),
            chapterNumber = (this["chapterNumber"] as? JsonPrimitive)?.contentOrNull?.toFloatOrNull() ?: -1f,
            scanlator = string("scanlator"),
            dateUpload = (this["uploadDate"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: 0L,
            pageCount = int("pageCount") ?: -1,
        )
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull

    private fun JsonObject.requiredString(key: String): String =
        string(key) ?: throw SourceHostException("Missing field '$key' in host payload")

    private fun JsonObject.int(key: String): Int? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()

    private fun JsonObject.bool(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull()

    private fun absolute(pathOrUrl: String?): String? = when {
        pathOrUrl.isNullOrBlank() -> null
        pathOrUrl.startsWith("http://") || pathOrUrl.startsWith("https://") -> pathOrUrl
        pathOrUrl.startsWith("/") -> info?.baseUrl?.plus(pathOrUrl) ?: pathOrUrl
        else -> info?.baseUrl?.plus("/$pathOrUrl") ?: pathOrUrl
    }

    companion object {
        const val API_VERSION = 1
        const val HOST_VERSION = "0.1.0"

        private const val SOURCES_QUERY = """
            query ShioriSources {
              sources {
                totalCount
                nodes {
                  id
                  name
                  displayName
                  lang
                  supportsLatest
                  contentWarning
                  isConfigurable
                  iconUrl
                  extension { pkgName name versionName isInstalled }
                }
              }
            }
        """

        private const val FETCH_SOURCE_MANGA = """
            mutation ShioriFetchSourceManga(
              ${'$'}source: LongString!,
              ${'$'}type: FetchSourceMangaType!,
              ${'$'}page: Int!,
              ${'$'}query: String
            ) {
              fetchSourceManga(input: { source: ${'$'}source, type: ${'$'}type, page: ${'$'}page, query: ${'$'}query }) {
                hasNextPage
                mangas {
                  id sourceId url title thumbnailUrl author artist description
                  status genre initialized updateStrategy
                }
              }
            }
        """

        private const val MANGA_BY_URL = """
            query ShioriMangaByUrl(${'$'}sourceId: LongString!, ${'$'}url: String!) {
              mangas(condition: { sourceId: ${'$'}sourceId, url: ${'$'}url }, first: 10) {
                nodes { id sourceId url }
              }
            }
        """

        private const val CHAPTER_BY_URL = """
            query ShioriChapterByUrl(${'$'}url: String!) {
              chapters(condition: { url: ${'$'}url }, first: 10) {
                nodes { id mangaId name url }
              }
            }
        """

        private const val FETCH_MANGA_AND_CHAPTERS = """
            mutation ShioriFetchMangaAndChapters(
              ${'$'}id: Int!,
              ${'$'}fetchManga: Boolean!,
              ${'$'}fetchChapters: Boolean!
            ) {
              fetchMangaAndChapters(input: { id: ${'$'}id, fetchManga: ${'$'}fetchManga, fetchChapters: ${'$'}fetchChapters }) {
                manga {
                  id sourceId url title thumbnailUrl author artist description
                  status genre initialized updateStrategy
                }
                chapters { id name chapterNumber scanlator url uploadDate pageCount }
              }
            }
        """

        private const val FETCH_CHAPTER_PAGES = """
            mutation ShioriFetchChapterPages(${'$'}chapterId: Int!) {
              fetchChapterPages(input: { chapterId: ${'$'}chapterId }) {
                chapter { id name pageCount }
                pages
              }
            }
        """
    }
}
