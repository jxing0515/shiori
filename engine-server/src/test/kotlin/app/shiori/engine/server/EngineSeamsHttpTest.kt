package app.shiori.engine.server

import app.shiori.desktop.ShioriEngine
import app.shiori.desktop.e2e.FakeSourceHost
import app.shiori.sourcehost.api.ExtensionInstallCode
import app.shiori.sourcehost.api.ExtensionInstallResultDto
import app.shiori.sourcehost.api.ExtensionPreferenceDto
import app.shiori.sourcehost.api.ExtensionPreferenceScreenDto
import app.shiori.sourcehost.api.ExtensionPreferenceType
import app.shiori.sourcehost.api.ExtensionPreferenceUpdateCode
import app.shiori.sourcehost.api.ExtensionPreferenceUpdateDto
import app.shiori.sourcehost.api.ExtensionUninstallCode
import app.shiori.sourcehost.api.ExtensionUninstallResultDto
import app.shiori.sourcehost.api.InstalledExtensionDto
import app.shiori.sourcehost.api.SourceHostApi
import app.shiori.sourcehost.api.SourceHostException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path
import java.time.Duration
import java.util.zip.GZIPOutputStream

/**
 * T57 — the management seams' HTTP contract (history, updates, categories, sort tags, statistics,
 * settings, storage usage, backup, extensions).
 *
 * Everything runs offline: `FixtureSourceHost` (the `--host fixture` host: 3 mangas, 2 chapters
 * each) or `FakeSourceHost` (the `:engine-core` test fixture, extension metadata), a temporary
 * data directory, and the JDK's own [HttpClient]. No child JVM, no network.
 *
 * Every endpoint gets a normal path and at least one error path; the local lists also get a
 * pagination case (past-the-end = 200 + empty + `hasNextPage=false`) and the write endpoints a
 * read-back assertion. The last test reopens the engine on the same data directory and proves the
 * writes survived a restart (settings / category / shelf / sort tag, plus the persisted update
 * schedule).
 */
class EngineSeamsHttpTest {

    @TempDir
    lateinit var tempDir: File

    private val client: HttpClient = HttpClient.newBuilder()
        .version(HttpClient.Version.HTTP_1_1)
        .connectTimeout(Duration.ofSeconds(10))
        .build()

    // --- history ---------------------------------------------------------------------------

    @Test
    fun `history is written by the reader, paginated and deletable`() {
        withServer(FixtureSourceHost()) { server, _ ->
            assertEquals(0, get(server, "/api/history").jsonObject().int("total"))

            // Two mangas read once each: the reader write (PUT progress) creates the rows; the
            // detail endpoint is what decorates the manga/chapter rows the reader writes against.
            readChapter(server, "fixture://manga/1", pageIndex = 1)
            readChapter(server, "fixture://manga/2", pageIndex = 3)

            val history = get(server, "/api/history")
            assertEquals(200, history.statusCode())
            val body = history.jsonObject()
            assertEquals(2, body.int("total"))
            assertEquals(2, body.int("pageSize"))
            assertEquals(1, body.int("page"))
            assertEquals(false, body.bool("hasNextPage"))
            // Order is "newest first", but two writes can share a millisecond; find by URL.
            val first = body.array("entries")
                .map { it.jsonObject }
                .first { it.text("mangaUrl") == "fixture://manga/1" }
            assertEquals("1", first.text("sourceId"))
            assertTrue(first.text("title").startsWith("示例漫画"), first.text("title"))
            assertTrue(first.text("chapterName").contains("第 1 话"), first.text("chapterName"))
            assertEquals(1, first.int("lastPageRead"))
            assertEquals(false, first.bool("read"))
            assertTrue(first.long("id") > 0)
            assertEquals(
                "/img/cover?source=1&url=" + enc("https://fixture.invalid/cover/1.png"),
                first.text("coverPath"),
            )

            // Local pagination is random access: pageSize is a real slice size, T53 vocabulary.
            val pageTwo = get(server, "/api/history?page=2&pageSize=1").jsonObject()
            assertEquals(1, pageTwo.int("pageSize"))
            assertEquals(2, pageTwo.int("total"))
            assertEquals(false, pageTwo.bool("hasNextPage"))
            val pageOne = get(server, "/api/history?page=1&pageSize=1").jsonObject()
            assertEquals(true, pageOne.bool("hasNextPage"))
            val pastEnd = get(server, "/api/history?page=99").jsonObject()
            assertEquals(0, pastEnd.int("pageSize"))
            assertEquals(0, pastEnd.array("entries").size)
            assertEquals(false, pastEnd.bool("hasNextPage"))

            // Delete one row, then the whole list; both answer read-back counts.
            val id = first.long("id")
            val deleted = delete(server, "/api/history/$id")
            assertEquals(200, deleted.statusCode())
            assertEquals(true, deleted.jsonObject().bool("deleted"))
            assertEquals(id, deleted.jsonObject().long("id"))
            assertEquals(1, deleted.jsonObject().int("remaining"))

            val unknown = delete(server, "/api/history/999999")
            assertEquals(404, unknown.statusCode())
            assertEquals("history_not_found", unknown.jsonObject().text("code"))

            val malformed = delete(server, "/api/history/not-an-id")
            assertEquals(400, malformed.statusCode())
            assertEquals("bad_parameter", malformed.jsonObject().text("code"))

            val cleared = delete(server, "/api/history")
            assertEquals(200, cleared.statusCode())
            assertEquals(true, cleared.jsonObject().bool("cleared"))
            assertEquals(1, cleared.jsonObject().int("removed"))
            assertEquals(0, cleared.jsonObject().int("remaining"))
            assertEquals(0, get(server, "/api/history").jsonObject().int("total"))

            // T53 pagination contract: page < 1 or non-integer is a 400.
            assertEquals(400, get(server, "/api/history?page=0").statusCode())
            assertEquals(400, get(server, "/api/history?page=x").statusCode())
            val badPageSize = get(server, "/api/history?pageSize=0")
            assertEquals(400, badPageSize.statusCode())
            assertEquals("bad_parameter", badPageSize.jsonObject().text("code"))
            assertEquals(400, get(server, "/api/history?pageSize=201").statusCode())
            val wrongMethod = post(server, "/api/history", "{}")
            assertEquals(405, wrongMethod.statusCode())
            assertTrue(wrongMethod.header("Allow").contains("DELETE"))
        }
    }

    // --- updates ---------------------------------------------------------------------------

