package app.shiori.engine.server

import app.shiori.desktop.ShioriEngine
import app.shiori.desktop.e2e.FakeSourceHost
import app.shiori.sourcehost.api.ExtensionPreferenceDto
import app.shiori.sourcehost.api.ExtensionPreferenceScreenDto
import app.shiori.sourcehost.api.ExtensionPreferenceType
import app.shiori.sourcehost.api.MangaDto
import app.shiori.sourcehost.api.MangaPageDto
import app.shiori.sourcehost.api.PageDto
import app.shiori.sourcehost.api.SourceHostApi
import app.shiori.sourcehost.api.SourceHostException
import app.shiori.sourcehost.api.filters.CheckBoxFilterDto
import app.shiori.sourcehost.api.filters.FilterListDto
import app.shiori.sourcehost.api.filters.GroupFilterDto
import app.shiori.sourcehost.api.filters.HeaderFilterDto
import app.shiori.sourcehost.api.filters.TextFilterDto
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.Base64

/**
 * T44 — the HTTP contract the Electron shelf page depends on.
 *
 * Everything runs offline: the engine is built with [FakeSourceHost] (an in-process
 * `SourceHostApi` from `:engine-core`'s test fixtures) and a temporary data directory, so no child
 * JVM is spawned and no network call is made. The JDK's own [HttpClient] is the client — the same
 * "no new external dependency" rule as the server side.
 *
 * Coverage: auth (missing/wrong token, query token for `<img>`), the error envelope, sources,
 * library read/add/idempotency, manga details, reader pages, image proxying with ETag/304, local
 * `file:` page rules, offline chapter errors and the loopback-only bind.
 */
class EngineServerHttpTest {

    @TempDir
    lateinit var tempDir: File

    private val client: HttpClient = HttpClient.newBuilder()
        .version(HttpClient.Version.HTTP_1_1)
        .connectTimeout(Duration.ofSeconds(10))
        .build()

    @Test
    fun `health is open while every api and image path needs a valid token`() {
        withServer { server, _ ->
            val health = get(server, "/health", token = null)
            assertEquals(200, health.statusCode())
            val body = health.jsonObject()
            assertEquals("ok", body.text("status"))
            assertEquals("shiori-engine", body.text("service"))
            assertEquals(EngineServer.API_VERSION, body.int("apiVersion"))
            assertTrue(body.int("pid") > 0)
            assertEquals("*", health.header("Access-Control-Allow-Origin"))

            // /health is a readiness probe; a caller without the token must still be able to see it.
            assertEquals(200, get(server, "/health", token = "wrong").statusCode())

            val protected = listOf(
                "/api/sources",
                "/api/library",
                "/api/manga?source=1&url=x",
                "/api/reader/pages?source=1&manga=m&chapter=c",
                "/api/reader/progress?source=1&manga=m&chapter=c",
                // T57 management surface: every new path is behind the same Bearer check.
                "/api/history",
                "/api/history/1",
                "/api/updates",
                "/api/updates/check",
                "/api/updates/errors",
                "/api/categories",
                "/api/categories/1",
                "/api/sort-tags",
                "/api/statistics",
                "/api/settings",
                "/api/storage/usage",
                "/api/backup/export",
                "/api/backup/import",
                "/api/extensions",
                "/api/extensions/install",
                "/api/extensions/preferences?source=1",
                "/img/page?url=x",
                "/img/cover?source=1&url=x",
            )
            for (path in protected) {
                val missing = get(server, path, token = null)
                assertEquals(401, missing.statusCode(), "缺少 token 应 401：$path")
                assertEquals("unauthorized", missing.jsonObject().text("code"), path)
                assertTrue(missing.jsonObject().text("message").isNotBlank(), path)
                assertTrue(
                    missing.header("WWW-Authenticate").startsWith("Bearer"),
                    "401 应带 WWW-Authenticate：$path",
                )

                val wrong = get(server, path, token = "wrong-token")
                assertEquals(401, wrong.statusCode(), "错误 token 应 401：$path")
                assertEquals("unauthorized", wrong.jsonObject().text("code"), path)
            }

            val preflight = send(server, "OPTIONS", "/api/library", token = null)
            assertEquals(204, preflight.statusCode())
            assertEquals("*", preflight.header("Access-Control-Allow-Origin"))
            assertTrue(preflight.header("Access-Control-Allow-Methods").contains("POST"))
            assertTrue(
                preflight.header("Access-Control-Allow-Methods").contains("DELETE"),
                "T53 DELETE /api/library/{key} 必须在 CORS 预检里放行",
            )
            assertTrue(
                preflight.header("Access-Control-Allow-Methods").contains("PUT"),
                "T55 PUT /api/reader/progress 必须在 CORS 预检里放行",
            )
            assertTrue(
                preflight.header("Access-Control-Allow-Methods").contains("PATCH"),
                "T57 PATCH /api/categories/{id} 必须在 CORS 预检里放行",
            )
            assertTrue(preflight.header("Access-Control-Allow-Headers").contains("Authorization", true))

            assertTrue(server.address.address.isLoopbackAddress, "只绑回环地址")
            assertEquals("127.0.0.1", server.address.address.hostAddress)
        }
    }

