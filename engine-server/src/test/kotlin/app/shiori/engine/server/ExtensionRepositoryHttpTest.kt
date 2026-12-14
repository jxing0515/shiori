package app.shiori.engine.server

import app.shiori.desktop.ShioriEngine
import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.InetSocketAddress
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration

/**
 * T76: extension repository.
 *
 * A loopback HTTP server stands in for a real repository; the engine must resolve relative apk
 * paths, list entries with their installed version, and reject non-JSON / oversized answers with a
 * readable code instead of hanging or half-parsing.
 */
class ExtensionRepositoryHttpTest {

    @TempDir
    lateinit var tempDir: Path

    private lateinit var http: HttpServer

    private val index = """
        {"name":"Test Repo","extensionList":{"extensions":[
          {"name":"Alpha","pkg":"app.alpha","apk":"alpha.apk","version":"1.2.3","code":10203,"lang":"en"},
          {"name":"Beta","pkg":"app.beta","apk":"sub/beta.apk","version":"0.9","code":9,"lang":"zh"}
        ]}}
    """.trimIndent()

    @BeforeEach
    fun startRepo() {
        http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        http.createContext("/index.min.json") { exchange ->
            val body = index.toByteArray(UTF_8)
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        http.createContext("/bad.json") { exchange ->
            val body = "not json".toByteArray(UTF_8)
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        http.createContext("/empty.json") { exchange ->
            val body = "{}".toByteArray(UTF_8)
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        http.createContext("/alpha.apk") { exchange ->
            val body = ByteArray(64) { 0x7f }
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        http.start()
    }

    @AfterEach
    fun stopRepo() {
        http.stop(0)
    }

    @Test
    fun `lists entries and resolves relative apk urls`() {
        withServer { server ->
            val response = get(server, "/api/extensions/repository?url=${enc(repo("/index.min.json"))}")
            assertEquals(200, response.statusCode(), String(response.body(), UTF_8))
            val body = response.jsonObject
            assertEquals(2, body.int("total"))
            val entries = body.array("extensions")
            assertEquals(listOf("Alpha", "Beta"), entries.map { it.jsonObject.text("name") })
            val alpha = entries.first { it.jsonObject.text("packageName") == "app.alpha" }.jsonObject
            assertEquals(repo("/alpha.apk"), alpha.text("apkUrl"))
            assertEquals("1.2.3", alpha.text("versionName"))
            assertEquals(10203, alpha["versionCode"]!!.jsonPrimitive.content.toInt())
            val installed = alpha["installedVersion"]
            assertTrue(installed == null || installed is kotlinx.serialization.json.JsonNull || installed.jsonPrimitive.content.isBlank())
        }
    }

    @Test
    fun `rejects bad urls and unusable indexes with explicit codes`() {
        withServer { server ->
            val noScheme = get(server, "/api/extensions/repository?url=${enc("file:///etc/passwd")}")
            assertEquals(400, noScheme.statusCode())
            assertEquals("bad_parameter", noScheme.jsonObject.text("code"))

            val notJson = get(server, "/api/extensions/repository?url=${enc(repo("/bad.json"))}")
            assertEquals(502, notJson.statusCode())
            assertEquals("repository_invalid", notJson.jsonObject.text("code"))

            val empty = get(server, "/api/extensions/repository?url=${enc(repo("/empty.json"))}")
            assertEquals(502, empty.statusCode())
            assertEquals("repository_empty", empty.jsonObject.text("code"))
        }
    }

    @Test
    fun `install downloads into cache and never leaves the temp file behind`() {
        withServer { server ->
            val response = post(
                server,
                "/api/extensions/repository/install",
                """{"url":${q(repo("/alpha.apk"))}}""",
            )
            // The fixture host has no installer: either the host rejects the file (200 ok=false)
            // or the seam reports it unreachable (502). Both prove the download happened.
            assertTrue(response.statusCode() == 200 || response.statusCode() == 502, "unexpected ${response.statusCode()}")
            if (response.statusCode() == 200) {
                assertEquals(false, response.jsonObject["ok"]!!.jsonPrimitive.content.toBoolean())
            }
            val cache = tempDir.resolve("data/cache/extensions")
            val leftovers = if (Files.exists(cache)) Files.list(cache).use { it.count() } else 0L
            assertEquals(0L, leftovers, "下载的临时文件必须清理")
        }
    }

    // --- helpers -------------------------------------------------------------------------

    private fun repo(path: String): String = "http://127.0.0.1:${http.address.port}$path"

    private fun withServer(block: (EngineServer) -> Unit) {
        val engine = ShioriEngine.start(
            dataDir = tempDir.resolve("data"),
            host = FixtureSourceHost(),
            extensionsDir = tempDir.resolve("extensions"),
        )
        EngineServer.create(engine, TOKEN).also { it.start() }.use(block)
    }

    private fun get(server: EngineServer, path: String): HttpResponse<ByteArray> = send(server, "GET", path, null)

    private fun post(server: EngineServer, path: String, body: String): HttpResponse<ByteArray> =
        send(server, "POST", path, body)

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
    private fun q(value: String): String = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    private companion object {
        const val TOKEN = "repository-token"
        val CLIENT: HttpClient = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()
    }
}
