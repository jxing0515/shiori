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
import java.nio.file.Path
import java.time.Duration

/**
 * T87: multi-repository management + protobuf `index.pb`.
 *
 * A loopback server stands in for the repositories. The protobuf payload is a fixture encoded
 * independently of the decoder under test (see [PROTOBUF_FIXTURE]), plus the real Keiyoushi
 * `index.pb` (gzip, 1726 entries) checked in as a resource: the hand-written reader must survive
 * both the spec-shaped fixture and the catalogue the app actually talks to.
 */
class ExtensionRepositoryManagementTest {

    @TempDir
    lateinit var tempDir: Path

    private lateinit var http: HttpServer

    /** Switched by the signing-key test: the same URL starts serving another store. */
    private var servedStore: ByteArray = loadResource("/repository/fixture-store.pb")

    /** Switched by the partial-failure test: the second store starts answering 500. */
    private var secondStatus: Int = 200

    @BeforeEach
    fun startRepo() {
        http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        http.createContext("/fixture/index.pb") { exchange -> send(exchange, 200, servedStore) }
        http.createContext("/fixture/gz/index.pb") { exchange ->
            send(exchange, 200, loadResource("/repository/fixture-store.pb.gz"))
        }
        http.createContext("/fixture/second/index.pb") { exchange ->
            if (secondStatus == 200) {
                send(exchange, 200, loadResource("/repository/fixture-store.pb"))
            } else {
                send(exchange, secondStatus, "unavailable".toByteArray(UTF_8))
            }
        }
        http.createContext("/fixture/legacy/index.min.json") { exchange ->
            send(exchange, 200, legacyStubArray().toByteArray(UTF_8))
        }
        http.createContext("/fixture/legacy/repo.json") { exchange ->
            val body = """
                {"index_v2":${q(repo("/fixture/legacy/index.pb"))},
                 "meta":{"name":"Legacy Store","signingKeyFingerprint":"deadbeef",
                         "website":"https://legacy.test"}}
            """.trimIndent()
            send(exchange, 200, body.toByteArray(UTF_8))
        }
        http.createContext("/fixture/legacy/index.pb") { exchange ->
            send(exchange, 200, loadResource("/repository/fixture-store.pb.gz"))
        }
        http.createContext("/fixture/plain/index.min.json") { exchange ->
            val body = """
                [{"name":"Tachiyomi: Alpha","pkg":"app.alpha","apk":"alpha.apk","lang":"en",
                  "code":10203,"version":"1.2.3","nsfw":0,
                  "sources":[{"id":1,"lang":"en","name":"Alpha","baseUrl":"https://alpha.test"}]}]
            """.trimIndent()
            send(exchange, 200, body.toByteArray(UTF_8))
        }
        http.createContext("/fixture/plain/repo.json") { exchange ->
            val body = """
                {"meta":{"name":"Plain Store","shortName":"PLN",
                         "website":"https://plain.test","signingKeyFingerprint":"cafebabe"}}
            """.trimIndent()
            send(exchange, 200, body.toByteArray(UTF_8))
        }
        http.createContext("/fixture/bad.pb") { exchange ->
            // 0x08 = field 1, varint; the value byte 0xFF never terminates → truncated varint.
            send(exchange, 200, byteArrayOf(0x08, 0xFF.toByte()))
        }
        http.createContext("/fixture/broken/index.pb") { exchange ->
            send(exchange, 500, "boom".toByteArray(UTF_8))
        }
        http.createContext("/fixture/real/index.pb") { exchange ->
            send(exchange, 200, loadResource("/repository/keiyoushi-index-2026-12.pb"))
        }
        http.createContext("/apk/tachiyomi-all.alpha-v1.0.0.jar") { exchange ->
            send(exchange, 200, ByteArray(64) { 0x50 })
        }
        http.start()
    }

    @AfterEach
    fun stopRepo() {
        http.stop(0)
    }

    // --- index decoding --------------------------------------------------------------------