    @Test
    fun `updates list the shelf and the manual check reports an outcome`() {
        withServer(FixtureSourceHost()) { server, _ ->
            assertEquals(0, get(server, "/api/updates").jsonObject().int("total"))

            assertEquals(200, addToLibrary(server, "fixture://manga/1").statusCode())

            val updates = get(server, "/api/updates").jsonObject()
            assertEquals(1, updates.int("total"))
            val entry = updates.array("entries")[0].jsonObject
            assertEquals("示例漫画 一", entry.text("title"))
            assertEquals("1", entry.text("sourceId"))
            assertEquals(2, entry.int("chapterCount"))
            assertEquals(2, entry.int("unreadCount"))
            assertTrue(entry.long("latestUpload") > 0)
            assertTrue(entry.text("coverPath").startsWith("/img/cover?"))

            val check = post(server, "/api/updates/check", "{}")
            assertEquals(200, check.statusCode())
            val outcome = check.jsonObject()
            assertEquals(1, outcome.int("mangaChecked"))
            assertEquals(0, outcome.int("failed"))
            assertEquals(false, outcome.bool("hasFailures"))
            assertTrue(outcome.long("durationMillis") >= 0)

            // After the check both dependent lists are already refreshed (empty = no failures).
            val errors = get(server, "/api/updates/errors").jsonObject()
            assertEquals(0, errors.int("total"))
            assertEquals(0, errors.array("errors").size)

            // Errors: bad pagination, wrong method, wrong resource shape.
            assertEquals(400, get(server, "/api/updates?page=0").statusCode())
            assertEquals(400, get(server, "/api/updates?pageSize=abc").statusCode())
            assertEquals(400, get(server, "/api/updates/errors?page=0").statusCode())
            assertEquals(405, post(server, "/api/updates", "{}").statusCode())
            val wrongErrorsMethod = post(server, "/api/updates/errors", "{}")
            assertEquals(405, wrongErrorsMethod.statusCode())
            assertTrue(wrongErrorsMethod.header("Allow").contains("DELETE"))
            val wrongMethod = get(server, "/api/updates/check")
            assertEquals(405, wrongMethod.statusCode())
            assertTrue(wrongMethod.header("Allow").contains("POST"))
            val unknownError = delete(server, "/api/updates/errors/424242")
            assertEquals(404, unknownError.statusCode())
            assertEquals("update_error_not_found", unknownError.jsonObject().text("code"))
        }
    }

    /**
     * The failure list is real data: a check that cannot reach the source writes
     * `library_update_error` rows (T26), and the endpoint reads them back after a restart.
     */
    @Test
    fun `update failures are persisted by a failing check and can be dismissed`() {
        val dataDir = tempDir.toPath().resolve("data")
        startServer(dataDir, FixtureSourceHost()) { server ->
            assertEquals(200, addToLibrary(server, "fixture://manga/1").statusCode())
        }
        startServer(dataDir, FailingUpdatesHost(FixtureSourceHost())) { server ->
            val check = post(server, "/api/updates/check", "{}")
            assertEquals(200, check.statusCode())
            assertEquals(1, check.jsonObject().int("mangaChecked"))
            assertEquals(1, check.jsonObject().int("failed"))
            assertEquals(true, check.jsonObject().bool("hasFailures"))
            assertTrue(check.jsonObject().array("failureSummaries").isNotEmpty())

            val errors = get(server, "/api/updates/errors").jsonObject()
            assertEquals(1, errors.int("total"))
            val row = errors.array("errors")[0].jsonObject
            assertEquals("NETWORK", row.text("reason"), "connection refused 应归为网络错误")
            assertTrue(row.text("message").contains("网络错误"), row.text("message"))
            assertTrue(row.text("detail").contains("connection refused"), row.text("detail"))
            assertEquals("示例漫画 一", row.text("mangaTitle"))
            assertTrue(row.long("errorId") > 0)
            assertTrue(row.long("lastUpdate") > 0)

            val errorId = row.long("errorId")
            val deleted = delete(server, "/api/updates/errors/$errorId")
            assertEquals(200, deleted.statusCode())
            assertEquals(true, deleted.jsonObject().bool("deleted"))
            assertEquals(0, deleted.jsonObject().int("remaining"))
            assertEquals(0, get(server, "/api/updates/errors").jsonObject().int("total"))

            // The bulk dismiss is idempotent (no rows left -> 200 with removed=0).
            val cleared = delete(server, "/api/updates/errors")
            assertEquals(200, cleared.statusCode())
            assertEquals(0, cleared.jsonObject().int("removed"))
        }
    }

    // --- categories ------------------------------------------------------------------------

    @Test
    fun `categories support full CRUD and shelf membership`() {
        withServer(FixtureSourceHost()) { server, _ ->
            val initial = get(server, "/api/categories").jsonObject()
            assertEquals(1, initial.int("total"), "新建数据库只有默认分类")
            val default = initial.array("categories")[0].jsonObject
            assertEquals(0, default.long("id"))
            assertEquals(true, default.bool("isSystem"))
            assertEquals("默认分类", default.text("name"))

            // Create -> read back -> duplicate is a 409 (the store's own rule).
            val created = post(server, "/api/categories", """{"name":"在看"}""")
            assertEquals(200, created.statusCode())
            assertEquals(true, created.jsonObject().bool("created"))
            val category = created.jsonObject()["category"]!!.jsonObject
            val categoryId = category.long("id")
            assertEquals("在看", category.text("name"))
            assertEquals(0, category.int("mangaCount"))

            val duplicate = post(server, "/api/categories", """{"name":"在看"}""")
            assertEquals(409, duplicate.statusCode())
            assertEquals("category_duplicate_name", duplicate.jsonObject().text("code"))

            val blank = post(server, "/api/categories", """{"name":"   "}""")
            assertEquals(400, blank.statusCode())
            assertEquals("bad_parameter", blank.jsonObject().text("code"))

            val badJson = post(server, "/api/categories", "{ not json")
            assertEquals(400, badJson.statusCode())
            assertEquals("invalid_json", badJson.jsonObject().text("code"))

            // Rename: 200, unknown id 404, the system category 400.
            val renamed = patch(server, "/api/categories/$categoryId", """{"name":"补番"}""")
            assertEquals(200, renamed.statusCode())
            assertEquals("补番", renamed.jsonObject()["category"]!!.jsonObject.text("name"))
            val renameUnknown = patch(server, "/api/categories/424242", """{"name":"x"}""")
            assertEquals(404, renameUnknown.statusCode())
            assertEquals("category_not_found", renameUnknown.jsonObject().text("code"))
            val renameSystem = patch(server, "/api/categories/0", """{"name":"x"}""")
            assertEquals(400, renameSystem.statusCode())
            assertEquals("bad_parameter", renameSystem.jsonObject().text("code"))

            // Membership: the key is <sourceId>/<url>; the manga must be on the shelf first.
            val key = "1/fixture://manga/1"
            val missingShelf = get(server, "/api/library/${enc(key)}/categories")
            assertEquals(404, missingShelf.statusCode())
            assertEquals("manga_not_found", missingShelf.jsonObject().text("code"))
            assertEquals(200, addToLibrary(server, "fixture://manga/1").statusCode())

            val before = get(server, "/api/library/${enc(key)}/categories")
            assertEquals(200, before.statusCode())
            assertEquals(0, before.jsonObject().array("categoryIds").size)

            val added = post(
                server,
                "/api/library/${enc(key)}/categories",
                """{"categoryIds":[$categoryId],"mode":"add"}""",
            )
            assertEquals(200, added.statusCode())
            assertEquals("add", added.jsonObject().text("mode"))
            assertEquals(1, added.jsonObject().array("categoryIds").size)
            assertEquals(1, get(server, "/api/categories").jsonObject()
                .array("categories")
                .first { it.jsonObject.long("id") == categoryId }
                .jsonObject
                .int("mangaCount"))

            val replaced = post(
                server,
                "/api/library/${enc(key)}/categories",
                """{"categoryIds":[],"mode":"replace"}""",
            )
            assertEquals(200, replaced.statusCode())
            assertEquals(0, replaced.jsonObject().array("categoryIds").size)

            val unknownCategory = post(
                server,
                "/api/library/${enc(key)}/categories",
                """{"categoryIds":[424242],"mode":"replace"}""",
            )
            assertEquals(404, unknownCategory.statusCode())
            assertEquals("category_not_found", unknownCategory.jsonObject().text("code"))

            val badMode = post(
                server,
                "/api/library/${enc(key)}/categories",
                """{"categoryIds":[],"mode":"toggle"}""",
            )
            assertEquals(400, badMode.statusCode())
            assertEquals("bad_parameter", badMode.jsonObject().text("code"))

            val malformedKey = get(server, "/api/library/no-slash/categories")
            assertEquals(400, malformedKey.statusCode())
            assertEquals("bad_parameter", malformedKey.jsonObject().text("code"))

            // Delete: unknown 404, system 400, the created one 200.
            val deleteUnknown = delete(server, "/api/categories/424242")
            assertEquals(404, deleteUnknown.statusCode())
            val deleteSystem = delete(server, "/api/categories/0")
            assertEquals(400, deleteSystem.statusCode())
            val deleted = delete(server, "/api/categories/$categoryId")
            assertEquals(200, deleted.statusCode())
            assertEquals(true, deleted.jsonObject().bool("deleted"))
            assertEquals(false, deleted.jsonObject().bool("deleteManga"))
            assertEquals(1, get(server, "/api/categories").jsonObject().int("total"))
            assertEquals(405, delete(server, "/api/categories").statusCode())
        }
    }