    @Test
    fun `sources are listed and POST library adds the manga exactly once`() {
        val fake = FakeSourceHost()
        withServer(fake) { server, _ ->
            val sources = get(server, "/api/sources")
            assertEquals(200, sources.statusCode())
            val sourceList = sources.jsonObject().array("sources")
            // The built-in local source is always listed after the extension sources.
            assertEquals(2, sourceList.size)
            val source = sourceList.first { it.jsonObject.text("id") == fake.sourceId }.jsonObject
            assertEquals(fake.sourceId, source.text("id"))
            assertEquals("测试源", source.text("name"))
            assertEquals("测试扩展", source.text("extension"))

            val empty = get(server, "/api/library").jsonObject()
            assertEquals(0, empty.int("total"))
            assertEquals(0, empty.int("unreadTotal"))
            assertEquals(0, empty.array("entries").size)

            val added = post(
                server,
                "/api/library",
                """{"sourceId":"${fake.sourceId}","url":"${fake.mangaUrl}"}""",
            )
            assertEquals(200, added.statusCode())
            val addedBody = added.jsonObject()
            assertEquals(true, addedBody.bool("added"))
            assertEquals(false, addedBody.bool("alreadyInLibrary"))
            val entry = addedBody["entry"]!!.jsonObject
            assertEquals(fake.mangaTitle, entry.text("title"))
            assertEquals(fake.mangaUrl, entry.text("url"))
            assertEquals(fake.sourceId, entry.text("sourceId"))
            assertEquals("${fake.sourceId}/${fake.mangaUrl}", entry.text("key"))
            assertEquals(true, entry.bool("inLibrary"))
            assertEquals("测试作者", entry.text("author"))
            assertEquals("ONGOING", entry.text("status"))
            assertEquals(JsonNull, entry["coverPath"], "没有封面时 coverPath 是显式 null")
            assertEquals(2, entry.int("chapterCount"))

            val again = post(
                server,
                "/api/library",
                """{"source":"${fake.sourceId}","url":"${fake.mangaUrl}"}""",
            )
            assertEquals(200, again.statusCode())
            assertEquals(false, again.jsonObject().bool("added"))
            assertEquals(true, again.jsonObject().bool("alreadyInLibrary"))

            val library = get(server, "/api/library").jsonObject()
            assertEquals(1, library.int("total"))
            assertEquals(2, library.int("unreadTotal"), "两章都未读")
            val listed = library.array("entries")[0].jsonObject
            assertEquals(fake.mangaTitle, listed.text("title"))
            assertEquals(2, listed.int("chapterCount"))

            // The detail endpoint answers shelf membership from the store, not from the source.
            val details = get(
                server,
                "/api/manga?source=${enc(fake.sourceId)}&url=${enc(fake.mangaUrl)}",
            ).jsonObject()
            assertEquals(true, details["manga"]!!.jsonObject.bool("inLibrary"))

            // T53: adding through an id that is not a source is a 404, not a source error.
            val unknownSource = post(server, "/api/library", """{"sourceId":"999999","url":"x"}""")
            assertEquals(404, unknownSource.statusCode())
            assertEquals("source_not_found", unknownSource.jsonObject().text("code"))
        }
    }

    @Test
    fun `manga details, reader pages and page images work end to end`() {
        val fake = FakeSourceHost()
        withServer(fake) { server, _ ->
            val details = get(
                server,
                "/api/manga?source=${enc(fake.sourceId)}&url=${enc(fake.mangaUrl)}",
            )
            assertEquals(200, details.statusCode())
            val detailsBody = details.jsonObject()
            assertEquals(fake.mangaTitle, detailsBody["manga"]!!.jsonObject.text("title"))
            val chapters = detailsBody.array("chapters")
            assertEquals(fake.chapterUrls.size, chapters.size)
            assertEquals(fake.chapterUrls[0], chapters[0].jsonObject.text("url"), "章节 URL 必须原样透传")
            assertEquals(fake.chapterNames[0], chapters[0].jsonObject.text("name"))
            assertEquals(fake.pageCount, chapters[0].jsonObject.int("pageCount"))

            val pages = get(
                server,
                "/api/reader/pages?source=${enc(fake.sourceId)}" +
                    "&manga=${enc(fake.mangaUrl)}&chapter=${enc(fake.chapterUrls[0])}",
            )
            assertEquals(200, pages.statusCode())
            val pageArray = pages.jsonObject().array("pages")
            assertEquals(fake.pageCount, pageArray.size)
            val pagePath = pageArray[0].jsonObject.text("url")
            assertTrue(pagePath.startsWith("/img/page?url="), "页 URL 指向 /img/page：$pagePath")

            // <img src> cannot send Authorization: the query token is the documented path.
            val image = get(server, "$pagePath&token=$TOKEN", token = null)
            assertEquals(200, image.statusCode())
            assertEquals("image/png", image.header("Content-Type"))
            assertTrue(isPng(image.body()))
            val etag = image.header("ETag")
            assertTrue(etag.matches(Regex("\"[0-9a-f]{32}\"")), "ETag 应是内容哈希：$etag")
            assertTrue(fake.imageCalls >= 1, "取图必须经过注入的宿主")

            val cached = get(
                server,
                "$pagePath&token=$TOKEN",
                token = null,
                headers = mapOf("If-None-Match" to etag),
            )
            assertEquals(304, cached.statusCode())
            assertEquals(0, cached.body().size)
            assertEquals(etag, cached.header("ETag"))
        }
    }

