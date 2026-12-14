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
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.Duration
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * T77 (aligned with upstream): the local source is always present and reads the fixed
 * `<engine data>/local` directory — there is no folder picker, same as `StorageManager
 * .getLocalSourceDirectory()` on Android.
 */
class LocalSourceHttpTest {

    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `local source is always listed and browses the fixed directory`() {
        val dataDir = tempDir.resolve("data")
        withServer(dataDir) { server ->
            val empty = get(server, "/api/local-source").jsonObject
            assertEquals(true, empty["active"]!!.jsonPrimitive.content.toBoolean())
            assertTrue(empty.text("path").replace('\\', '/').endsWith("/local"), empty.text("path"))

            val sources = get(server, "/api/sources").jsonObject.array("sources")
            assertTrue(sources.any { it.jsonObject.text("id") == "local" }, "本地图源必须始终出现在源列表：$sources")
            assertEquals(0, get(server, "/api/sources/local/browse?order=popular").jsonObject.array("mangas").size)

            val root = dataDir.resolve("local")
            val seriesA = Files.createDirectories(root.resolve("系列A"))
            writeCbz(seriesA.resolve("第1话.cbz"), listOf("page1.png", "page10.png", "page2.png"))
            val seriesB = Files.createDirectories(root.resolve("系列B").resolve("第1话"))
            Files.write(seriesB.resolve("01.png"), PNG)
            Files.write(seriesB.resolve("02.png"), PNG)
            // Latest sorts by the series directory's mtime: make B the newer one.
            Files.setLastModifiedTime(seriesA, FileTime.fromMillis(1_000_000))
            Files.setLastModifiedTime(seriesB.parent, FileTime.fromMillis(2_000_000))

            val popular = get(server, "/api/sources/local/browse?order=popular&page=1").jsonObject
            assertEquals(listOf("系列A", "系列B"), popular.array("mangas").map { it.jsonObject.text("title") })
            val latest = get(server, "/api/sources/local/browse?order=latest&page=1").jsonObject
            assertEquals(listOf("系列B", "系列A"), latest.array("mangas").map { it.jsonObject.text("title") })

            val search = get(server, "/api/sources/local/search?q=${enc("系列A")}").jsonObject
            assertEquals(1, search.array("mangas").size)

            val mangaUrl = popular.array("mangas")[0].jsonObject.text("url")
            val details = get(server, "/api/manga?source=local&url=${enc(mangaUrl)}").jsonObject
            val chapters = details.array("chapters")
            assertEquals(1, chapters.size)
            assertEquals("第1话", chapters[0].jsonObject.text("name"))
            assertEquals(3, chapters[0].jsonObject.int("pageCount"))

            val chapterUrl = chapters[0].jsonObject.text("url")
            val pages = get(server, "/api/reader/pages?source=local&manga=${enc(mangaUrl)}&chapter=${enc(chapterUrl)}").jsonObject
            assertEquals(3, pages.int("pageCount"))
            val pageUrls = pages.array("pages").map { it.jsonObject.text("url") }
            assertTrue(pageUrls[0].contains("page1") && pageUrls[1].contains("page2") && pageUrls[2].contains("page10"), pageUrls.toString())

            val image = get(server, pageUrls[0])
            assertEquals(200, image.statusCode(), String(image.body(), UTF_8))
            assertEquals("image/png", image.headers().firstValue("Content-Type").orElse(""))
            assertTrue(image.body().isNotEmpty())
        }
    }

    @Test
    fun `paths outside the local directory are rejected`() {
        withServer(tempDir.resolve("data")) { server ->
            val outside = Files.createDirectories(tempDir.resolve("outside/series"))
            val response = get(server, "/api/manga?source=local&url=${enc(outside.toUri().toString())}")
            assertEquals(404, response.statusCode())
            assertEquals("manga_not_found", response.jsonObject.text("code"))
        }
    }

    // --- helpers -------------------------------------------------------------------------

    private fun writeCbz(target: Path, names: List<String>) {
        ZipOutputStream(Files.newOutputStream(target)).use { zip ->
            names.forEach { name ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(PNG)
                zip.closeEntry()
            }
        }
    }

    private fun withServer(dataDir: Path, block: (EngineServer) -> Unit) {
        val engine = ShioriEngine.start(
            dataDir = dataDir,
            host = FixtureSourceHost(),
            extensionsDir = tempDir.resolve("extensions"),
        )
        EngineServer.create(engine, TOKEN).also { it.start() }.use(block)
    }

    private fun get(server: EngineServer, path: String): HttpResponse<ByteArray> = send(server, "GET", path, null)

    private fun send(server: EngineServer, method: String, path: String, body: String?): HttpResponse<ByteArray> {
        val builder = HttpRequest.newBuilder(URI.create(server.baseUrl + path))
            .timeout(Duration.ofSeconds(30))
            .header("Authorization", "Bearer $TOKEN")
        builder.method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        return CLIENT.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray())
    }

    private val HttpResponse<ByteArray>.jsonObject: JsonObject
        get() = Json.parseToJsonElement(String(body(), UTF_8)).jsonObject

    private fun JsonObject.text(key: String): String = this[key]!!.jsonPrimitive.content
    private fun JsonObject.int(key: String): Int = this[key]!!.jsonPrimitive.content.toInt()
    private fun JsonObject.array(key: String): kotlinx.serialization.json.JsonArray = this[key]!!.jsonArray
    private fun enc(value: String): String = URLEncoder.encode(value, UTF_8)

    private companion object {
        const val TOKEN = "local-source-token"

        val PNG: ByteArray = java.util.Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=",
        )

        val CLIENT: HttpClient = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()
    }
}