    // --- sort tags -------------------------------------------------------------------------

    @Test
    fun `sort tags can be created reordered and deleted`() {
        withServer(FixtureSourceHost()) { server, _ ->
            assertEquals(0, get(server, "/api/sort-tags").jsonObject().int("total"))

            assertEquals(200, post(server, "/api/sort-tags", """{"name":"在看"}""").statusCode())
            val second = post(server, "/api/sort-tags", """{"name":"收藏"}""")
            assertEquals(200, second.statusCode())
            assertEquals(1, second.jsonObject()["tag"]!!.jsonObject.int("index"))

            val listed = get(server, "/api/sort-tags").jsonObject()
            assertEquals(2, listed.int("total"))
            assertEquals("在看", listed.array("tags")[0].jsonObject.text("name"))

            val moved = patch(server, "/api/sort-tags/${enc("收藏")}", """{"up":true}""")
            assertEquals(200, moved.statusCode())
            assertEquals(true, moved.jsonObject().bool("moved"))
            assertEquals("收藏", moved.jsonObject().array("tags")[0].jsonObject.text("name"))
            assertEquals(0, moved.jsonObject().array("tags")[0].jsonObject.int("index"))

            val duplicate = post(server, "/api/sort-tags", """{"name":"收藏"}""")
            assertEquals(409, duplicate.statusCode())
            assertEquals("sort_tag_duplicate_name", duplicate.jsonObject().text("code"))

            val blank = post(server, "/api/sort-tags", """{"name":" "}""")
            assertEquals(400, blank.statusCode())
            assertEquals("bad_parameter", blank.jsonObject().text("code"))

            val unknownMove = patch(server, "/api/sort-tags/${enc("没有")}", """{"up":true}""")
            assertEquals(404, unknownMove.statusCode())
            assertEquals("sort_tag_not_found", unknownMove.jsonObject().text("code"))

            val deleted = delete(server, "/api/sort-tags/${enc("在看")}")
            assertEquals(200, deleted.statusCode())
            assertEquals("在看", deleted.jsonObject().text("name"))
            assertEquals(1, get(server, "/api/sort-tags").jsonObject().int("total"))

            val deleteUnknown = delete(server, "/api/sort-tags/${enc("没有")}")
            assertEquals(404, deleteUnknown.statusCode())
            assertEquals(405, put(server, "/api/sort-tags", "{}").statusCode())
            assertEquals(405, put(server, "/api/sort-tags/${enc("收藏")}", "{}").statusCode())
        }
    }

    // --- statistics ------------------------------------------------------------------------

    @Test
    fun `statistics summarise the shelf without recounting`() {
        withServer(FixtureSourceHost()) { server, _ ->
            val empty = get(server, "/api/statistics").jsonObject()
            assertEquals(0, empty.int("libraryMangaCount"))
            assertEquals(true, empty.bool("isEmpty"))

            assertEquals(200, addToLibrary(server, "fixture://manga/1").statusCode())

            val stats = get(server, "/api/statistics").jsonObject()
            assertEquals(1, stats.int("libraryMangaCount"))
            assertEquals(2, stats.int("chapterCount"))
            assertEquals(0, stats.int("readChapterCount"))
            assertEquals(2, stats.int("unreadChapterCount"))
            assertEquals(0, stats.int("bookmarkedChapterCount"))
            assertEquals(false, stats.bool("isEmpty"))
            val bySource = stats.array("bySource")[0].jsonObject
            assertEquals("1", bySource.text("sourceId"))
            assertEquals("示例源（离线夹具）", bySource.text("sourceName"), "源名由引擎用宿主清单补全")
            assertEquals(1, bySource.int("mangaCount"))
            // An uncategorised shelf entry has **no** mangas_categories row (upstream models the
            // default category that way), so the category breakdown is empty until a real
            // membership exists — assert exactly that, then create one and re-read.
            assertEquals(0, stats.array("byCategory").size)

            val category = post(server, "/api/categories", """{"name":"统计分类"}""")
            assertEquals(200, category.statusCode())
            val categoryId = category.jsonObject()["category"]!!.jsonObject.long("id")
            val key = "1/fixture://manga/1"
            assertEquals(
                200,
                post(
                    server,
                    "/api/library/${enc(key)}/categories",
                    """{"categoryIds":[$categoryId],"mode":"replace"}""",
                ).statusCode(),
            )
            val withCategory = get(server, "/api/statistics").jsonObject()
            val byCategory = withCategory.array("byCategory")[0].jsonObject
            assertEquals(categoryId, byCategory.long("categoryId"))
            assertEquals("统计分类", byCategory.text("categoryName"))
            assertEquals(1, byCategory.int("mangaCount"))

            val wrongMethod = post(server, "/api/statistics", "{}")
            assertEquals(405, wrongMethod.statusCode())
            assertTrue(wrongMethod.header("Allow").contains("GET"))
        }
    }

    // --- settings --------------------------------------------------------------------------