    @Test
    fun `cover and page image resolution follows the documented url rules`() {
        withServer { server, dataDir ->
            val cover = get(
                server,
                "/img/cover?source=424242&url=${enc("https://images.test.invalid/cover/1.webp")}",
            )
            assertEquals(200, cover.statusCode())
            assertEquals("image/png", cover.header("Content-Type"), "宿主给的 content-type 优先")
            assertTrue(isPng(cover.body()))

            val dataCover = get(
                server,
                "/img/cover?source=424242&url=${enc("data:image/png;base64,AAAA")}",
            )
            assertEquals(400, dataCover.statusCode())
            assertEquals("unsupported_cover_scheme", dataCover.jsonObject().text("code"))

            // A downloaded page lives under <dataDir>/downloads; the engine serves it locally.
            val inside = dataDir.resolve("downloads").resolve("m1").resolve("c1").resolve("0.png")
            Files.createDirectories(inside.parent)
            Files.write(inside, PNG_1X1)
            val local = get(server, "/img/page?url=${enc(inside.toUri().toString())}")
            assertEquals(200, local.statusCode())
            assertEquals("image/png", local.header("Content-Type"))
            assertTrue(isPng(local.body()))

            // Anything outside the engine data directory must not become a file-read oracle.
            val outside = tempDir.toPath().resolve("outside.png")
            Files.write(outside, PNG_1X1)
            val denied = get(server, "/img/page?url=${enc(outside.toUri().toString())}")
            assertEquals(403, denied.statusCode())
            assertEquals("file_outside_data_dir", denied.jsonObject().text("code"))

            // Offline chapter: a page that was never downloaded is an explicit marker, not a 500.
            val marker = "shiori-missing://page/2?chapter=" + enc("https://example.invalid/ch")
            val missing = get(server, "/img/page?url=${enc(marker)}")
            assertEquals(404, missing.statusCode())
            assertEquals("page_not_downloaded", missing.jsonObject().text("code"))
            assertTrue(missing.jsonObject().text("message").contains("2"))
        }
    }

    @Test
    fun `unknown endpoints, wrong methods and bad parameters keep the code plus message shape`() {
        withServer { server, _ ->
            val unknown = get(server, "/api/nope")
            assertEquals(404, unknown.statusCode())
            assertEquals("not_found", unknown.jsonObject().text("code"))
            assertTrue(unknown.jsonObject().text("message").contains("/api/nope"))

            val wrongMethod = send(server, "DELETE", "/api/library", TOKEN)
            assertEquals(405, wrongMethod.statusCode())
            assertEquals("method_not_allowed", wrongMethod.jsonObject().text("code"))
            assertTrue(wrongMethod.header("Allow").contains("POST"))

            val missingParam = get(server, "/api/manga")
            assertEquals(400, missingParam.statusCode())
            assertEquals("missing_parameter", missingParam.jsonObject().text("code"))
            assertTrue(missingParam.jsonObject().text("message").contains("source"))

            val badJson = post(server, "/api/library", "{ not json")
            assertEquals(400, badJson.statusCode())
            assertEquals("invalid_json", badJson.jsonObject().text("code"))

            val noIds = post(server, "/api/library", """{"url":"x"}""")
            assertEquals(400, noIds.statusCode())
            assertEquals("missing_parameter", noIds.jsonObject().text("code"))

            val badCover = get(server, "/img/cover?source=1")
            assertEquals(400, badCover.statusCode())
            assertEquals("missing_parameter", badCover.jsonObject().text("code"))
        }
    }

    @Test
    fun `an offline chapter without downloaded pages maps to 503 chapter_offline`() {
        val fake = FakeSourceHost()
        withServer(fake) { server, _ ->
            fake.offline = true
            val response = get(
                server,
                "/api/reader/pages?source=${enc(fake.sourceId)}" +
                    "&manga=${enc(fake.mangaUrl)}&chapter=${enc(fake.chapterUrls[0])}",
            )
            assertEquals(503, response.statusCode())
            assertEquals("chapter_offline", response.jsonObject().text("code"))
            assertTrue(response.jsonObject().text("message").isNotBlank())
        }
    }

    // --- T52: source-scoped resources ----------------------------------------------------

    @Test
    fun `source detail exposes the extension metadata behind the list`() {
        val fake = FakeSourceHost()
        withServer(fake) { server, _ ->
            val response = get(server, "/api/sources/${fake.sourceId}")
            assertEquals(200, response.statusCode())
            val body = response.jsonObject()
            assertEquals(fake.sourceId, body.text("id"))
            assertEquals("测试源", body.text("name"))
            assertEquals("测试源", body.text("displayName"))
            assertEquals("zh", body.text("lang"))
            assertEquals("测试扩展", body.text("extensionName"))
            assertEquals("test.extension", body.text("extensionPackage"))
            assertEquals("1.0.0", body.text("extensionVersion"))
            assertEquals(false, body.bool("isConfigurable"))

            val unknown = get(server, "/api/sources/999999")
            assertEquals(404, unknown.statusCode())
            assertEquals("source_not_found", unknown.jsonObject().text("code"))

            val missingAction = get(server, "/api/sources/${fake.sourceId}/no-such-resource")
            assertEquals(404, missingAction.statusCode())
            assertEquals("not_found", missingAction.jsonObject().text("code"))
        }
    }

    @Test
    fun `preferences endpoint maps a nested extension settings screen`() {
        withServer(ConfigurableFakeHost(FakeSourceHost())) { server, _ ->
            val response = get(server, "/api/sources/${FakeSourceHost.SOURCE_KEY}/preferences")
            assertEquals(200, response.statusCode())
            val body = response.jsonObject()
            assertEquals(true, body.bool("supported"))
            assertEquals(FakeSourceHost.SOURCE_KEY.toString(), body.text("sourceId"))
            val rows = body.array("preferences")
            assertEquals(2, rows.size)

            val serverUrl = rows[0].jsonObject
            assertEquals("serverUrl", serverUrl.text("key"))
            assertEquals("TEXT", serverUrl.text("type"))
            assertEquals("https://example.invalid", serverUrl.text("value"))

            val group = rows[1].jsonObject
            assertEquals("GROUP", group.text("type"))
            val child = group.array("children")[0].jsonObject
            assertEquals("BOOLEAN", child.text("type"))
            assertEquals("true", child.text("value"))
        }
    }

