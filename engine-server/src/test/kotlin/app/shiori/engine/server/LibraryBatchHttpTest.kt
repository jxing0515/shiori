package app.shiori.engine.server

import app.shiori.desktop.ShioriEngine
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
 * T72: shelf batch actions (upstream multi-select).
 *
 * Effects are asserted through the normal read endpoints — unread from `GET /api/library`, chapter
 * flags from `GET /api/manga`, membership from `GET /api/library/{key}/categories` — so a batch can
 * never report success without the database actually changing.
 */
class LibraryBatchHttpTest {

    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `mark read then unread changes the shelf and chapter flags`() {
        withServer { server ->
            addManga(server, MANGA_ONE)
            assertEquals(2, libraryUnread(server), "一部 2 话未读")

            val marked = post(server, "/api/library/actions", """{"action":"mark-read","keys":["${key(MANGA_ONE)}"]}""")
            assertEquals(200, marked.statusCode(), msg(marked))
            val body = marked.jsonObject
            assertEquals(1, body.int("updated"))
            assertEquals(2, body.int("chaptersChanged"), "两章都应写入已读")
            assertEquals(0, body.array("failures").size)
            assertEquals(0, libraryUnread(server), "批量已读后未读应为 0")
            assertTrue(chapterReadFlags(server, MANGA_ONE).all { it }, "章节行读标记必须真实写入")

            val unread = post(server, "/api/library/actions", """{"action":"mark-unread","keys":["${key(MANGA_ONE)}"]}""")
            assertEquals(200, unread.statusCode(), msg(unread))
            assertEquals(2, unread.jsonObject.int("chaptersChanged"))
            assertEquals(2, libraryUnread(server), "标记未读后未读应为 2")
            assertTrue(chapterReadFlags(server, MANGA_ONE).none { it }, "标记未读后章节应为未读")
        }
    }

    @Test
    fun `batch applies per key and reports partial failures`() {
        withServer { server ->
            addManga(server, MANGA_ONE)
            addManga(server, MANGA_TWO)
            val categoryId = createCategory(server, "批量分类")

            val categorised = post(
                server,
                "/api/library/actions",
                """{"action":"category-add","keys":["${key(MANGA_ONE)}","${key(MANGA_TWO)}"],"categoryId":$categoryId}""",
            )
            assertEquals(200, categorised.statusCode(), msg(categorised))
            assertEquals(2, categorised.jsonObject.int("updated"))
            val membership = get(server, "/api/library/${enc(key(MANGA_TWO))}/categories").jsonObject.array("categoryIds")
            assertTrue(membership.any { it.jsonPrimitive.content.toLong() == categoryId }, "第二部应已在分类里")

            // One valid key plus one that is not on the shelf: the valid one applies, the other is reported.
            val mixed = post(
                server,
                "/api/library/actions",
                """{"action":"category-remove","keys":["${key(MANGA_ONE)}","1/does-not-exist"],"categoryId":$categoryId}""",
            ).jsonObject
            assertEquals(1, mixed.int("updated"))
            assertEquals(1, mixed.array("failures").size)

            val removed = post(
                server,
                "/api/library/actions",
                """{"action":"remove","keys":["${key(MANGA_ONE)}","${key(MANGA_TWO)}"]}""",
            )
            assertEquals(200, removed.statusCode(), msg(removed))
            assertEquals(2, removed.jsonObject.int("updated"))
            assertEquals(0, get(server, "/api/library").jsonObject.int("total"), "批量移出后书架应为空")
        }
    }

    @Test
    fun `invalid batches are rejected before touching the shelf`() {
        withServer { server ->
            addManga(server, MANGA_ONE)
            assertEquals(
                400,
                post(server, "/api/library/actions", """{"action":"explode","keys":["${key(MANGA_ONE)}"]}""").statusCode(),
            )
            assertEquals(400, post(server, "/api/library/actions", """{"action":"remove","keys":[]}""").statusCode())
            assertEquals(
                400,
                post(server, "/api/library/actions", """{"action":"category-add","keys":["${key(MANGA_ONE)}"]}""").statusCode(),
            )
            assertEquals(
                404,
                post(
                    server,
                    "/api/library/actions",
                    """{"action":"category-add","keys":["${key(MANGA_ONE)}"],"categoryId":9999}""",
                ).statusCode(),
            )
            assertEquals(1, get(server, "/api/library").jsonObject.int("total"), "被拒绝的批量不能改动书架")
        }
    }

    // --- helpers -------------------------------------------------------------------------

    private fun withServer(block: (EngineServer) -> Unit) {
        val engine = ShioriEngine.start(
            dataDir = tempDir.resolve("data"),
            host = FixtureSourceHost(),
            extensionsDir = tempDir.resolve("extensions"),
        )
        EngineServer.create(engine, TOKEN).also { it.start() }.use(block)
    }

    private fun addManga(server: EngineServer, mangaUrl: String) {
        val response = post(server, "/api/library", """{"sourceId":"1","url":${q(mangaUrl)}}""")
        assertEquals(200, response.statusCode(), msg(response))
    }

    private fun createCategory(server: EngineServer, name: String): Long {
        val response = post(server, "/api/categories", """{"name":${q(name)}}""")
        assertEquals(200, response.statusCode(), msg(response))
        return response.jsonObject["category"]!!.jsonObject.text("id").toLong()
    }

    private fun libraryUnread(server: EngineServer): Int =
        get(server, "/api/library").jsonObject.int("unreadTotal")

    private fun chapterReadFlags(server: EngineServer, mangaUrl: String): List<Boolean> =
        get(server, "/api/manga?source=1&url=${enc(mangaUrl)}").jsonObject.array("chapters")
            .map { it.jsonObject.text("read").toBoolean() }

    private fun key(mangaUrl: String): String = "1/$mangaUrl"

    private fun get(server: EngineServer, path: String): HttpResponse<ByteArray> = send(server, "GET", path, null)

    private fun post(server: EngineServer, path: String, body: String): HttpResponse<ByteArray> =
        send(server, "POST", path, body)

    private fun send(server: EngineServer, method: String, path: String, body: String?): HttpResponse<ByteArray> {
        val builder = HttpRequest.newBuilder(URI.create(server.baseUrl + path))
            .timeout(Duration.ofSeconds(30))
            .header("Authorization", "Bearer $TOKEN")
        if (body != null) {
            builder.header("Content-Type", "application/json")
            builder.method(method, HttpRequest.BodyPublishers.ofString(body))
        } else {
            builder.method(method, HttpRequest.BodyPublishers.noBody())
        }
        return CLIENT.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray())
    }

    private fun msg(response: HttpResponse<ByteArray>): String = String(response.body(), UTF_8)

    private val HttpResponse<ByteArray>.jsonObject: JsonObject
        get() = Json.parseToJsonElement(String(body(), UTF_8)).jsonObject

    private fun JsonObject.text(key: String): String = this[key]!!.jsonPrimitive.content
    private fun JsonObject.int(key: String): Int = this[key]!!.jsonPrimitive.content.toInt()
    private fun JsonObject.array(key: String): kotlinx.serialization.json.JsonArray = this[key]!!.jsonArray
    private fun enc(value: String): String = URLEncoder.encode(value, UTF_8)
    private fun q(value: String): String = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    private companion object {
        const val TOKEN = "library-batch-token"
        const val MANGA_ONE = "fixture://manga/1"
        const val MANGA_TWO = "fixture://manga/2"
        val CLIENT: HttpClient = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()
    }
}
