package app.shiori.engine.server

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.time.Duration

/**
 * T44 — the stdout handshake contract the Electron shell reads (PLAN §4 phase 1).
 *
 * The test drives [EngineServerMain.run] in-process instead of spawning a JVM: the stdout stream is
 * captured, the handshake line is parsed, and the endpoints are exercised while `run` is blocked —
 * exactly the state an Electron main process observes after reading that one line. `--host-fixture`
 * keeps the whole run offline (no child JVM, no network).
 */
class EngineServerMainTest {

    @TempDir
    lateinit var tempDir: File

    @Test
    fun `run prints exactly one handshake line and serves the fixture host`() {
        val out = ByteArrayOutputStream()
        val dataDir = tempDir.resolve("data")
        var observedPort = -1

        val code = EngineServerMain.run(
            arrayOf(
                "--port", "0",
                "--token", TOKEN,
                "--data-dir", dataDir.absolutePath,
                "--host-fixture",
            ),
            PrintStream(out, true, UTF_8),
        ) { server ->
            val stdout = out.toString(UTF_8)
            val lines = stdout.split('\n').filter { it.isNotEmpty() }
            assertEquals(1, lines.size, "stdout 只能有握手一行，实际：$stdout")
            assertTrue(!stdout.contains('\r'), "握手行用 \\n 结尾，不出现 \\r")

            val handshake = Json.parseToJsonElement(lines[0]).jsonObject
            assertEquals(EngineServer.HANDSHAKE_TYPE, handshake.text("type"))
            assertEquals(server.port, handshake.int("port"))
            assertEquals("http://127.0.0.1:${server.port}", handshake.text("baseUrl"))
            assertEquals(TOKEN, handshake.text("token"))
            assertEquals(EngineServer.API_VERSION, handshake.int("apiVersion"))
            assertTrue(handshake.int("pid") > 0)
            observedPort = server.port

            // The documented endpoints answer while run() is blocked inside the handshake window.
            val health = httpGet(server.baseUrl + "/health")
            assertEquals(200, health.statusCode())

            val sources = httpGet(
                server.baseUrl + "/api/sources",
                headers = mapOf("Authorization" to "Bearer $TOKEN"),
            )
            assertEquals(200, sources.statusCode())
            val sourceArray = Json.parseToJsonElement(sources.body()).jsonObject
                .getValue("sources").jsonArray
            // 扩展源 + 内置「本地图源」（上游同样始终存在 Local source）。
            assertEquals(2, sourceArray.size)
            assertEquals(FixtureSourceHost.SOURCE_ID, sourceArray[0].jsonObject.text("id"))
            assertEquals("local", sourceArray[1].jsonObject.text("id"))
        }

        assertEquals(EngineServerMain.EXIT_OK, code)
        assertTrue(observedPort > 0, "端口 0 必须换成系统分配的真实端口")
        assertTrue(Files.isDirectory(dataDir.toPath()), "引擎必须使用 --data-dir")
    }

    @Test
    fun `a malformed command line exits 2 and prints no handshake`() {        val out = ByteArrayOutputStream()
        val code = EngineServerMain.run(
            arrayOf("--port", "not-a-port"),
            PrintStream(out, true, UTF_8),
        ) {
            error("非法参数不能启动服务器")
        }

        assertEquals(EngineServerMain.EXIT_USAGE, code)
        assertEquals("", out.toString(UTF_8), "失败时 stdout 不能有握手行")
    }

    @Test
    fun `help prints the usage and exits 0 without starting a server`() {
        val out = ByteArrayOutputStream()
        val code = EngineServerMain.run(arrayOf("--help"), PrintStream(out, true, UTF_8)) {
            error("--help 不能启动服务器")
        }

        assertEquals(EngineServerMain.EXIT_OK, code)
        val usage = out.toString(UTF_8)
        assertTrue(usage.contains("--host-fixture"), "usage 应列出全部选项：$usage")
        assertTrue(usage.contains("--token"))
    }

    /**
     * T52: `--host native` without a locatable host runtime must fail the *process contract*
     * (exit 1, no handshake line, readable stderr) and must not fall back to the fixture.
     * The failure happens before the engine graph is built — hence no data directory is created.
     */
    @Test
    fun `native host without a runtime exits 1 with a readable error and never uses the fixture`() {
        val missing = tempDir.resolve("missing-host-dist")
        val dataDir = tempDir.resolve("native-data")
        val previousProperty = System.getProperty(HostRuntime.HOST_DIST_PROPERTY)
        val previousErr = System.err
        val out = ByteArrayOutputStream()
        val err = ByteArrayOutputStream()
        try {
            System.setProperty(HostRuntime.HOST_DIST_PROPERTY, missing.absolutePath)
            System.setErr(PrintStream(err, true, UTF_8))

            val code = EngineServerMain.run(
                arrayOf(
                    "--port", "0",
                    "--token", TOKEN,
                    "--data-dir", dataDir.absolutePath,
                    "--host", "native",
                ),
                PrintStream(out, true, UTF_8),
            ) {
                error("宿主运行时缺失时不能进入服务阶段")
            }

            assertEquals(EngineServerMain.EXIT_FAILURE, code)
            assertEquals("", out.toString(UTF_8), "失败时 stdout 不能有握手行")

            val stderr = err.toString(UTF_8)
            assertTrue(stderr.contains("扩展宿主不可用"), stderr)
            assertTrue(stderr.contains("classpath.txt"), stderr)
            assertTrue(stderr.contains(HostRuntime.HOST_DIST_TASK), stderr)
            assertTrue(stderr.contains("不会静默退回 --host-fixture"), stderr)
            assertTrue(
                !Files.exists(dataDir.toPath()),
                "宿主定位失败必须发生在建库之前（$dataDir 不应存在）",
            )
        } finally {
            System.setErr(previousErr)
            if (previousProperty == null) System.clearProperty(HostRuntime.HOST_DIST_PROPERTY)
            else System.setProperty(HostRuntime.HOST_DIST_PROPERTY, previousProperty)
        }
    }

    private fun httpGet(url: String, headers: Map<String, String> = emptyMap()): HttpResponse<String> {
        val client = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(10))
            .build()
        val builder = HttpRequest.newBuilder(URI.create(url)).GET().timeout(Duration.ofSeconds(30))
        headers.forEach { (name, value) -> builder.header(name, value) }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun kotlinx.serialization.json.JsonObject.text(key: String): String =
        this[key]!!.jsonPrimitive.content

    private fun kotlinx.serialization.json.JsonObject.int(key: String): Int =
        this[key]!!.jsonPrimitive.int

    private companion object {
        const val TOKEN = "handshake-token-0123456789"
    }
}