    @Test
    fun `browse endpoint serves popular pages and rejects a bad page number`() {        val fake = FakeSourceHost()
        withServer(fake) { server, _ ->
            val page = get(server, "/api/sources/${fake.sourceId}/browse?page=2")
            assertEquals(200, page.statusCode())
            val body = page.jsonObject()
            assertEquals(2, body.int("page"))
            assertEquals(false, body.bool("hasNextPage"))
            val mangas = body.array("mangas")
            assertEquals(1, mangas.size)
            assertEquals(fake.mangaTitle, mangas[0].jsonObject.text("title"))

            val zero = get(server, "/api/sources/${fake.sourceId}/browse?page=0")
            assertEquals(400, zero.statusCode())
            assertEquals("bad_parameter", zero.jsonObject().text("code"))

            val notNumber = get(server, "/api/sources/${fake.sourceId}/browse?page=two")
            assertEquals(400, notNumber.statusCode())
            assertEquals("bad_parameter", notNumber.jsonObject().text("code"))
        }
    }

    // --- T53: browse order, search, pagination, detail progress, reader, library delete ------

    @Test
    fun `browse serves popular and latest pages and defines the past-the-end page`() {
        withServer(PaginatedPageHost(FakeSourceHost())) { server, _ ->
            val source = FakeSourceHost.SOURCE_KEY
            val popular = get(server, "/api/sources/$source/browse")
            assertEquals(200, popular.statusCode())
            val popularBody = popular.jsonObject()
            assertEquals("popular", popularBody.text("order"), "缺省 order 必须是 popular（保住 T52 形状）")
            assertEquals(1, popularBody.int("page"))
            assertEquals(1, popularBody.int("pageSize"))
            assertEquals(false, popularBody.bool("truncated"))
            assertEquals("popular-1", popularBody.array("mangas")[0].jsonObject.text("title"))
            assertEquals(true, popularBody.bool("hasNextPage"))

            val latest = get(server, "/api/sources/$source/browse?order=latest&page=1")
            assertEquals(200, latest.statusCode())
            assertEquals("latest", latest.jsonObject().text("order"))
            assertEquals("latest-1", latest.jsonObject().array("mangas")[0].jsonObject.text("title"))

            // Documented spelling is lower case; accepting a different case is deliberate.
            val upper = get(server, "/api/sources/$source/browse?order=POPULAR")
            assertEquals(200, upper.statusCode())
            assertEquals("popular", upper.jsonObject().text("order"))

            val badOrder = get(server, "/api/sources/$source/browse?order=recent")
            assertEquals(400, badOrder.statusCode())
            assertEquals("bad_parameter", badOrder.jsonObject().text("code"))
            assertTrue(badOrder.jsonObject().text("message").contains("popular"))

            // Past the source's last page: 200, empty list, hasNextPage=false — never a 404/500.
            val pastEnd = get(server, "/api/sources/$source/browse?page=99")
            assertEquals(200, pastEnd.statusCode())
            val pastEndBody = pastEnd.jsonObject()
            assertEquals(99, pastEndBody.int("page"))
            assertEquals(0, pastEndBody.int("pageSize"))
            assertEquals(0, pastEndBody.array("mangas").size)
            assertEquals(false, pastEndBody.bool("hasNextPage"))

            val unknown = get(server, "/api/sources/999999/browse")
            assertEquals(404, unknown.statusCode())
            assertEquals("source_not_found", unknown.jsonObject().text("code"))
        }
    }

    @Test
    fun `search requires a keyword and pages hits with the same contract`() {
        withServer(PaginatedPageHost(FakeSourceHost())) { server, _ ->
            val source = FakeSourceHost.SOURCE_KEY
            val hit = get(server, "/api/sources/$source/search?q=${enc("漫画")}")
            assertEquals(200, hit.statusCode())
            val body = hit.jsonObject()
            assertEquals("漫画", body.text("query"), "响应要回显 q，客户端据此丢弃过期结果")
            assertEquals(1, body.int("page"))
            assertEquals(1, body.int("pageSize"))
            assertEquals("search-漫画", body.array("mangas")[0].jsonObject.text("title"))
            assertEquals(false, body.bool("hasNextPage"))

            val empty = get(server, "/api/sources/$source/search?q=none&page=2")
            assertEquals(200, empty.statusCode())
            assertEquals(0, empty.jsonObject().array("mangas").size)
            assertEquals(false, empty.jsonObject().bool("hasNextPage"))

            val missing = get(server, "/api/sources/$source/search?page=1")
            assertEquals(400, missing.statusCode())
            assertEquals("missing_parameter", missing.jsonObject().text("code"))
            assertTrue(missing.jsonObject().text("message").contains("q"))

            val blank = get(server, "/api/sources/$source/search?q=%20")
            assertEquals(400, blank.statusCode())
            assertEquals("missing_parameter", blank.jsonObject().text("code"))

            val badPage = get(server, "/api/sources/$source/search?q=x&page=0")
            assertEquals(400, badPage.statusCode())
            assertEquals("bad_parameter", badPage.jsonObject().text("code"))

            val unknown = get(server, "/api/sources/999999/search?q=x")
            assertEquals(404, unknown.statusCode())
            assertEquals("source_not_found", unknown.jsonObject().text("code"))
        }

        withServer(BrokenSearchHost(FakeSourceHost())) { server, _ ->
            val failed = get(server, "/api/sources/${FakeSourceHost.SOURCE_KEY}/search?q=x")
            assertEquals(502, failed.statusCode())
            assertEquals("catalogue_error", failed.jsonObject().text("code"))
            assertTrue(failed.jsonObject().text("message").contains("搜索失败（测试）"))
        }
    }

