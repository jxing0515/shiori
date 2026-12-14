package app.shiori.sourcehost.ipc

import app.shiori.sourcehost.api.ChapterDto
import app.shiori.sourcehost.api.ExtensionInstallResultDto
import app.shiori.sourcehost.api.ExtensionPreferenceScreenDto
import app.shiori.sourcehost.api.ExtensionPreferenceUpdateDto
import app.shiori.sourcehost.api.ExtensionUninstallResultDto
import app.shiori.sourcehost.api.HostDiagnostics
import app.shiori.sourcehost.api.HostInfo
import app.shiori.sourcehost.api.HostPaths
import app.shiori.sourcehost.api.ImagePayload
import app.shiori.sourcehost.api.InstalledExtensionDto
import app.shiori.sourcehost.api.MangaDto
import app.shiori.sourcehost.api.MangaPageDto
import app.shiori.sourcehost.api.PageDto
import app.shiori.sourcehost.api.SourceDto
import app.shiori.sourcehost.api.SourceHostApi
import app.shiori.sourcehost.api.SourceHostException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * `SourceHostApi` over an out-of-process host JVM (ADR-0005 / T6R).
 *
 * The UI process keeps `:source-host-api` DTOs only: no androidcompat, no suwayomi classes, no
 * extension jars. Every call is one framed request/response over the child's stdin/stdout, and a
 * 549 KB page image travels as a raw binary frame (no base64, no temp file).
 *
 * Lifecycle:
 *  - lazy start on the first call (the UI can open its window even when the host is unavailable);
 *  - a broken pipe / dead child is reported as a [SourceHostException] whose message says the host
 *    disconnected and will be restarted; the *next* call relaunches it, so the UI recovers without
 *    a restart;
 *  - [close] asks the host to shut down, then terminates it if it does not exit in time.
 */