    @Test
    fun `settings are read, partially updated and validated`() {
        withServer(FixtureSourceHost()) { server, _ ->
            val initial = get(server, "/api/settings")
            assertEquals(200, initial.statusCode())
            val envelope = initial.jsonObject()
            val defaults = envelope["settings"]!!.jsonObject
            assertEquals("system", defaults.text("themeMode"))
            // T79: upstream's default reading mode is right-to-left (manga), and 页面布局 starts
            // at 单页 so an upgrade does not silently turn every chapter into a spread.
            assertEquals("rtl", defaults.text("readerMode"))
            assertEquals("single", defaults.text("readerPageLayout"))
            assertEquals(false, defaults.bool("readerDualPageSplit"))
            assertEquals("fit_screen", defaults.text("readerImageScale"))
            // T81: upstream defaults — black reader canvas, page number shown.
            assertEquals("black", defaults.text("readerTheme"))
            assertEquals(true, defaults.bool("readerShowPageNumber"))
            assertEquals(false, defaults.bool("readerCropBorders"))
            assertEquals(false, defaults.bool("readerGrayscale"))
            assertEquals(false, defaults.bool("readerInvertedColors"))
            assertEquals(false, defaults.bool("readerColorFilter"))
            assertEquals(0L, defaults.long("readerColorFilterValue"))
            assertEquals("default", defaults.text("readerColorFilterMode"))
            assertEquals("fit", defaults.text("readerWebtoonScale"))
            assertEquals("COMPACT_GRID", defaults.text("libraryDisplayMode"))
            assertEquals("ALPHABETICAL", defaults["librarySort"]!!.jsonObject.text("type"))
            assertEquals(0, defaults.int("libraryColumns"))
            assertEquals(3, defaults.int("downloadConcurrency"))
            val options = envelope["options"]!!.jsonObject
            assertEquals(0, options.int("libraryColumnsMin"))
            assertEquals(10, options.int("libraryColumnsMax"))
            assertTrue(options.array("scheduledUpdateIntervalHours").isNotEmpty())
            assertEquals(false, envelope["scheduledUpdate"]!!.jsonObject.bool("enabled"))
            assertEquals(24, envelope["scheduledUpdate"]!!.jsonObject.int("intervalHours"))

            val updated = put(
                server,
                "/api/settings",
                """{"themeMode":"dark","libraryColumns":5,"readerMode":"continuous_vertical",""" +
                    """"readerPageLayout":"double","readerDualPageSplit":true,""" +
                    """"readerImageScale":"fit_width","readerTheme":"white",""" +
                    """"readerShowPageNumber":false,"readerCropBorders":true,""" +
                    """"readerGrayscale":true,"readerInvertedColors":true,""" +
                    """"readerColorFilter":true,"readerColorFilterValue":4281554199,""" +
                    """"readerColorFilterMode":"multiply","readerWebtoonScale":"4_3",""" +
                    """"librarySort":{"type":"LAST_MANGA_UPDATE","ascending":false},""" +
                    """"scheduledUpdate":{"enabled":true,"intervalHours":12}}""",
            )
            assertEquals(200, updated.statusCode())
            val written = updated.jsonObject()["settings"]!!.jsonObject
            assertEquals("dark", written.text("themeMode"))
            assertEquals(5, written.int("libraryColumns"))
            assertEquals("continuous_vertical", written.text("readerMode"))
            assertEquals("double", written.text("readerPageLayout"))
            assertEquals(true, written.bool("readerDualPageSplit"))
            assertEquals("fit_width", written.text("readerImageScale"))
            assertEquals("white", written.text("readerTheme"))
            assertEquals(false, written.bool("readerShowPageNumber"))
            assertEquals(true, written.bool("readerCropBorders"))
            assertEquals(true, written.bool("readerGrayscale"))
            assertEquals(true, written.bool("readerInvertedColors"))
            assertEquals(true, written.bool("readerColorFilter"))
            assertEquals(4281554199L, written.long("readerColorFilterValue"))
            assertEquals("multiply", written.text("readerColorFilterMode"))
            assertEquals("4_3", written.text("readerWebtoonScale"))
            assertEquals("LAST_MANGA_UPDATE", written["librarySort"]!!.jsonObject.text("type"))
            assertEquals(false, written["librarySort"]!!.jsonObject.bool("ascending"))
            assertEquals(true, updated.jsonObject()["scheduledUpdate"]!!.jsonObject.bool("enabled"))
            assertEquals(12, updated.jsonObject()["scheduledUpdate"]!!.jsonObject.int("intervalHours"))

            // The response is a read-back: a second GET sees the same values.
            val reread = get(server, "/api/settings").jsonObject()["settings"]!!.jsonObject
            assertEquals("dark", reread.text("themeMode"))
            assertEquals(5, reread.int("libraryColumns"))

            // Validation is all-or-nothing: one bad field leaves the others untouched.
            val badEnum = put(server, "/api/settings", """{"themeMode":"neon","libraryColumns":7}""")
            assertEquals(400, badEnum.statusCode())
            assertEquals("bad_parameter", badEnum.jsonObject().text("code"))
            assertEquals(
                5,
                get(server, "/api/settings").jsonObject()["settings"]!!.jsonObject.int("libraryColumns"),
                "校验失败时不能只应用一半",
            )

            assertEquals(400, put(server, "/api/settings", """{"libraryColumns":99}""").statusCode())
            assertEquals(400, put(server, "/api/settings", """{"readerMaxZoom":99}""").statusCode())
            assertEquals(400, put(server, "/api/settings", """{"downloadConcurrency":0}""").statusCode())
            assertEquals(400, put(server, "/api/settings", """{"scheduledUpdate":{"intervalHours":0}}""").statusCode())
            val unknownField = put(server, "/api/settings", """{"themMode":"dark"}""")
            assertEquals(400, unknownField.statusCode())
            assertEquals("bad_parameter", unknownField.jsonObject().text("code"))
            assertTrue(unknownField.jsonObject().text("message").contains("themMode"))

            val unknownCategory = put(server, "/api/settings", """{"defaultCategoryId":424242}""")
            assertEquals(404, unknownCategory.statusCode())
            assertEquals("category_not_found", unknownCategory.jsonObject().text("code"))

            assertEquals(400, put(server, "/api/settings", "not-json").statusCode())
            assertEquals(405, post(server, "/api/settings", "{}").statusCode())
        }
    }

    // --- storage usage ---------------------------------------------------------------------

    @Test
    fun `storage usage measures the real data directory`() {
        withServer(FixtureSourceHost()) { server, dataDir ->
            val response = get(server, "/api/storage/usage")
            assertEquals(200, response.statusCode())
            val body = response.jsonObject()
            assertEquals(true, body.bool("available"))
            assertEquals(File(dataDir.toFile().absolutePath).absolutePath, body.text("dataDirectory"))
            assertTrue(body.long("totalBytes") > 0, "数据库文件在数据目录里，总大小必须 > 0")
            assertTrue(body.long("downloadBytes") >= 0)
            assertEquals(
                File(dataDir.toFile(), "cache").absolutePath,
                body.text("cacheDirectory"),
            )

            val wrongMethod = post(server, "/api/storage/usage", "{}")
            assertEquals(405, wrongMethod.statusCode())
        }
    }

    // --- backup ----------------------------------------------------------------------------