    @Test
    fun `a source page larger than the hard cap is truncated and flagged`() {
        withServer(OversizedPageHost(FakeSourceHost())) { server, _ ->
            val response = get(server, "/api/sources/${FakeSourceHost.SOURCE_KEY}/browse")
            assertEquals(200, response.statusCode())
            val body = response.jsonObject()
            assertEquals(EngineApi.MAX_PAGE_ITEMS, body.int("pageSize"))
            assertEquals(EngineApi.MAX_PAGE_ITEMS, body.array("mangas").size)
            assertEquals(true, body.bool("truncated"))
            assertEquals(true, body.bool("hasNextPage"))
        }
    }

    @Test
    fun `manga detail carries chapters and a reading progress summary`() {
        val fake = FakeSourceHost()
        withServer(fake) { server, _ ->
            val response = get(
                server,
                "/api/manga?source=${enc(fake.sourceId)}&url=${enc(fake.mangaUrl)}",
            )
            assertEquals(200, response.statusCode())
            val body = response.jsonObject()
            val progress = body["progress"]!!.jsonObject
            assertEquals(fake.chapterUrls.size, progress.int("totalChapters"))
            assertEquals(0, progress.int("readChapters"))
            assertEquals(JsonNull, progress["lastReadChapterUrl"])
            assertEquals(JsonNull, progress["lastReadChapterName"])
            assertEquals(JsonNull, body["lastReadChapterUrl"], "T44 字段继续保留")

            val unknownSource = get(
                server,
                "/api/manga?source=999999&url=${enc(fake.mangaUrl)}",
            )
            assertEquals(404, unknownSource.statusCode())
            assertEquals("source_not_found", unknownSource.jsonObject().text("code"))
        }

        // T53 boundary: a details failure is a 502 with the extension's message, never a fake 404.
        withServer(BrokenDetailsHost(FakeSourceHost())) { server, _ ->
            val failed = get(
                server,
                "/api/manga?source=${enc("424242")}&url=${enc("test://manga/missing")}",
            )
            assertEquals(502, failed.statusCode())
            assertEquals("catalogue_error", failed.jsonObject().text("code"))
            assertTrue(failed.jsonObject().text("message").contains("详情失败（测试）"))
        }
    }

    @Test
    fun `reader pages resolve the source from the shelf and name the missing resource`() {
        val fake = FakeSourceHost()
        withServer(fake) { server, _ ->
            // Not on the shelf and no source: the engine cannot infer the source, and says why.
            val unresolved = get(
                server,
                "/api/reader/pages?manga=${enc(fake.mangaUrl)}" +
                    "&chapter=${enc(fake.chapterUrls[0])}",
            )
            assertEquals(404, unresolved.statusCode())
            assertEquals("manga_not_found", unresolved.jsonObject().text("code"))

            val added = post(
                server,
                "/api/library",
                """{"sourceId":"${fake.sourceId}","url":"${fake.mangaUrl}"}""",
            )
            assertEquals(200, added.statusCode())

            // The documented ?manga=&chapter= shape now resolves source from the shelf entry.
            val resolved = get(
                server,
                "/api/reader/pages?manga=${enc(fake.mangaUrl)}" +
                    "&chapter=${enc(fake.chapterUrls[0])}",
            )
            assertEquals(200, resolved.statusCode())
            val body = resolved.jsonObject()
            assertEquals(fake.sourceId, body.text("sourceId"))
            assertEquals(fake.mangaUrl, body.text("manga"))
            assertEquals(fake.chapterUrls[0], body.text("chapter"))
            assertEquals(fake.pageCount, body.int("pageCount"))
            assertEquals(fake.pageCount, body.array("pages").size)
            assertTrue(body.array("pages")[0].jsonObject.text("url").startsWith("/img/page?url="))

            val unknownSource = get(
                server,
                "/api/reader/pages?source=999999&manga=${enc(fake.mangaUrl)}" +
                    "&chapter=${enc(fake.chapterUrls[0])}",
            )
            assertEquals(404, unknownSource.statusCode())
            assertEquals("source_not_found", unknownSource.jsonObject().text("code"))
        }

        // A chapter the source's own chapter directory does not contain: 404 chapter_not_found.
        val validating = ChapterValidatingHost(FakeSourceHost())
        withServer(validating) { server, _ ->
            val bogus = "test://manga/full-chain/chapter/does-not-exist"
            val response = get(
                server,
                "/api/reader/pages?source=${enc(validating.sourceId)}" +
                    "&manga=${enc(validating.mangaUrl)}&chapter=${enc(bogus)}",
            )
            assertEquals(404, response.statusCode())
            assertEquals("chapter_not_found", response.jsonObject().text("code"))
            assertTrue(response.jsonObject().text("message").contains(bogus))
        }
    }