class RemoteSourceHost(
    private val dataDir: Path,
    extensionsDir: Path? = null,
    private val hostDist: Path = HostLauncher.locateHostDist(),
    private val requestTimeoutMillis: Long = DEFAULT_TIMEOUT_MS,
) : SourceHostApi, HostDiagnostics, AutoCloseable {

    /**
     * Resolved on the UI side on purpose: the child JVM gets a redirected `LOCALAPPDATA` so it
     * cannot reach outside the package, which would make the platform-default lookup inside the
     * host point at the package instead of the user's real extensions.
     */
    private val resolvedExtensionsDir: Path = extensionsDir ?: HostPaths.defaultExtensionsDir()

    enum class Status {
        STOPPED,
        STARTING,
        RUNNING,
        /** The child died or the pipe broke; the next request restarts it. */
        DISCONNECTED,
    }

    private class Session(
        val process: Process,
        val stdin: DataOutputStream,
        val stdout: DataInputStream,
        val plan: HostLauncher.LaunchPlan,
    ) : AutoCloseable {
        val alive: Boolean get() = process.isAlive

        override fun close() {
            runCatching { stdin.close() }
            runCatching { stdout.close() }
            if (process.isAlive) {
                process.destroy()
                if (!process.waitFor(2, TimeUnit.SECONDS)) process.destroyForcibly()
            }
        }
    }

    private val mutex = Mutex()
    private val nextId = AtomicLong(1)
    private val state = MutableStateFlow(Status.STOPPED)

    @Volatile
    private var session: Session? = null

    @Volatile
    private var restarts: Int = 0

    val status: StateFlow<Status> = state.asStateFlow()

    fun restartCount(): Int = restarts

    override suspend fun start(): HostInfo = hostInfo()

    override suspend fun hostInfo(): HostInfo = call("hostInfo", WireCodec.empty()) { WireCodec.jsonToHostInfo(it.jsonObject) }

    override suspend fun listSources(): List<SourceDto> {
        val sources = call("listSources", WireCodec.empty()) { json ->
            (json as? JsonArray)?.map { WireCodec.jsonToSourceDto(it.jsonObject) } ?: emptyList()
        }
        // Cache load diagnostics with the source list: the UI asks `HostDiagnostics` right after
        // `sources()` and those methods are not suspend.
        cachedDiagnostics = runCatching { fetchDiagnostics() }.getOrDefault(emptyList<String>() to emptyList())
        return sources
    }

    override suspend fun popular(sourceId: String, page: Int): MangaPageDto =
        call("popular", WireCodec.pageParams(sourceId, page)) { WireCodec.jsonToMangaPage(it.jsonObject) }

    override suspend fun latest(sourceId: String, page: Int): MangaPageDto =
        call("latest", WireCodec.pageParams(sourceId, page)) { WireCodec.jsonToMangaPage(it.jsonObject) }

    override suspend fun search(sourceId: String, query: String, filters: Any?, page: Int): MangaPageDto =
        call("search", WireCodec.searchParams(sourceId, query, page)) { WireCodec.jsonToMangaPage(it.jsonObject) }

    override suspend fun mangaDetails(sourceId: String, url: String): MangaDto =
        call("mangaDetails", WireCodec.mangaParams(sourceId, url)) { WireCodec.jsonToMangaDto(it.jsonObject) }

    override suspend fun chapterList(sourceId: String, mangaUrl: String): List<ChapterDto> =
        call("chapterList", WireCodec.chapterParams(sourceId, mangaUrl)) { json ->
            (json as? JsonArray)?.map { WireCodec.jsonToChapterDto(it.jsonObject) } ?: emptyList()
        }

    override suspend fun pageList(sourceId: String, chapterUrl: String): List<PageDto> =
        call("pageList", WireCodec.pageListParams(sourceId, chapterUrl)) { json ->
            (json as? JsonArray)?.map { WireCodec.jsonToPageDto(it.jsonObject) } ?: emptyList()
        }

    override suspend fun fetchImage(sourceId: String, pageUrl: String): ImagePayload =
        callImage(sourceId, pageUrl)

    // --- T22: install / uninstall / inventory --------------------------------------------

    override suspend fun installedExtensions(): List<InstalledExtensionDto> {
        val list = call("installedExtensions", WireCodec.empty()) { json ->
            (json as? JsonArray)?.map { WireCodec.jsonToInstalledExtension(it.jsonObject) } ?: emptyList()
        }
        cachedDiagnostics = null
        return list
    }

    override suspend fun installExtension(filePath: String): ExtensionInstallResultDto {
        val result = call("installExtension", WireCodec.installParams(filePath)) { json ->
            WireCodec.jsonToInstallResult(json.jsonObject)
        }
        // The extension directory changed: the cached load diagnostics are stale.
        cachedDiagnostics = null
        return result
    }

    override suspend fun uninstallExtension(packageName: String): ExtensionUninstallResultDto {
        val result = call("uninstallExtension", WireCodec.uninstallParams(packageName)) { json ->
            WireCodec.jsonToUninstallResult(json.jsonObject)
        }
        cachedDiagnostics = null
        return result
    }

    // --- T23: extension settings ---------------------------------------------------------

    override suspend fun extensionPreferences(sourceId: String): ExtensionPreferenceScreenDto =
        call("extensionPreferences", WireCodec.preferencesParams(sourceId)) { json ->
            WireCodec.jsonToExtensionPreferenceScreen(json.jsonObject)
        }

    override suspend fun setExtensionPreference(
        sourceId: String,
        key: String,
        value: String?,
        values: List<String>?,
    ): ExtensionPreferenceUpdateDto =
        call("setExtensionPreference", WireCodec.setPreferenceParams(sourceId, key, value, values)) { json ->
            WireCodec.jsonToExtensionPreferenceUpdate(json.jsonObject)
        }

    override fun loadFailures(): List<String> = cachedDiagnostics?.first.orEmpty()

    override fun loadDuplicates(): List<String> = cachedDiagnostics?.second.orEmpty()

    @Volatile
    private var cachedDiagnostics: Pair<List<String>, List<String>>? = null

    private suspend fun fetchDiagnostics(): Pair<List<String>, List<String>> =
        call("diagnostics", WireCodec.empty()) { json ->
            val obj = json.jsonObject
            val failures = (obj["failures"] as? JsonArray)
                ?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
                .orEmpty()
            val duplicates = (obj["duplicates"] as? JsonArray)
                ?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
                .orEmpty()
            failures to duplicates
        }

    // --- request plumbing -----------------------------------------------------------------

    private suspend fun <T> call(
        method: String,
        params: JsonObject,
        decode: (kotlinx.serialization.json.JsonElement) -> T,
    ): T = withContext(Dispatchers.IO) {
        mutex.withLock {
            withTimeout(requestTimeoutMillis) {
                val s = ensureSession()
                val id = nextId.incrementAndGet()
                try {
                    WireFrames.writeRequest(s.stdin, WireRequest(id, method, params))
                    val (response, _) = WireFrames.readResponse(s.stdout)
                        ?: throw WireProtocolException("扩展宿主在应答 $method 前关闭了管道")
                    if (response.id != id) {
                        throw WireProtocolException("IPC 应答 id 不匹配：期望 $id，收到 ${response.id}")
                    }
                    if (!response.ok) {
                        throw SourceHostException(
                            "扩展宿主返回错误（$method）：${response.errorType ?: "Error"}: ${response.error}",
                        )
                    }
                    decode(
                        response.result
                            ?: throw WireProtocolException("扩展宿主对 $method 返回了空结果"),
                    )
                } catch (e: SourceHostException) {
                    throw e
                } catch (e: Throwable) {
                    throw failAndMarkDown(method, e)
                }
            }
        }
    }

    private suspend fun callImage(sourceId: String, pageUrl: String): ImagePayload =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                withTimeout(requestTimeoutMillis) {
                    val s = ensureSession()
                    val id = nextId.incrementAndGet()
                    try {
                        WireFrames.writeRequest(s.stdin, WireRequest(id, "fetchImage", WireCodec.imageParams(sourceId, pageUrl)))
                        val (response, bytes) = WireFrames.readResponse(s.stdout)
                            ?: throw WireProtocolException("扩展宿主在应答 fetchImage 前关闭了管道")
                        if (response.id != id) {
                            throw WireProtocolException("IPC 应答 id 不匹配：期望 $id，收到 ${response.id}")
                        }
                        if (!response.ok) {
                            throw SourceHostException(
                                "扩展宿主返回错误（fetchImage）：${response.errorType ?: "Error"}: ${response.error}",
                            )
                        }
                        val payload = bytes
                            ?: throw WireProtocolException("fetchImage 应答缺少二进制负载")
                        val contentType = (response.result as? JsonObject)
                            ?.get("contentType")
                            ?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
                        ImagePayload(payload, contentType, pageUrl)
                    } catch (e: SourceHostException) {
                        throw e
                    } catch (e: Throwable) {
                        throw failAndMarkDown("fetchImage", e)
                    }
                }
            }
        }

    private fun failAndMarkDown(method: String, cause: Throwable): SourceHostException {
        val s = session
        session = null
        state.value = Status.DISCONNECTED
        runCatching { s?.close() }
        restarts += 1
        return SourceHostException(
            "扩展宿主已断开（$method 失败：${cause::class.java.simpleName}: ${cause.message}）。" +
                "宿主进程将在下一次请求时自动重启。",
            cause,
        )
    }

    private suspend fun ensureSession(): Session {
        // A dead child is reported once; the request after that relaunches it. Silently restarting
        // here would hide the crash from the UI, and the acceptance requires the disconnect to be
        // visible ("扩展宿主已断开 / 正在重启").
        session?.let { current ->
            if (current.alive) return current
            session = null
            runCatching { current.close() }
            state.value = Status.DISCONNECTED
            restarts += 1
            throw SourceHostException(
                "扩展宿主已断开（宿主进程已退出）。下一次请求会自动重启宿主；" +
                    "若反复出现，请查看 <数据目录>/host/host.log。",
            )
        }
        state.value = Status.STARTING
        val plan = HostLauncher.plan(hostDist, dataDir, resolvedExtensionsDir)
        Files.createDirectories(plan.hostLog.parent)
        val builder = ProcessBuilder(plan.command())
            .redirectError(ProcessBuilder.Redirect.appendTo(plan.hostLog.toFile()))
            .directory(dataDir.resolve("host").toFile())
        // Defense in depth: the authoritative redirect is the system property above, but a
        // redirected environment also protects libraries that read AppData directly.
        builder.environment().apply {
            put("SHIORI_HOST_DATA_DIR", dataDir.toAbsolutePath().toString())
            put("LOCALAPPDATA", dataDir.resolve("host/localappdata").toAbsolutePath().toString())
            put("APPDATA", dataDir.resolve("host/appdata").toAbsolutePath().toString())
        }
        val process = try {
            builder.start()
        } catch (e: Throwable) {
            state.value = Status.DISCONNECTED
            throw SourceHostException(
                "扩展宿主不可用：无法启动宿主进程（${e::class.java.simpleName}: ${e.message}）。" +
                    "宿主运行时：${plan.hostDist}；日志：${plan.hostLog}",
                e,
            )
        }
        val created = Session(
            process = process,
            stdin = DataOutputStream(process.outputStream.buffered()),
            stdout = DataInputStream(process.inputStream.buffered()),
            plan = plan,
        )
        // Handshake: proves the child booted AndroidCompat + discovered extensions.
        val id = nextId.incrementAndGet()
        try {
            WireFrames.writeRequest(created.stdin, WireRequest(id, "hostInfo", WireCodec.empty()))
            val (response, _) = WireFrames.readResponse(created.stdout)
                ?: throw WireProtocolException("宿主进程在握手前退出（exit=${runCatching { process.exitValue() }.getOrNull()}）")
            if (!response.ok) {
                throw WireProtocolException("宿主握手失败：${response.error}")
            }
        } catch (e: Throwable) {
            runCatching { created.close() }
            state.value = Status.DISCONNECTED
            val detail = runCatching {
                Files.readAllLines(plan.hostLog).takeLast(15).joinToString("\n")
            }.getOrNull().orEmpty()
            throw SourceHostException(
                "扩展宿主不可用：握手失败（${e::class.java.simpleName}: ${e.message}）。" +
                    "宿主运行时：${plan.hostDist}；日志：${plan.hostLog}" +
                    if (detail.isBlank()) "" else "\n宿主日志尾部：\n$detail",
                e,
            )
        }
        cachedDiagnostics = null
        session = created
        state.value = Status.RUNNING
        return created
    }

    override fun close() {
        val current = session ?: return
        session = null
        state.value = Status.STOPPED
        runCatching {
            val id = nextId.incrementAndGet()
            WireFrames.writeRequest(current.stdin, WireRequest(id, "shutdown", WireCodec.empty()))
        }
        runCatching {
            if (!current.process.waitFor(3, TimeUnit.SECONDS)) current.process.destroy()
        }
        runCatching { current.close() }
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS: Long = 180_000
    }

    /**
     * Test/acceptance hook: kill the child process as an external actor would.
     *
     * The next request observes the broken pipe and reports the "disconnected / restarting"
     * error; the request after that relaunches the host.
     */
    fun killForTest() {
        val current = session ?: return
        // Keep the session object so the next call observes a dead child and reports the
        // disconnect; clearing it here would make the next call restart silently.
        runCatching { current.process.destroyForcibly() }
        runCatching { current.process.waitFor(5, TimeUnit.SECONDS) }
    }

    /** Test/acceptance hook: current child PID (0 when not running). */
    fun pidForTest(): Long = session?.process?.pid() ?: 0L
}