    @Test
    fun `lists a protobuf index with the upstream field semantics`() {
        withServer { server ->
            val response = get(server, "/api/extensions/repository?url=${enc(repo("/fixture/index.pb"))}")
            assertEquals(200, response.statusCode(), String(response.body(), UTF_8))
            val body = response.jsonObject
            assertEquals("protobuf", body.text("format"))
            assertEquals("Fixture Store", body.text("repositoryName"))
            assertEquals(2, body.int("total"))
            val entries = body.array("extensions")
            val alpha = entries.first { it.jsonObject.text("packageName") == "app.alpha" }.jsonObject
            assertEquals("Alpha", alpha.text("name"))
            assertEquals("https://fixture.test/apk/alpha.apk", alpha.text("apkUrl"))
            assertEquals("1.2.3", alpha.text("versionName"))
            assertEquals(10203, alpha["versionCode"]!!.jsonPrimitive.content.toInt())
            assertEquals("en", alpha.text("lang"))
            val beta = entries.first { it.jsonObject.text("packageName") == "app.beta" }.jsonObject
            // Two source languages collapse to "all", exactly like upstream's available extension.
            assertEquals("all", beta.text("lang"))
        }
    }

    @Test
    fun `decompresses a gzipped protobuf index`() {
        withServer { server ->
            val response = get(server, "/api/extensions/repository?url=${enc(repo("/fixture/gz/index.pb"))}")
            assertEquals(200, response.statusCode(), String(response.body(), UTF_8))
            assertEquals(2, response.jsonObject.int("total"))
            assertEquals("protobuf", response.jsonObject.text("format"))
        }
    }

    @Test
    fun `follows a legacy index through repo json to index_v2`() {
        withServer { server ->
            val response = get(server, "/api/extensions/repository?url=${enc(repo("/fixture/legacy/index.min.json"))}")
            assertEquals(200, response.statusCode(), String(response.body(), UTF_8))
            val body = response.jsonObject
            // The stub array has one row; the real catalogue is the protobuf v2 index.
            assertEquals(2, body.int("total"))
            assertEquals("protobuf", body.text("format"))
            assertEquals(repo("/fixture/legacy/index.pb"), body.text("url"))
            assertEquals("Fixture Store", body.text("repositoryName"))
        }
    }

    @Test
    fun `keeps a legacy array without index_v2 and strips the Tachiyomi prefix`() {
        withServer { server ->
            val response = get(server, "/api/extensions/repository?url=${enc(repo("/fixture/plain/index.min.json"))}")
            assertEquals(200, response.statusCode(), String(response.body(), UTF_8))
            val body = response.jsonObject
            assertEquals("legacy-json", body.text("format"))
            assertEquals("Plain Store", body.text("repositoryName"))
            assertEquals(1, body.int("total"))
            val entry = body.array("extensions").first().jsonObject
            assertEquals("Alpha", entry.text("name"))
            assertEquals(repo("/fixture/plain/apk/alpha.apk"), entry.text("apkUrl"))
        }
    }

    @Test
    fun `rejects bytes that are neither JSON nor protobuf`() {
        withServer { server ->
            val response = get(server, "/api/extensions/repository?url=${enc(repo("/fixture/bad.pb"))}")
            assertEquals(502, response.statusCode())
            assertEquals("repository_invalid", response.jsonObject.text("code"))
        }
    }

    @Test
    fun `parses the real Keiyoushi index pb`() {
        withServer { server ->
            val response = get(server, "/api/extensions/repository?url=${enc(repo("/fixture/real/index.pb"))}")
            assertEquals(200, response.statusCode(), String(response.body(), UTF_8))
            val body = response.jsonObject
            assertEquals("protobuf", body.text("format"))
            assertEquals("Keiyoushi", body.text("repositoryName"))
            assertTrue(body.int("total") > 1000, "real index should list > 1000 extensions")
            val entries = body.array("extensions")
            assertTrue(entries.all { entry ->
                val row = entry.jsonObject
                row.text("name").isNotBlank() &&
                    row.text("packageName").isNotBlank() &&
                    row.text("apkUrl").startsWith("https://") &&
                    row.text("lang").isNotBlank()
            }, "every parsed entry needs a name, package, apk url and language")
        }
    }

    // --- repository management -------------------------------------------------------------