    @Test
    fun `reading progress is written through the reader seam and read back by detail and pages`() {
        val fake = FakeSourceHost()
        withServer(fake) { server, _ ->
            val source = fake.sourceId
            val manga = fake.mangaUrl
            val chapter = fake.chapterUrls[0]
            val pageCount = fake.pageCount
            val detailsPath = "/api/manga?source=${enc(source)}&url=${enc(manga)}"
            val pagesPath =
                "/api/reader/pages?source=${enc(source)}&manga=${enc(manga)}&chapter=${enc(chapter)}"

            // The real flow decorates the manga/chapters through the detail page; before any write
            // the stored state is the honest zero (page 0, not read).
            assertEquals(200, get(server, detailsPath).statusCode())
            val before = get(server, pagesPath).jsonObject()["progress"]!!.jsonObject
            assertEquals(0, before.int("pageIndex"))
            assertEquals(false, before.bool("read"))

            val saved = put(
                server,
                "/api/reader/progress",
                """{"sourceId":"$source","mangaUrl":"$manga","chapterUrl":"$chapter",""" +
                    """"pageIndex":2,"pageCount":$pageCount}""",
            )
            assertEquals(200, saved.statusCode())
            val savedBody = saved.jsonObject()
            assertEquals(true, savedBody.bool("saved"), "保存后回读必须真的是这个页号")
            assertEquals(2, savedBody.int("lastPageRead"))
            assertEquals(false, savedBody.bool("chapterRead"), "不是最后一页时不能置已读")

            // `/api/manga` reads the same row: the detail page's marker comes from this write.
            val detail = get(server, detailsPath).jsonObject()
            val chapterNode = detail.array("chapters")[0].jsonObject
            assertEquals(2, chapterNode.int("lastPageRead"))
            assertEquals(false, chapterNode.bool("read"))
            assertEquals(0, detail["progress"]!!.jsonObject.int("readChapters"))

            // The last page marks the chapter read — the engine's own reader seam decides that,
            // the server only reports what the row says afterwards.
            val finished = put(
                server,
                "/api/reader/progress",
                """{"sourceId":"$source","mangaUrl":"$manga","chapterUrl":"$chapter",""" +
                    """"pageIndex":${pageCount - 1},"pageCount":$pageCount}""",
            )
            assertEquals(200, finished.statusCode())
            assertEquals(true, finished.jsonObject().bool("chapterRead"))
            val detailAfter = get(server, detailsPath).jsonObject()
            assertEquals(true, detailAfter.array("chapters")[0].jsonObject.bool("read"))
            assertEquals(1, detailAfter["progress"]!!.jsonObject.int("readChapters"))
            assertEquals(
                chapter,
                detailAfter["progress"]!!.jsonObject.text("lastReadChapterUrl"),
                "最近阅读章节来自同一条写入（history）",
            )

            // Reopening the chapter resumes where the write left it, read flag included.
            val reopened = get(server, pagesPath).jsonObject()["progress"]!!.jsonObject
            assertEquals(pageCount - 1, reopened.int("pageIndex"))
            assertEquals(true, reopened.bool("read"))

            // `manga`/`chapter` aliases + omitted source resolve from the shelf (T53 shape).
            assertEquals(
                200,
                post(server, "/api/library", """{"sourceId":"$source","url":"$manga"}""").statusCode(),
            )
            val viaShelf = put(
                server,
                "/api/reader/progress",
                """{"manga":"$manga","chapter":"$chapter","pageIndex":1,"pageCount":$pageCount}""",
            )
            assertEquals(200, viaShelf.statusCode())
            assertEquals(source, viaShelf.jsonObject().text("sourceId"))
            assertEquals(true, viaShelf.jsonObject().bool("saved"))

            // --- validation ------------------------------------------------------------------
            val negative = put(
                server,
                "/api/reader/progress",
                """{"sourceId":"$source","mangaUrl":"$manga","chapterUrl":"$chapter","pageIndex":-1,"pageCount":$pageCount}""",
            )
            assertEquals(400, negative.statusCode())
            assertEquals("bad_parameter", negative.jsonObject().text("code"))

            val pastEnd = put(
                server,
                "/api/reader/progress",
                """{"sourceId":"$source","mangaUrl":"$manga","chapterUrl":"$chapter","pageIndex":$pageCount,"pageCount":$pageCount}""",
            )
            assertEquals(400, pastEnd.statusCode())
            assertEquals("bad_parameter", pastEnd.jsonObject().text("code"))

            val missingManga = put(
                server,
                "/api/reader/progress",
                """{"sourceId":"$source","chapterUrl":"$chapter","pageIndex":0,"pageCount":1}""",
            )
            assertEquals(400, missingManga.statusCode())
            assertEquals("missing_parameter", missingManga.jsonObject().text("code"))

            val unknownSource = put(
                server,
                "/api/reader/progress",
                """{"sourceId":"999999","mangaUrl":"$manga","chapterUrl":"$chapter","pageIndex":0,"pageCount":1}""",
            )
            assertEquals(404, unknownSource.statusCode())
            assertEquals("source_not_found", unknownSource.jsonObject().text("code"))

            // No row (detail never decorated): the write is an honest no-op, not an invented save.
            val noRow = put(
                server,
                "/api/reader/progress",
                """{"sourceId":"$source","mangaUrl":"test://manga/never-decorated",""" +
                    """"chapterUrl":"test://manga/never-decorated/chapter/1","pageIndex":1,"pageCount":3}""",
            )
            assertEquals(200, noRow.statusCode())
            assertEquals(false, noRow.jsonObject().bool("saved"))
            assertEquals(false, noRow.jsonObject().bool("chapterRead"))
            assertEquals(JsonNull, noRow.jsonObject()["lastPageRead"])

            val invalidJson = put(server, "/api/reader/progress", "not-json")
            assertEquals(400, invalidJson.statusCode())
            assertEquals("invalid_json", invalidJson.jsonObject().text("code"))

            val wrongMethod = get(server, "/api/reader/progress")
            assertEquals(405, wrongMethod.statusCode())
            assertEquals("method_not_allowed", wrongMethod.jsonObject().text("code"))
            assertTrue(wrongMethod.header("Allow").contains("PUT"), "405 必须说明只接受 PUT")
        }
    }