    @Test
    fun `backup exports a file and imports it back`() {
        withServer(FixtureSourceHost()) { server, _ ->
            // Something to back up, so the manifest counts are not all-zero noise.
            assertEquals(200, addToLibrary(server, "fixture://manga/1").statusCode())
            assertEquals(200, post(server, "/api/categories", """{"name":"备份分类"}""").statusCode())

            val zip = tempDir.toPath().resolve("backups").resolve("shiori-test.zip")
            val exported = post(server, "/api/backup/export", """{"path":${jsonQuoted(zip.toString())}}""")
            assertEquals(200, exported.statusCode())
            val exportBody = exported.jsonObject()
            assertEquals(true, exportBody.bool("exported"))
            assertEquals("shiori-test.zip", exportBody.text("fileName"))
            assertEquals(zip.toFile().absolutePath, exportBody.text("path"))
            assertTrue(exportBody.long("bytes") > 0)
            assertTrue(zip.toFile().isFile, "导出必须真的落盘")
            assertEquals(1, exportBody["counts"]!!.jsonObject.int("mangas"))
            assertEquals(1, exportBody["counts"]!!.jsonObject.int("categories"))

            val imported = post(
                server,
                "/api/backup/import",
                """{"path":${jsonQuoted(zip.toString())},"mode":"merge"}""",
            )
            assertEquals(200, imported.statusCode())
            val importBody = imported.jsonObject()
            assertEquals(true, importBody.bool("imported"))
            assertEquals("merge", importBody.text("mode"))
            assertTrue(importBody.long("durationMillis") >= 0)
            val impact = importBody["impact"]!!.jsonObject
            assertEquals("merge", impact.text("mode"))
            assertEquals(0, impact.int("totalOverwritten"), "merge 不覆盖任何已有行")
            assertEquals(1, impact["backup"]!!.jsonObject.int("schemaVersion"))

            // Errors: missing path, missing file, bad mode, malformed body.
            assertEquals(400, post(server, "/api/backup/export", "{}").statusCode())
            val missing = post(
                server,
                "/api/backup/import",
                """{"path":${jsonQuoted(tempDir.toPath().resolve("nope.zip").toString())}}""",
            )
            assertEquals(400, missing.statusCode())
            assertEquals("backup_invalid", missing.jsonObject().text("code"))
            val badMode = post(
                server,
                "/api/backup/import",
                """{"path":${jsonQuoted(zip.toString())},"mode":"replace"}""",
            )
            assertEquals(400, badMode.statusCode())
            assertEquals("bad_parameter", badMode.jsonObject().text("code"))
            assertEquals(400, post(server, "/api/backup/import", "{").statusCode())
            assertEquals(405, get(server, "/api/backup/export").statusCode())
        }
    }

    // --- T65: the shelf snapshot after a write that bypasses the store ----------------------