    @Test
    fun `adds lists toggles and deletes repositories`() {
        withServer { server ->
            val added = post(server, "/api/extensions/repositories", """{"url":${q(repo("/fixture/index.pb"))}}""")
            assertEquals(200, added.statusCode(), String(added.body(), UTF_8))
            val addBody = added.jsonObject
            assertEquals(true, addBody["ok"]!!.jsonPrimitive.content.toBoolean())
            assertEquals(1, addBody.int("total"))
            assertEquals("Fixture Store", addBody["repository"]!!.jsonObject.text("name"))
            assertEquals("deadbeef", addBody["repository"]!!.jsonObject.text("signingKey"))

            val listed = get(server, "/api/extensions/repositories")
            assertEquals(1, listed.jsonObject.int("total"))
            val row = listed.jsonObject.array("repositories").first().jsonObject
            assertEquals(repo("/fixture/index.pb"), row.text("indexUrl"))
            assertEquals("true", row["enabled"]!!.jsonPrimitive.content)

            val catalog = get(server, "/api/extensions/repositories/extensions")
            assertEquals(2, catalog.jsonObject.int("total"))
            assertEquals(1, catalog.jsonObject.int("storeCount"))
            assertEquals(0, catalog.jsonObject.int("failures"))
            assertEquals("Fixture Store", catalog.jsonObject.array("stores").first().jsonObject.text("name"))

            val disabled = put(server, "/api/extensions/repositories", """{"url":${q(repo("/fixture/index.pb"))},"enabled":false}""")
            assertEquals(200, disabled.statusCode(), String(disabled.body(), UTF_8))
            val skipped = get(server, "/api/extensions/repositories/extensions").jsonObject
            assertEquals(0, skipped.int("total"))
            assertEquals(0, skipped.int("storeCount"))
            val skippedStore = skipped.array("stores").first().jsonObject
            assertEquals("true", skippedStore["skipped"]!!.jsonPrimitive.content)

            val enabledAgain = put(server, "/api/extensions/repositories", """{"url":${q(repo("/fixture/index.pb"))},"enabled":true}""")
            assertEquals(200, enabledAgain.statusCode())
            assertEquals(2, get(server, "/api/extensions/repositories/extensions").jsonObject.int("total"))

            val removed = delete(server, "/api/extensions/repositories?url=${enc(repo("/fixture/index.pb"))}")
            assertEquals(200, removed.statusCode(), String(removed.body(), UTF_8))
            assertEquals(0, removed.jsonObject.int("total"))
            assertEquals(0, get(server, "/api/extensions/repositories").jsonObject.int("total"))
        }
    }

    @Test
    fun `rejects a duplicate repository with an explicit code`() {
        withServer { server ->
            val url = repo("/fixture/index.pb")
            assertEquals(200, post(server, "/api/extensions/repositories", """{"url":${q(url)}}""").statusCode())
            val duplicate = post(server, "/api/extensions/repositories", """{"url":${q(url)}}""")
            assertEquals(409, duplicate.statusCode(), String(duplicate.body(), UTF_8))
            assertEquals("repository_exists", duplicate.jsonObject.text("code"))
        }
    }

    @Test
    fun `keeps the healthy stores when one repository fails`() {
        withServer { server ->
            assertEquals(200, post(server, "/api/extensions/repositories", """{"url":${q(repo("/fixture/index.pb"))}}""").statusCode())
            assertEquals(200, post(server, "/api/extensions/repositories", """{"url":${q(repo("/fixture/second/index.pb"))}}""").statusCode())
            secondStatus = 500
            val catalog = get(server, "/api/extensions/repositories/extensions").jsonObject
            assertEquals(2, catalog.int("total"))
            assertEquals(2, catalog.int("storeCount"))
            assertEquals(1, catalog.int("failures"))
            val broken = catalog.array("stores").first { it.jsonObject.text("indexUrl") == repo("/fixture/second/index.pb") }.jsonObject
            assertEquals("false", broken["ok"]!!.jsonPrimitive.content)
            assertEquals("repository_unreachable", broken.text("errorCode"))
            assertTrue(broken["extensions"]!!.jsonArray.isEmpty())
        }
    }

    @Test
    fun `reports a signing key change instead of accepting the new store`() {
        withServer { server ->
            assertEquals(200, post(server, "/api/extensions/repositories", """{"url":${q(repo("/fixture/index.pb"))}}""").statusCode())
            // The URL now serves a store signed by another key: a refresh must not silently adopt it.
            servedStore = """
                {"name":"Other Store","badgeLabel":"OTH","signingKey":"cafebabe",
                 "extensionList":{"extensions":[{"name":"Gamma","packageName":"app.gamma",
                   "resources":{"apkUrl":"https://other.test/gamma.apk"},
                   "versionCode":1,"versionName":"1.0","sources":[{"language":"en"}]}]}}
            """.trimIndent().toByteArray(UTF_8)
            val catalog = get(server, "/api/extensions/repositories/extensions").jsonObject
            assertEquals(1, catalog.int("failures"))
            assertEquals(0, catalog.int("total"))
            val store = catalog.array("stores").first().jsonObject
            assertEquals("repository_changed", store.text("errorCode"))
            // The saved row still carries the original key.
            val row = get(server, "/api/extensions/repositories").jsonObject.array("repositories").first().jsonObject
            assertEquals("deadbeef", row.text("signingKey"))
        }
    }