    @Test
    fun `delete removes the shelf entry by its documented key`() {
        val fake = FakeSourceHost()
        withServer(fake) { server, _ ->
            val added = post(
                server,
                "/api/library",
                """{"sourceId":"${fake.sourceId}","url":"${fake.mangaUrl}"}""",
            )
            assertEquals(200, added.statusCode())

            // key = <sourceId>/<url>; encodeURIComponent-style encoding of the whole key.
            val key = "${fake.sourceId}/${fake.mangaUrl}"
            val deleted = delete(server, "/api/library/${enc(key)}")
            assertEquals(200, deleted.statusCode())
            val body = deleted.jsonObject()
            assertEquals(true, body.bool("removed"))
            assertEquals(key, body.text("key"))
            assertEquals(fake.mangaTitle, body["entry"]!!.jsonObject.text("title"))
            assertEquals(0, get(server, "/api/library").jsonObject().int("total"))

            val again = delete(server, "/api/library/${enc(key)}")
            assertEquals(404, again.statusCode())
            assertEquals("manga_not_found", again.jsonObject().text("code"))

            val malformed = delete(server, "/api/library/not-a-key")
            assertEquals(400, malformed.statusCode())
            assertEquals("bad_parameter", malformed.jsonObject().text("code"))

            // Removing is local (a missing/uninstalled source must not block shelf cleanup):
            // the shelf simply does not contain this key -> manga_not_found.
            val unknownSource = delete(server, "/api/library/999999/${enc(fake.mangaUrl)}")
            assertEquals(404, unknownSource.statusCode())
            assertEquals("manga_not_found", unknownSource.jsonObject().text("code"))
        }
    }

    @Test
    fun `filters endpoint maps the filter tree and degrades honestly when absent`() {
        val filtered = FilteredFakeHost(FakeSourceHost())
        withServer(filtered) { server, _ ->
            val response = get(server, "/api/sources/${FakeSourceHost.SOURCE_KEY}/filters")
            assertEquals(200, response.statusCode())
            val body = response.jsonObject()
            assertEquals(FakeSourceHost.SOURCE_KEY.toString(), body.text("sourceId"))
            val filters = body.array("filters")
            assertEquals(3, filters.size)
            assertEquals("HEADER", filters[0].jsonObject.text("type"))
            assertEquals("筛选", filters[0].jsonObject.text("name"))
            assertEquals("CHECKBOX", filters[1].jsonObject.text("type"))
            assertEquals(true, filters[1].jsonObject.bool("checked"))
            val group = filters[2].jsonObject
            assertEquals("GROUP", group.text("type"))
            assertEquals("TEXT", group.array("children")[0].jsonObject.text("type"))
        }

        // A host that does not implement filters (the interface default) still answers 200.
        withServer(FakeSourceHost()) { server, _ ->
            val response = get(server, "/api/sources/${FakeSourceHost.SOURCE_KEY}/filters")
            assertEquals(200, response.statusCode())
            assertEquals(0, response.jsonObject().array("filters").size)
        }
    }

    // --- fixture wiring -----------------------------------------------------------------

    private fun withServer(
        host: SourceHostApi = FakeSourceHost(),
        block: (EngineServer, Path) -> Unit,
    ) {
        val dataDir = tempDir.toPath().resolve("data")
        val engine = ShioriEngine.start(
            dataDir = dataDir,
            host = host,
            extensionsDir = tempDir.toPath().resolve("extensions"),
        )
        EngineServer.create(engine, TOKEN).also { it.start() }.use { server ->
            block(server, dataDir)
        }
    }

    private fun get(
        server: EngineServer,
        path: String,
        token: String? = TOKEN,
        headers: Map<String, String> = emptyMap(),
    ): HttpResponse<ByteArray> = send(server, "GET", path, token, body = null, headers = headers)

    private fun post(
        server: EngineServer,
        path: String,
        body: String,
        token: String? = TOKEN,
    ): HttpResponse<ByteArray> = send(server, "POST", path, token, body)

    private fun delete(
        server: EngineServer,
        path: String,
        token: String? = TOKEN,
    ): HttpResponse<ByteArray> = send(server, "DELETE", path, token)

    /** T55: `PUT` with a JSON body (the progress write). */
    private fun put(
        server: EngineServer,
        path: String,
        body: String,
        token: String? = TOKEN,
    ): HttpResponse<ByteArray> = send(server, "PUT", path, token, body)

    private fun send(
        server: EngineServer,
        method: String,
        path: String,
        token: String?,
        body: String? = null,
        headers: Map<String, String> = emptyMap(),
    ): HttpResponse<ByteArray> {
        val builder = HttpRequest.newBuilder(URI.create(server.baseUrl + path))
            .version(HttpClient.Version.HTTP_1_1)
            .timeout(Duration.ofSeconds(30))
        headers.forEach { (name, value) -> builder.header(name, value) }
        if (token != null) builder.header("Authorization", "Bearer $token")
        when {
            // The method is explicit: T55's `PUT /api/reader/progress` must not be sent as POST
            // (that would make the wrong-method/405 assertions meaningless).
            body != null -> builder
                .header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofString(body))

            method == "GET" -> builder.GET()
            else -> builder.method(method, HttpRequest.BodyPublishers.noBody())
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray())
    }

    private fun HttpResponse<ByteArray>.header(name: String): String =
        headers().firstValue(name).orElse("")

    private fun HttpResponse<ByteArray>.jsonObject(): JsonObject =
        Json.parseToJsonElement(String(body(), UTF_8)).jsonObject

    private fun JsonObject.text(key: String): String = this[key]!!.jsonPrimitive.content

    private fun JsonObject.int(key: String): Int = this[key]!!.jsonPrimitive.int

    private fun JsonObject.bool(key: String): Boolean = this[key]!!.jsonPrimitive.boolean

    private fun JsonObject.array(key: String): JsonArray = this[key]!!.jsonArray

    private fun enc(value: String): String = URLEncoder.encode(value, UTF_8)

    private fun isPng(bytes: ByteArray): Boolean {
        val signature = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        if (bytes.size < signature.size) return false
        return signature.indices.all { bytes[it] == signature[it] }
    }

    private companion object {
        const val TOKEN = "test-token-0123456789"

        /** 1x1 transparent PNG: real bytes, so the `image/png` assertions test the pipeline. */
        val PNG_1X1: ByteArray = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==",
        )
    }
}

