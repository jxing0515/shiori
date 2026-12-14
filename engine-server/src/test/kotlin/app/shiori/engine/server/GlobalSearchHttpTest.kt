package app.shiori.engine.server

import app.shiori.desktop.ShioriEngine
import app.shiori.sourcehost.api.MangaPageDto
import app.shiori.sourcehost.api.SourceDto
import app.shiori.sourcehost.api.SourceHostApi
import app.shiori.sourcehost.api.SourceHostException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path
import java.time.Duration

/**
 * T71: global search.
 *
 * Three sources: the real fixture answers, one throws, one returns an empty page. The response must
 * report both the successful slice and the failure — a failing source may never be silently turned
 * into "no results".
 */
class GlobalSearchHttpTest {

    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `search fans out and reports partial failures`() {
        withServer { server ->
            val response = get(server, "/api/search?q=${enc("示例")}&page=1")
            assertEquals(200, response.statusCode())
            val body = response.jsonObject
            assertEquals("示例", body.text("query"))
            assertEquals(3, body.int("sources"))
            assertEquals(2, body.int("completed"))
            assertEquals(1, body.int("failed"))

            val groups = body.array("groups")
            assertTrue(groups.isNotEmpty(), "正常源应返回结果：$body")
            val first = groups[0].jsonObject
            assertEquals("1", first.text("sourceId"))
            assertTrue(first.array("mangas").isNotEmpty())

            val failures = body.array("failures")
            assertEquals(1, failures.size)
            assertEquals("2", failures[0].jsonObject.text("sourceId"))
            assertTrue(failures[0].jsonObject.text("message").contains("boom"), failures.toString())

            // The empty source contributes no empty group.
            assertTrue(groups.none { it.jsonObject.text("sourceId") == "3" }, "空结果源不应产生空分组")
        }
    }

    @Test
    fun `missing or blank keyword is rejected`() {
        withServer { server ->
            assertEquals(400, get(server, "/api/search").statusCode())
            val blank = get(server, "/api/search?q=${enc("  ")}")
            assertEquals(400, blank.statusCode())
            assertEquals("missing_parameter", blank.jsonObject.text("code"))
            val badPage = get(server, "/api/search?q=${enc("x")}&page=0")
            assertEquals(400, badPage.statusCode())
        }
    }

    @Test
    fun `wrong method is visible`() {
        withServer { server ->
            val response = send(server, "POST", "/api/search?q=x", "{}")
            assertEquals(405, response.statusCode())
        }
    }

    // --- helpers -------------------------------------------------------------------------

    private fun withServer(block: (EngineServer) -> Unit) {
        val engine = ShioriEngine.start(
            dataDir = tempDir.resolve("data"),
            host = MultiSourceHost(),
            extensionsDir = tempDir.resolve("extensions"),
        )
        EngineServer.create(engine, TOKEN).also { it.start() }.use(block)
    }

    private fun get(server: EngineServer, path: String): HttpResponse<ByteArray> = send(server, "GET", path, null)

    private fun send(server: EngineServer, method: String, path: String, body: String?): HttpResponse<ByteArray> {
        val builder = HttpRequest.newBuilder(URI.create(server.baseUrl + path))
            .timeout(Duration.ofSeconds(40))
            .header("Authorization", "Bearer $TOKEN")
        if (body != null) {
            builder.header("Content-Type", "application/json")
            builder.method(method, HttpRequest.BodyPublishers.ofString(body))
        } else {
            builder.method(method, HttpRequest.BodyPublishers.noBody())
        }
        return CLIENT.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray())
    }

    private val HttpResponse<ByteArray>.jsonObject: JsonObject
        get() = Json.parseToJsonElement(String(body(), UTF_8)).jsonObject

    private fun JsonObject.text(key: String): String = this[key]!!.jsonPrimitive.content
    private fun JsonObject.int(key: String): Int = this[key]!!.jsonPrimitive.content.toInt()
    private fun JsonObject.array(key: String): kotlinx.serialization.json.JsonArray = this[key]!!.jsonArray
    private fun enc(value: String): String = URLEncoder.encode(value, UTF_8)

    private companion object {
        const val TOKEN = "global-search-token"
        val CLIENT: HttpClient = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()
    }
}

/** Fixture source plus one failing source and one empty source, enough for partial-failure rules. */
private class MultiSourceHost(
    private val base: SourceHostApi = FixtureSourceHost(),
) : SourceHostApi by base {

    override suspend fun listSources(): List<SourceDto> = base.listSources() + listOf(
        SourceDto(
            id = "2",
            name = "会失败源",
            displayName = "会失败源",
            lang = "zh",
            supportsLatest = false,
            contentWarning = "",
            isConfigurable = false,
            iconUrl = null,
            extensionName = "测试扩展",
            extensionPackage = "app.shiori.test.failing",
            extensionVersion = "1.0.0",
        ),
        SourceDto(
            id = "3",
            name = "空结果源",
            displayName = "空结果源",
            lang = "zh",
            supportsLatest = false,
            contentWarning = "",
            isConfigurable = false,
            iconUrl = null,
            extensionName = "测试扩展",
            extensionPackage = "app.shiori.test.empty",
            extensionVersion = "1.0.0",
        ),
    )

    override suspend fun search(sourceId: String, query: String, filters: Any?, page: Int): MangaPageDto =
        when (sourceId) {
            "2" -> throw SourceHostException("boom: 该源暂时不可用")
            "3" -> MangaPageDto(mangas = emptyList(), hasNextPage = false)
            else -> base.search(sourceId, query, filters, page)
        }
}
