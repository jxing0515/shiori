package app.shiori.engine.server

import app.shiori.desktop.ShioriEngine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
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
 * T70: the download queue over HTTP.
 *
 * Everything runs offline through `FixtureSourceHost` (3 mangas × 2 chapters × 24 real PNG pages),
 * so this is a real download: the chapter is written to `<data>/downloads`, then the reader's page
 * endpoint answers from the local files (`file:` pages) instead of the source.
 */
class DownloadsHttpTest {

    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `empty queue reports concurrency and zero work`() {
        withServer { server ->
            val queue = get(server, "/api/downloads").jsonObject()
            assertEquals(200, get(server, "/api/downloads").statusCode())
            assertEquals(0, queue.int("total"))
            assertEquals(0, queue.int("active"))
            assertEquals(0, queue.int("completed"))
            assertTrue(queue.bool("paused").not(), "队列默认不暂停")
            assertTrue(queue.int("concurrency") >= 1, "并发数来自设置，至少为 1")
            assertEquals(0, queue["downloaded"]!!.jsonObject.int("chapterCount"))
        }
    }

    @Test
    fun `queued chapter is downloaded to disk and then read from disk`() {
        withServer { server ->
            val chapterUrl = firstChapterUrl(server, MANGA)
            val queued = post(
                server,
                "/api/downloads",
                """{"sourceId":"1","mangaUrl":${q(MANGA)},"chapterUrl":${q(chapterUrl)}}""",
            )
            assertEquals(200, queued.statusCode())
            assertTrue(queued.jsonObject().bool("queued"), "第一次入队应当真的排入")

            val done = awaitCompleted(server, timeoutMillis = 90_000)
            assertEquals(1, done.int("completed"), "下载完成后队列应显示 1 章已完成")
            val downloaded = done["downloaded"]!!.jsonObject
            assertTrue(downloaded.int("chapterCount") >= 1, "磁盘聚合应看到已下载章节")
            assertTrue((downloaded["totalBytes"]!!.jsonPrimitive.content).toLong() > 0L, "下载必须占用磁盘")

            // Reading now comes from the downloaded files, not the source.
            val pages = get(server, "/api/reader/pages?source=1&manga=${enc(MANGA)}&chapter=${enc(chapterUrl)}")
                .jsonObject()
            assertEquals(24, pages.int("pageCount"))
            val firstUrl = pages.array("pages")[0].jsonObject.text("url")
            assertTrue(firstUrl.contains("file", ignoreCase = true), "已下载章节应从本地文件读：$firstUrl")

            // Idempotent: enqueueing the same chapter again is not a second download.
            val again = post(
                server,
                "/api/downloads",
                """{"sourceId":"1","mangaUrl":${q(MANGA)},"chapterUrl":${q(chapterUrl)}}""",
            ).jsonObject()
            assertFalse(again.bool("queued"), "已下载的章节不应重复入队")
        }
    }

    @Test
    fun `removing a downloaded chapter deletes its files`() {
        withServer { server ->
            val chapterUrl = firstChapterUrl(server, MANGA)
            post(server, "/api/downloads", """{"sourceId":"1","mangaUrl":${q(MANGA)},"chapterUrl":${q(chapterUrl)}}""")
            val done = awaitCompleted(server, timeoutMillis = 90_000)
            val chapterId = done.array("items")[0].jsonObject.text("chapterId")

            val after = post(server, "/api/downloads/actions", """{"action":"remove","chapterId":$chapterId}""")
                .jsonObject()
            assertEquals(0, after["downloaded"]!!.jsonObject.int("chapterCount"), "删除后磁盘聚合应为 0")
            val pages = get(server, "/api/reader/pages?source=1&manga=${enc(MANGA)}&chapter=${enc(chapterUrl)}")
                .jsonObject()
            val firstUrl = pages.array("pages")[0].jsonObject.text("url")
            assertFalse(firstUrl.contains("file", ignoreCase = true), "文件删除后应回到源：$firstUrl")
        }
    }