    @Test
    fun `repository list survives an engine restart`() {
        withServer { server ->
            assertEquals(200, post(server, "/api/extensions/repositories", """{"url":${q(repo("/fixture/index.pb"))}}""").statusCode())
        }
        withServer { server ->
            val body = get(server, "/api/extensions/repositories").jsonObject
            assertEquals(1, body.int("total"))
            assertEquals("Fixture Store", body.array("repositories").first().jsonObject.text("name"))
        }
    }

    @Test
    fun `rejects an unknown repository on delete and toggle`() {
        withServer { server ->
            val missing = "http://127.0.0.1:${http.address.port}/nothing-here/index.pb"
            val deleteResponse = delete(server, "/api/extensions/repositories?url=${enc(missing)}")
            assertEquals(404, deleteResponse.statusCode())
            assertEquals("repository_not_found", deleteResponse.jsonObject.text("code"))
            val toggle = put(server, "/api/extensions/repositories", """{"url":${q(missing)},"enabled":false}""")
            assertEquals(404, toggle.statusCode())
            assertEquals("repository_not_found", toggle.jsonObject.text("code"))
        }
    }

    @Test
    fun `a corrupt repository file loads as empty and the next write repairs it`() {
        val file = tempDir.resolve("config/extension-repositories.json")
        java.nio.file.Files.createDirectories(file.parent)
        java.nio.file.Files.writeString(file, "{ this is not json")

        val store = ExtensionRepositoryStore(file)
        assertEquals(0, store.list().size)
        store.upsert(StoredRepository(indexUrl = "https://x.test/index.pb", name = "X"))
        assertEquals(listOf("https://x.test/index.pb"), store.list().map { it.indexUrl })
    }

    @Test
    fun `download keeps the served file name so the host can derive a jar identity`() {
        val repository = ExtensionRepository(tempDir.resolve("cache"))
        val file = repository.downloadApk(repo("/apk/tachiyomi-all.alpha-v1.0.0.jar"))
        val directory = file.parent
        try {
            // A jar without Tachiyomi manifest metadata is identified by this name; a random temp
            // name would install it as package "extension" with a numeric version.
            assertEquals("tachiyomi-all.alpha-v1.0.0.jar", file.fileName.toString())
        } finally {
            java.nio.file.Files.deleteIfExists(file)
            java.nio.file.Files.deleteIfExists(directory)
        }
        assertTrue(!java.nio.file.Files.exists(directory))
    }

    // --- helpers ---------------------------------------------------------------------------

    private fun legacyStubArray(): String = """
        [{"name":"Outdated App","pkg":"app.stub","apk":"stub.apk","lang":"all",
          "code":1,"version":"1.0.0","nsfw":0,"sources":[]}]
    """.trimIndent()

    private fun repo(path: String): String = "http://127.0.0.1:${http.address.port}$path"

    private fun send(exchange: com.sun.net.httpserver.HttpExchange, status: Int, body: ByteArray) {
        exchange.sendResponseHeaders(status, body.size.toLong())
        exchange.responseBody.use { it.write(body) }
    }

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

    private fun put(server: EngineServer, path: String, body: String): HttpResponse<ByteArray> =
        send(server, "PUT", path, body)

    private fun delete(server: EngineServer, path: String): HttpResponse<ByteArray> =
        send(server, "DELETE", path, null)

    private fun send(server: EngineServer, method: String, path: String, body: String?): HttpResponse<ByteArray> {
        val builder = HttpRequest.newBuilder(URI.create(server.baseUrl + path))
            .timeout(Duration.ofSeconds(60))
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
        const val TOKEN = "repositories-token"
        val CLIENT: HttpClient = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()

        /**
         * `/repository/fixture-store.pb` is a protobuf `NetworkExtensionStore` encoded byte by byte
         * from the schema (by an independent script, not through the parser under test): the name,
         * badge, signing key, contact, an unknown string field (5) and an unknown varint (99), plus
         * a v2 extension list with one `en` entry and one multi-language entry. `.gz` is the same
         * message gzip-compressed, as Keiyoushi serves `index.pb`.
         */
        fun loadResource(path: String): ByteArray {
            val stream = checkNotNull(
                ExtensionRepositoryManagementTest::class.java.getResourceAsStream(path),
            ) { "missing test resource $path" }
            return stream.use { it.readBytes() }
        }
    }
}