    /**
     * T65 (the T62 §7 #4 defect): a backup import writes SQLite through `BackupManager`, so the
     * `libraryStore` snapshot used to keep its start-up value — the same engine answered
     * `GET /api/library` with `total=0` while `GET /api/statistics` already reported 3 manga, and
     * only an engine restart/reconnect changed that.
     *
     * The fixture is a **real** Shiori export produced by a first engine (3 shelf manga, 6
     * chapters, 1 category with its membership, 1 history row), imported into a second, empty
     * data directory of the same test process. Nothing is restarted between the import and the
     * reads, and `GET /api/manga` is asked *before* `GET /api/library` so the import's own
     * store refresh is what makes `inLibrary` true.
     */
    @Test
    fun `a zip backup import refreshes the library snapshot in the same process`() {
        val zip = tempDir.toPath().resolve("t65").resolve("library-3.zip")
        startServer(tempDir.toPath().resolve("t65-seed"), FixtureSourceHost()) { seed ->
            listOf("fixture://manga/1", "fixture://manga/2", "fixture://manga/3").forEach { url ->
                assertEquals(200, addToLibrary(seed, url).statusCode(), "种子：加入书架 $url")
            }
            val category = post(seed, "/api/categories", """{"name":"备份分类"}""")
            assertEquals(200, category.statusCode())
            val categoryId = category.jsonObject()["category"]!!.jsonObject.long("id")
            val attached = post(
                seed,
                "/api/library/${enc("1/fixture://manga/1")}/categories",
                """{"categoryIds":[$categoryId],"mode":"add"}""",
            )
            assertEquals(200, attached.statusCode())
            readChapter(seed, "fixture://manga/1", pageIndex = 1)

            val exported = post(
                seed,
                "/api/backup/export",
                """{"path":${jsonQuoted(zip.toString())}}""",
            )
            assertEquals(200, exported.statusCode())
            val counts = exported.jsonObject()["counts"]!!.jsonObject
            assertEquals(3, counts.int("mangas"), "种子备份：3 部作品")
            assertEquals(6, counts.int("chapters"), "种子备份：6 章")
            assertEquals(1, counts.int("categories"))
            assertEquals(1, counts.int("categoryLinks"))
            assertEquals(1, counts.int("history"))
        }

        // Empty shelf in a second data directory — exactly the T62 screenshot's state. The same
        // process keeps serving; no restart and no reconnect anywhere below.
        startServer(tempDir.toPath().resolve("t65-import"), FixtureSourceHost()) { server ->
            assertEquals(0, get(server, "/api/library").jsonObject().int("total"))
            assertEquals(0, get(server, "/api/statistics").jsonObject().int("libraryMangaCount"))

            val imported = post(
                server,
                "/api/backup/import",
                """{"path":${jsonQuoted(zip.toString())},"mode":"merge"}""",
            )
            assertEquals(200, imported.statusCode())
            val impact = imported.jsonObject()["impact"]!!.jsonObject
            val addedMangas = impact["mangas"]!!.jsonObject.int("added")
            assertEquals(3, addedMangas, "导入回执：新增 3 部作品")

            // `GET /api/manga` reads the same store but never refreshed it itself: this passes
            // only if the *import endpoint* has already re-read the shelf.
            val detail = get(server, "/api/manga?source=1&url=${enc("fixture://manga/1")}")
            assertEquals(200, detail.statusCode())
            assertEquals(
                true,
                detail.jsonObject()["manga"]!!.jsonObject.bool("inLibrary"),
                "导入后同一进程里详情页必须马上看到「已在书架」",
            )

            // Same process, same batch of calls: shelf, statistics, categories and history agree.
            val library = get(server, "/api/library").jsonObject()
            assertEquals(addedMangas, library.int("total"), "书架条数必须等于导入回执")
            assertEquals(3, library.array("entries").size)
            val entries = library.array("entries").map { it.jsonObject }
            assertEquals(
                setOf("fixture://manga/1", "fixture://manga/2", "fixture://manga/3"),
                entries.map { it.text("url") }.toSet(),
            )
            assertEquals(
                listOf("备份分类"),
                entries.first { it.text("url") == "fixture://manga/1" }
                    .array("categories").map { it.jsonPrimitive.content },
                "导入的分类归属必须出现在书架条目上",
            )

            val statistics = get(server, "/api/statistics").jsonObject()
            assertEquals(library.int("total"), statistics.int("libraryMangaCount"))
            assertEquals(6, statistics.int("chapterCount"))
            assertEquals(1, statistics.int("historyEntryCount"))
            assertEquals(1, get(server, "/api/history").jsonObject().int("total"))
            val categories = get(server, "/api/categories").jsonObject()
            assertEquals(2, categories.int("total"), "默认分类 + 备份分类")
            val restored = categories.array("categories").map { it.jsonObject }
                .first { it.text("name") == "备份分类" }
            assertEquals(1, restored.int("mangaCount"), "分类计数必须与书架一致")
        }
    }

    /**
     * T65: the same same-process guarantee for an **official Komikku `.tachibk`** — the other
     * format the backup picker accepts. The file is generated here, so the test needs no binary
     * fixture; [writeOfficialTachibk] documents the field numbers.
     */
    @Test
    fun `an official tachibk import refreshes the library snapshot in the same process`() {
        val file = tempDir.toPath().resolve("t65-official").resolve("komikku.tachibk").toFile()
        file.parentFile.mkdirs()
        writeOfficialTachibk(
            file,
            listOf(
                "https://example.com/manga/1" to "官方备份 一",
                "https://example.com/manga/2" to "官方备份 二",
                "https://example.com/manga/3" to "官方备份 三",
            ),
        )

        startServer(tempDir.toPath().resolve("t65-official-import"), FixtureSourceHost()) { server ->
            assertEquals(0, get(server, "/api/library").jsonObject().int("total"))
            assertEquals(0, get(server, "/api/statistics").jsonObject().int("libraryMangaCount"))

            val imported = post(
                server,
                "/api/backup/import",
                """{"path":${jsonQuoted(file.absolutePath)},"mode":"merge"}""",
            )
            assertEquals(200, imported.statusCode())
            val impact = imported.jsonObject()["impact"]!!.jsonObject
            assertEquals(3, impact["mangas"]!!.jsonObject.int("added"))
            assertEquals(3, impact["chapters"]!!.jsonObject.int("added"))
            assertEquals(
                "Komikku",
                impact["backup"]!!.jsonObject.text("appVersion"),
                "官方 .tachibk 走的是官方解码路径（appVersion 是固定标签）",
            )

            // No restart / reconnect: the next library read is the imported shelf.
            val library = get(server, "/api/library").jsonObject()
            assertEquals(3, library.int("total"))
            assertEquals(
                setOf("官方备份 一", "官方备份 二", "官方备份 三"),
                library.array("entries").map { it.jsonObject.text("title") }.toSet(),
            )
            assertEquals(
                library.int("total"),
                get(server, "/api/statistics").jsonObject().int("libraryMangaCount"),
            )
        }
    }

    /**
     * T65: the read-side half of the guarantee. The category delete with `deleteManga=true` also
     * clears `favorite` behind the store's back; `GET /api/library` must still be a request-time
     * snapshot (T57 §2.1's convention for local lists) instead of showing the pre-delete shelf.
     */
    @Test
    fun `a category delete that removes its manga refreshes the shelf snapshot`() {
        withServer(FixtureSourceHost()) { server, _ ->
            listOf(1, 2, 3).forEach { index ->
                assertEquals(200, addToLibrary(server, "fixture://manga/$index").statusCode())
            }
            // Prime the snapshot: this is the value a cached read would keep answering with.
            assertEquals(3, get(server, "/api/library").jsonObject().int("total"))

            val category = post(server, "/api/categories", """{"name":"临时分类"}""")
            assertEquals(200, category.statusCode())
            val categoryId = category.jsonObject()["category"]!!.jsonObject.long("id")
            listOf(1, 2).forEach { index ->
                val attached = post(
                    server,
                    "/api/library/${enc("1/fixture://manga/$index")}/categories",
                    """{"categoryIds":[$categoryId],"mode":"add"}""",
                )
                assertEquals(200, attached.statusCode())
            }

            val deleted = delete(server, "/api/categories/$categoryId?deleteManga=true")
            assertEquals(200, deleted.statusCode())
            assertEquals(
                1,
                get(server, "/api/library").jsonObject().int("total"),
                "deleteManga=true 清掉 2 部的 favorite 后，书架读取必须看到 1 部",
            )
        }
    }

    // --- extensions ------------------------------------------------------------------------

    @Test
    fun `extensions list install uninstall and write preferences`() {
        withServer(ExtensionAdminHost()) { server, _ ->
            val listed = get(server, "/api/extensions")
            assertEquals(200, listed.statusCode())
            val listBody = listed.jsonObject()
            assertEquals(1, listBody.int("total"))
            val ext = listBody.array("extensions")[0].jsonObject
            assertEquals("test.extension", ext.text("packageName"))
            assertEquals("1.0.0", ext.text("versionName"))
            assertEquals(1, ext.array("sourceNames").size)
            assertEquals(true, ext.bool("loaded"))

            val installed = post(server, "/api/extensions/install", """{"path":"C:/tmp/new.apk"}""")
            assertEquals(200, installed.statusCode())
            assertEquals(true, installed.jsonObject().bool("ok"))
            assertEquals("INSTALLED", installed.jsonObject().text("code"))
            assertEquals("test.extension", installed.jsonObject().text("packageName"))

            val uninstalled = delete(server, "/api/extensions/${enc("test.extension")}")
            assertEquals(200, uninstalled.statusCode())
            assertEquals(true, uninstalled.jsonObject().bool("ok"))
            assertEquals("UNINSTALLED", uninstalled.jsonObject().text("code"))
            assertEquals(1, uninstalled.jsonObject().array("removedSources").size)

            // Preferences: GET reads the host's screen, PUT writes and returns the refresh.
            val prefs = get(server, "/api/extensions/preferences?source=${FakeSourceHost.SOURCE_KEY}")
            assertEquals(200, prefs.statusCode())
            assertEquals(true, prefs.jsonObject().bool("supported"))
            val rows = prefs.jsonObject().array("preferences")
            assertEquals(1, rows.size)
            assertEquals("serverUrl", rows[0].jsonObject.text("key"))
            assertEquals("TEXT", rows[0].jsonObject.text("type"))

            val written = put(
                server,
                "/api/extensions/preferences",
                """{"sourceId":"${FakeSourceHost.SOURCE_KEY}","key":"serverUrl","value":"https://shiori.invalid"}""",
            )
            assertEquals(200, written.statusCode())
            assertEquals(true, written.jsonObject().bool("ok"))
            assertEquals("UPDATED", written.jsonObject().text("code"))
            assertEquals(
                "https://shiori.invalid",
                written.jsonObject()["preferences"]!!.jsonObject.array("preferences")[0].jsonObject.text("value"),
                "PUT 的响应是回读后的设置界面",
            )

            // Errors.
            val missingPath = post(server, "/api/extensions/install", "{}")
            assertEquals(400, missingPath.statusCode())
            assertEquals("missing_parameter", missingPath.jsonObject().text("code"))
            val unknownSource = get(server, "/api/extensions/preferences?source=999999")
            assertEquals(404, unknownSource.statusCode())
            assertEquals("source_not_found", unknownSource.jsonObject().text("code"))
            val missingKey = put(
                server,
                "/api/extensions/preferences",
                """{"sourceId":"${FakeSourceHost.SOURCE_KEY}"}""",
            )
            assertEquals(400, missingKey.statusCode())
            assertEquals("missing_parameter", missingKey.jsonObject().text("code"))
            assertEquals(405, post(server, "/api/extensions", "{}").statusCode())
            assertEquals(400, delete(server, "/api/extensions/").statusCode())
        }

        // A host that cannot install (the interface default throws) is a 502, not a fake success.
        withServer(FakeSourceHost()) { server, _ ->
            val failed = post(server, "/api/extensions/install", """{"path":"C:/tmp/x.apk"}""")
            assertEquals(502, failed.statusCode())
            assertEquals("host_error", failed.jsonObject().text("code"))
        }
    }

    // --- T79: per-work reading mode (`mangas.viewer`) ----------------------------------------

    @Test
    fun `reader mode is stored per work and read back with the page list`() {
        withServer(FixtureSourceHost()) { server, _ ->
            val mangaUrl = "fixture://manga/1"
            // Open the detail once: that is what creates the manga + chapter rows the reader
            // writes against. A manga with no row must answer saved=false, not a fake success.
            val details = get(server, "/api/manga?source=1&url=${enc(mangaUrl)}")
            assertEquals(200, details.statusCode())
            val chapterUrl = details.jsonObject().array("chapters")[0].jsonObject.text("url")

            // Nothing picked yet: `viewer = 0` means "inherit the global default".
            val before = get(
                server,
                "/api/reader/pages?source=1&manga=${enc(mangaUrl)}&chapter=${enc(chapterUrl)}",
            ).jsonObject()
            assertEquals(0, before.int("viewer"))

            val written = put(
                server,
                "/api/reader/mode",
                """{"sourceId":"1","mangaUrl":${jsonQuoted(mangaUrl)},"mode":"continuous_vertical"}""",
            )
            assertEquals(200, written.statusCode())
            val body = written.jsonObject()
            assertEquals(true, body.bool("saved"), "写入必须回读成功")
            assertEquals(5, body.int("viewer"))
            assertEquals("continuous_vertical", body.text("mode"))

            // The page list carries the stored mode, so reopening the chapter keeps the choice.
            val after = get(
                server,
                "/api/reader/pages?source=1&manga=${enc(mangaUrl)}&chapter=${enc(chapterUrl)}",
            ).jsonObject()
            assertEquals(5, after.int("viewer"))

            // `default` clears the per-work choice (back to inheriting).
            val cleared = put(
                server,
                "/api/reader/mode",
                """{"sourceId":"1","mangaUrl":${jsonQuoted(mangaUrl)},"mode":"default"}""",
            )
            assertEquals(200, cleared.statusCode())
            assertEquals(0, cleared.jsonObject().int("viewer"))
            assertEquals("default", cleared.jsonObject().text("mode"))

            // Unknown mode / missing manga / unknown manga are all visible errors.
            val badMode = put(
                server,
                "/api/reader/mode",
                """{"sourceId":"1","mangaUrl":${jsonQuoted(mangaUrl)},"mode":"webtoon2"}""",
            )
            assertEquals(400, badMode.statusCode())
            assertEquals("bad_parameter", badMode.jsonObject().text("code"))

            val missingManga = put(server, "/api/reader/mode", """{"sourceId":"1","mode":"rtl"}""")
            assertEquals(400, missingManga.statusCode())
            assertEquals("missing_parameter", missingManga.jsonObject().text("code"))

            val unknownManga = put(
                server,
                "/api/reader/mode",
                """{"sourceId":"1","mangaUrl":"fixture://never/opened","mode":"rtl"}""",
            )
            assertEquals(200, unknownManga.statusCode())
            assertEquals(false, unknownManga.jsonObject().bool("saved"), "没有数据库行时不得谎报已保存")

            // GET is a 405: the read side is the `viewer` field of the page list.
            assertEquals(405, get(server, "/api/reader/mode").statusCode())
        }
    }

    // --- restart persistence ---------------------------------------------------------------

    /**
     * The acceptance's end-to-end write test: settings, a category, a shelf entry, a sort tag and
     * the update schedule are written through HTTP, the engine is closed, a **new** engine is
     * opened on the same data directory, and all five are still there.
     */
    @Test
    fun `settings categories shelf sort tags and the update schedule survive an engine restart`() {
        val dataDir = tempDir.toPath().resolve("restart-data")
        startServer(dataDir, FixtureSourceHost()) { server ->
            assertEquals(
                200,
                put(
                    server,
                    "/api/settings",
                    """{"themeMode":"dark","libraryColumns":4,"readerMode":"vertical",""" +
                        """"readerPageLayout":"automatic","incognitoMode":true,""" +
                        """"scheduledUpdate":{"enabled":true,"intervalHours":48}}""",
                ).statusCode(),
            )
            val category = post(server, "/api/categories", """{"name":"重启后仍在"}""")
            assertEquals(200, category.statusCode())
            assertEquals(200, addToLibrary(server, "fixture://manga/1").statusCode())
            assertEquals(200, post(server, "/api/sort-tags", """{"name":"收藏"}""").statusCode())
        }

        startServer(dataDir, FixtureSourceHost()) { server ->
            val settings = get(server, "/api/settings").jsonObject()
            assertEquals("dark", settings["settings"]!!.jsonObject.text("themeMode"))
            assertEquals(4, settings["settings"]!!.jsonObject.int("libraryColumns"))
            assertEquals("vertical", settings["settings"]!!.jsonObject.text("readerMode"))
            assertEquals("automatic", settings["settings"]!!.jsonObject.text("readerPageLayout"))
            assertEquals(true, settings["settings"]!!.jsonObject.bool("incognitoMode"))
            assertEquals(true, settings["scheduledUpdate"]!!.jsonObject.bool("enabled"))
            assertEquals(48, settings["scheduledUpdate"]!!.jsonObject.int("intervalHours"))

            val categories = get(server, "/api/categories").jsonObject()
            assertEquals(2, categories.int("total"), "默认分类 + 新建分类")
            assertTrue(
                categories.array("categories").any {
                    it.jsonObject.text("name") == "重启后仍在" && !it.jsonObject.bool("isSystem")
                },
            )
            assertEquals(1, get(server, "/api/library").jsonObject().int("total"))

            val tags = get(server, "/api/sort-tags").jsonObject()
            assertEquals(1, tags.int("total"))
            assertEquals("收藏", tags.array("tags")[0].jsonObject.text("name"))
        }
    }

    // --- helpers: server and requests -------------------------------------------------------

    /** Starts one engine+server pair on [dataDir] and closes both when [block] returns. */
    private fun startServer(
        dataDir: Path,
        host: SourceHostApi,
        block: (EngineServer) -> Unit,
    ) {
        val engine = ShioriEngine.start(
            dataDir = dataDir,
            host = host,
            extensionsDir = tempDir.toPath().resolve("extensions"),
        )
        EngineServer.create(engine, TOKEN).also { it.start() }.use(block)
    }

    private fun withServer(
        host: SourceHostApi = FixtureSourceHost(),
        block: (EngineServer, Path) -> Unit,
    ) {
        val dataDir = tempDir.toPath().resolve("data")
        startServer(dataDir, host) { server -> block(server, dataDir) }
    }

    /** Detail (decorates the rows) then a progress write at [pageIndex] — the reader's own path. */
    private fun readChapter(server: EngineServer, mangaUrl: String, pageIndex: Int) {
        val details = get(
            server,
            "/api/manga?source=1&url=${enc(mangaUrl)}",
        )
        assertEquals(200, details.statusCode())
        val chapterUrl = details.jsonObject().array("chapters")[0].jsonObject.text("url")
        val saved = put(
            server,
            "/api/reader/progress",
            """{"sourceId":"1","mangaUrl":${jsonQuoted(mangaUrl)},""" +
                """"chapterUrl":${jsonQuoted(chapterUrl)},""" +
                """"pageIndex":$pageIndex,"pageCount":24}""",
        )
        assertEquals(200, saved.statusCode())
        assertTrue(saved.jsonObject().bool("saved"), "进度写入必须回读成功")
    }

    private fun addToLibrary(server: EngineServer, mangaUrl: String): HttpResponse<ByteArray> = post(
        server,
        "/api/library",
        """{"sourceId":"1","url":${jsonQuoted(mangaUrl)}}""",
    )

    private fun get(
        server: EngineServer,
        path: String,
        token: String? = TOKEN,
    ): HttpResponse<ByteArray> = send(server, "GET", path, token)

    private fun post(
        server: EngineServer,
        path: String,
        body: String,
        token: String? = TOKEN,
    ): HttpResponse<ByteArray> = send(server, "POST", path, token, body)

    private fun put(
        server: EngineServer,
        path: String,
        body: String,
        token: String? = TOKEN,
    ): HttpResponse<ByteArray> = send(server, "PUT", path, token, body)

    private fun patch(
        server: EngineServer,
        path: String,
        body: String,
        token: String? = TOKEN,
    ): HttpResponse<ByteArray> = send(server, "PATCH", path, token, body)

    private fun delete(
        server: EngineServer,
        path: String,
        token: String? = TOKEN,
    ): HttpResponse<ByteArray> = send(server, "DELETE", path, token)

    private fun send(
        server: EngineServer,
        method: String,
        path: String,
        token: String?,
        body: String? = null,
    ): HttpResponse<ByteArray> {
        val builder = HttpRequest.newBuilder(URI.create(server.baseUrl + path))
            .version(HttpClient.Version.HTTP_1_1)
            .timeout(Duration.ofSeconds(30))
        if (token != null) builder.header("Authorization", "Bearer $token")
        when {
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

    private fun JsonObject.long(key: String): Long = this[key]!!.jsonPrimitive.long

    private fun JsonObject.bool(key: String): Boolean = this[key]!!.jsonPrimitive.boolean

    private fun JsonObject.array(key: String): JsonArray = this[key]!!.jsonArray

    private fun enc(value: String): String = URLEncoder.encode(value, UTF_8)

    /** JSON string literal for a Windows path (backslashes must be escaped). */
    private fun jsonQuoted(value: String): String = buildString {
        append('"')
        value.forEach { char ->
            when (char) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(char)
            }
        }
        append('"')
    }

    /**
     * T65: writes a minimal official Komikku `.tachibk` — `gzip(protobuf)`, the container the
     * Android app produces (see `tachiyomi.data.backup.KomikkuTachibk`'s KDoc for the full mapping
     * and the komikku file:line evidence). Only the fields that importer maps are encoded:
     *
     * ```
     * Backup.backupManga = 1                              (length-delimited, repeated)
     * BackupManga.source = 1 (varint), url = 2, title = 3 (string), chapters = 16 (message)
     * BackupChapter.url = 1, name = 2 (string), read = 4, lastPageRead = 6 (varint)
     * ```
     *
     * `favorite` (field 100) and `initialized` (111) are omitted on purpose: the official model
     * defaults `favorite` to true, which is what puts the imported rows on the shelf. The complete
     * wire decode is covered by `:data`'s `BackupTachibkTest`; this helper only needs to feed the
     * HTTP pipeline an authentic container, so the test stays offline with no binary fixture.
     */
    private fun writeOfficialTachibk(file: File, mangas: List<Pair<String, String>>) {
        val payload = ByteArrayOutputStream()
        mangas.forEach { (url, title) ->
            val chapter = ByteArrayOutputStream().apply {
                write(protoStringField(1, "$url/chapter/1"))
                write(protoStringField(2, "第 1 话"))
                write(protoVarintField(4, 0L)) // read = false
                write(protoVarintField(6, 0L)) // lastPageRead = 0
            }.toByteArray()
            val manga = ByteArrayOutputStream().apply {
                write(protoVarintField(1, 1L)) // source = the fixture source's numeric id
                write(protoStringField(2, url))
                write(protoStringField(3, title))
                write(protoBytesField(16, chapter))
            }.toByteArray()
            payload.write(protoBytesField(1, manga))
        }
        GZIPOutputStream(file.outputStream()).use { gzip -> gzip.write(payload.toByteArray()) }
    }

    /** Protobuf field tag: `field << 3 | wireType` (`0` varint, `2` length-delimited). */
    private fun protoTag(field: Int, wireType: Int): ByteArray =
        protoVarint((field shl 3) or wireType)

    private fun protoVarint(value: Int): ByteArray {
        var remaining = value
        val out = ByteArrayOutputStream()
        while (true) {
            val byte = remaining and 0x7F
            remaining = remaining ushr 7
            if (remaining == 0) {
                out.write(byte)
                return out.toByteArray()
            }
            out.write(byte or 0x80)
        }
    }

    private fun protoVarintField(field: Int, value: Long): ByteArray =
        protoTag(field, 0) + protoVarint(value.toInt())

    private fun protoStringField(field: Int, value: String): ByteArray =
        protoBytesField(field, value.toByteArray(UTF_8))

    private fun protoBytesField(field: Int, bytes: ByteArray): ByteArray =
        protoTag(field, 2) + protoVarint(bytes.size) + bytes

    private companion object {
        const val TOKEN = "t57-token-0123456789"
    }
}

/**
 * T57: [FixtureSourceHost] whose details call fails like an unreachable source.
 *
 * The library update checker reads `mangaDetails` first; a `SourceHostException` whose text looks
 * like a connection problem is classified as `FAILED` + `NETWORK` and the runner persists a
 * `library_update_error` row — exactly the shape `GET /api/updates/errors` is supposed to show.
 */
private class FailingUpdatesHost(
    private val delegate: SourceHostApi,
) : SourceHostApi by delegate {

    override suspend fun mangaDetails(sourceId: String, url: String): Nothing =
        throw SourceHostException("connection refused（测试模拟源不可达）")
}

/**
 * T57: [FakeSourceHost] plus the extension-management seams the real host implements
 * (`installedExtensions` / install / uninstall / preferences / setPreference).
 *
 * Written as delegation so the source catalogue still behaves like the shared fixture.
 */
private class ExtensionAdminHost(
    private val delegate: SourceHostApi = FakeSourceHost(),
) : SourceHostApi by delegate {

    private var serverUrl: String = "https://example.invalid"

    override suspend fun installedExtensions(): List<InstalledExtensionDto> = listOf(
        InstalledExtensionDto(
            packageName = "test.extension",
            versionName = "1.0.0",
            versionCode = 1,
            fileName = "test.extension.jar",
            path = "C:/extensions/test.extension.jar",
            lang = "zh",
            displayName = "测试扩展",
            sourceIds = listOf(FakeSourceHost.SOURCE_KEY.toString()),
            sourceNames = listOf("测试源"),
            isConfigurable = true,
            iconUrl = null,
            loaded = true,
            loadError = null,
        ),
    )

    override suspend fun installExtension(filePath: String): ExtensionInstallResultDto =
        ExtensionInstallResultDto(
            ok = true,
            code = ExtensionInstallCode.INSTALLED,
            message = "已安装：$filePath",
            packageName = "test.extension",
            versionName = "1.1.0",
            addedSources = listOf("测试源"),
        )

    override suspend fun uninstallExtension(packageName: String): ExtensionUninstallResultDto =
        ExtensionUninstallResultDto(
            ok = true,
            code = ExtensionUninstallCode.UNINSTALLED,
            message = "已卸载：$packageName",
            packageName = packageName,
            removedSources = listOf("测试源"),
        )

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
                    value = serverUrl,
                ),
            ),
        )

    override suspend fun setExtensionPreference(
        sourceId: String,
        key: String,
        value: String?,
        values: List<String>?,
    ): ExtensionPreferenceUpdateDto {
        if (key == "serverUrl") serverUrl = value ?: ""
        return ExtensionPreferenceUpdateDto(
            ok = key == "serverUrl",
            code = if (key == "serverUrl") {
                ExtensionPreferenceUpdateCode.UPDATED
            } else {
                ExtensionPreferenceUpdateCode.UNKNOWN_KEY
            },
            message = if (key == "serverUrl") "已保存" else "未知设置：$key",
            screen = extensionPreferences(sourceId),
        )
    }
}