/**
 * T52: [FakeSourceHost] plus a real extension-settings screen, so the wire mapping of
 * TEXT/BOOLEAN/GROUP rows (and nested children) is exercised without a child JVM.
 */
private class ConfigurableFakeHost(
    private val delegate: FakeSourceHost,
) : SourceHostApi by delegate {

    override suspend fun extensionPreferences(sourceId: String): ExtensionPreferenceScreenDto =
        ExtensionPreferenceScreenDto(
            sourceId = sourceId,
            sourceName = "测试源",
            supported = true,
            preferences = listOf(
                ExtensionPreferenceDto(
                    key = "serverUrl",
                    type = ExtensionPreferenceType.TEXT,
                    title = "服务器地址",
                    summary = "Komga 服务器 URL",
                    value = "https://example.invalid",
                ),
                ExtensionPreferenceDto(
                    key = null,
                    type = ExtensionPreferenceType.GROUP,
                    title = "高级",
                    children = listOf(
                        ExtensionPreferenceDto(
                            key = "useTls",
                            type = ExtensionPreferenceType.BOOLEAN,
                            title = "使用 TLS",
                            value = "true",
                        ),
                    ),
                ),
            ),
        )
}

/** T52: [FakeSourceHost] plus a small filter tree (HEADER / CHECKBOX / GROUP→TEXT). */
private class FilteredFakeHost(
    private val delegate: FakeSourceHost,
) : SourceHostApi by delegate {

    override suspend fun filters(sourceId: String): FilterListDto = FilterListDto(
        filters = listOf(
            HeaderFilterDto(name = "筛选"),
            CheckBoxFilterDto(name = "只看已完结", checked = true),
            GroupFilterDto(
                name = "类型",
                children = listOf(TextFilterDto(name = "标签", value = "")),
            ),
        ),
    )
}

// --- T53 hosts ---------------------------------------------------------------------------

/** One deterministic catalogue row; unique URL per slug so paging assertions are unambiguous. */
private fun pageManga(sourceId: String, slug: String): MangaDto = MangaDto(
    id = slug.hashCode(),
    sourceId = sourceId,
    url = "test://manga/$slug",
    title = slug,
    artist = null,
    author = "测试作者",
    description = null,
    genre = emptyList(),
    status = "ONGOING",
    thumbnailUrl = null,
    initialized = true,
    updateStrategy = "ALWAYS_UPDATE",
)

/**
 * T53: [FakeSourceHost] with real paging. `popular` has two pages, `latest` and `search` one;
 * a page past the last one is empty (the documented "past the end" answer).
 */
private class PaginatedPageHost(
    private val delegate: FakeSourceHost,
) : SourceHostApi by delegate {

    override suspend fun popular(sourceId: String, page: Int): MangaPageDto = MangaPageDto(
        mangas = if (page <= 2) listOf(pageManga(sourceId, "popular-$page")) else emptyList(),
        hasNextPage = page < 2,
    )

    override suspend fun latest(sourceId: String, page: Int): MangaPageDto = MangaPageDto(
        mangas = if (page == 1) listOf(pageManga(sourceId, "latest-$page")) else emptyList(),
        hasNextPage = false,
    )

    override suspend fun search(
        sourceId: String,
        query: String,
        filters: Any?,
        page: Int,
    ): MangaPageDto = MangaPageDto(
        mangas = if (page == 1 && query == "漫画") {
            listOf(pageManga(sourceId, "search-$query"))
        } else {
            emptyList()
        },
        hasNextPage = false,
    )
}

/** T53: a source that violates the page contract with more rows than the engine's hard cap. */
private class OversizedPageHost(
    private val delegate: FakeSourceHost,
) : SourceHostApi by delegate {

    override suspend fun popular(sourceId: String, page: Int): MangaPageDto = MangaPageDto(
        mangas = (1..(EngineApi.MAX_PAGE_ITEMS + 50)).map { pageManga(sourceId, "bulk-$it") },
        hasNextPage = true,
    )
}

/** T53: search fails at the host, so the endpoint must surface 502 `catalogue_error`. */
private class BrokenSearchHost(
    private val delegate: FakeSourceHost,
) : SourceHostApi by delegate {

    override suspend fun search(
        sourceId: String,
        query: String,
        filters: Any?,
        page: Int,
    ): MangaPageDto = throw SourceHostException("搜索失败（测试）")
}

/**
 * T53: details fail at the host. Used to pin the not-found boundary: the engine cannot tell
 * "source has no such manga" from a network/configuration failure, so this must stay a 502 with
 * the extension's message — never a fabricated 404 `manga_not_found`.
 */
private class BrokenDetailsHost(
    private val delegate: FakeSourceHost,
) : SourceHostApi by delegate {

    override suspend fun mangaDetails(sourceId: String, url: String): MangaDto =
        throw SourceHostException("详情失败（测试）：$url")
}

/**
 * T53: page lists fail for chapters outside the host's own chapter directory, while the directory
 * (details/chapterList) keeps working — the shape that lets `/api/reader/pages` distinguish
 * "chapter does not exist" from "chapter exists but cannot be loaded".
 */
private class ChapterValidatingHost(
    private val delegate: FakeSourceHost,
) : SourceHostApi by delegate {

    val sourceId: String get() = delegate.sourceId
    val mangaUrl: String get() = delegate.mangaUrl

    override suspend fun pageList(sourceId: String, chapterUrl: String): List<PageDto> {
        if (chapterUrl !in delegate.chapterUrls) {
            throw SourceHostException("未知章节：$chapterUrl（测试）")
        }
        return delegate.pageList(sourceId, chapterUrl)
    }
}