    @Test
    fun `pause resume and cancel all are reflected in the queue`() {
        withServer { server ->
            val paused = post(server, "/api/downloads/actions", """{"action":"pause"}""").jsonObject()
            assertTrue(paused.bool("paused"))
            val resumed = post(server, "/api/downloads/actions", """{"action":"resume"}""").jsonObject()
            assertFalse(resumed.bool("paused"))
            val cleared = post(server, "/api/downloads/actions", """{"action":"cancel-all"}""").jsonObject()
            assertEquals(0, cleared.int("active"), "cancel-all 后不应还有排队/下载中的章节")
        }
    }

    @Test
    fun `invalid requests are rejected with stable codes`() {
        withServer { server ->
            val missing = post(server, "/api/downloads", """{"sourceId":"1","mangaUrl":${q(MANGA)}}""")
            assertEquals(400, missing.statusCode())
            assertEquals("invalid_json", missing.jsonObject().text("code"))

            val unknownChapter = post(
                server,
                "/api/downloads",
                """{"sourceId":"1","mangaUrl":${q(MANGA)},"chapterUrl":"fixture://manga/1/chapter/99"}""",
            )
            assertEquals(404, unknownChapter.statusCode())
            assertEquals("chapter_not_found", unknownChapter.jsonObject().text("code"))

            val unknownAction = post(server, "/api/downloads/actions", """{"action":"explode"}""")
            assertEquals(400, unknownAction.statusCode())
            assertEquals("unknown_action", unknownAction.jsonObject().text("code"))

            val noChapter = post(server, "/api/downloads/actions", """{"action":"cancel"}""")
            assertEquals(400, noChapter.statusCode())
            assertEquals("missing_parameter", noChapter.jsonObject().text("code"))

            val wrongMethod = get(server, "/api/downloads/actions")
            assertEquals(405, wrongMethod.statusCode())
        }
    }

    // --- helpers -------------------------------------------------------------------------

    private fun withServer(block: (EngineServer) -> Unit) {
        val dataDir = tempDir.resolve("data")
        val engine = ShioriEngine.start(
            dataDir = dataDir,
            host = FixtureSourceHost(),
            extensionsDir = tempDir.resolve("extensions"),
        )
        EngineServer.create(engine, TOKEN).also { it.start() }.use(block)
    }

    private fun firstChapterUrl(server: EngineServer, mangaUrl: String): String {
        val detail = get(server, "/api/manga?source=1&url=${enc(mangaUrl)}").jsonObject()
        return detail.array("chapters")[0].jsonObject.text("url")
    }

    /** Polls `GET /api/downloads` until the queue has no active work (the client does the same). */
    private fun awaitCompleted(server: EngineServer, timeoutMillis: Long): JsonObject {
        val deadline = System.nanoTime() + timeoutMillis * 1_000_000
        var last: JsonObject = get(server, "/api/downloads").jsonObject()
        while (System.nanoTime() < deadline) {
            if (last.int("active") == 0 && last.int("total") > 0) return last
            Thread.sleep(80)
            last = get(server, "/api/downloads").jsonObject()
        }
        throw AssertionError("下载未在 ${timeoutMillis}ms 内完成：$last")
    }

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

    private fun HttpResponse<ByteArray>.jsonObject(): JsonObject =
        Json.parseToJsonElement(String(body(), UTF_8)).jsonObject

    private fun JsonObject.text(key: String): String = this[key]!!.jsonPrimitive.content
    private fun JsonObject.int(key: String): Int = this[key]!!.jsonPrimitive.content.toInt()
    private fun JsonObject.bool(key: String): Boolean = this[key]!!.jsonPrimitive.content.toBoolean()
    private fun JsonObject.array(key: String): JsonArray = this[key]!!.jsonArray
    private fun enc(value: String): String = URLEncoder.encode(value, UTF_8)
    private fun q(value: String): String =
        "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    private companion object {
        const val TOKEN = "downloads-test-token"
        const val MANGA = "fixture://manga/1"
        val CLIENT: HttpClient = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()
    }
}
