package app.shiori.sourcehost.suwayomi

import app.shiori.sourcehost.api.PortConflictException
import app.shiori.sourcehost.api.SourceHostException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.time.Duration
import java.util.concurrent.TimeUnit

/**
 * Owns the Suwayomi-Server child process: start, health probe, graceful stop, port handling.
 *
 * Design notes (see docs/guides/EXTENSION_HOST.md):
 *  - Suwayomi is single-instance by design: `AppMutex` watches 127.0.0.1:4567 and aborts a
 *    second process even when `server.port` points elsewhere. So the first move is always
 *    "probe 4567 and reuse the running host if it is Suwayomi".
 *  - An externally started host is never killed: `managed == false`, so the user's own
 *    Suwayomi (or a previous Shiori session) survives Shiori exit.
 *  - When 4567 is free, the child gets a generated `data/server.conf` with the chosen port.
 *  - When 4567 is taken by a non-Suwayomi process, startup cannot succeed (mutex); a
 *    [PortConflictException] names the port and the likely cause.
 */
class SuwayomiProcess(
    private val jarPath: Path,
    val dataDir: Path,
    private val preferredPort: Int = DEFAULT_PORT,
    private val startupTimeout: Duration = Duration.ofSeconds(180),
    private val javaExecutable: Path = defaultJavaExecutable(),
) {
    var port: Int = preferredPort
        private set

    var managed: Boolean = false
        private set

    var serverVersion: String? = null
        private set

    private var process: Process? = null
    private val probeClient: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(2))
        .build()

    /** True when a live child or a reused external host is serving the API. */
    val isRunning: Boolean
        get() = (managed && process?.isAlive == true) || probe(port) != null

    /**
     * Starts the host or attaches to one already listening on [preferredPort].
     * Idempotent; returns the effective port.
     */
    fun ensureStarted(): Int {
        if (managed && process?.isAlive == true) return port
        if (!managed) {
            val existing = probe(port)
            if (existing != null) {
                serverVersion = existing
                return port
            }
        }

        val atPreferred = probe(preferredPort)
        if (atPreferred != null) {
            port = preferredPort
            managed = false
            serverVersion = atPreferred
            return port
        }

        if (!isPortFree(preferredPort)) {
            // Something else owns 4567. Suwayomi's mutex watches this exact port, so a
            // fallback port will abort at startup; report the conflict instead of hanging.
            throw PortConflictException(
                preferredPort,
                "Port $preferredPort is occupied by another process. Suwayomi-Server's " +
                    "instance mutex requires it, so the extension host cannot start. " +
                    "Free port $preferredPort (stop the other process) and retry.",
            )
        }

        Files.createDirectories(jarPath.toAbsolutePath().parent)
        Files.createDirectories(dataDir)
        writeServerConf(preferredPort)

        val logDir = dataDir.resolve("logs").also { Files.createDirectories(it) }
        val logFile = logDir.resolve("suwayomi-host.log")
        val command = listOf(
            javaExecutable.toString(),
            "-Dfile.encoding=UTF-8",
            "-jar",
            jarPath.toAbsolutePath().toString(),
        )

        val builder = ProcessBuilder(command)
            .directory(dataDir.toFile())
            .redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.appendTo(logFile.toFile()))

        val startedAt = System.nanoTime()
        val child = try {
            builder.start()
        } catch (e: Exception) {
            throw SourceHostException("Failed to launch Suwayomi host: ${e.message}", e)
        }
        process = child
        managed = true
        port = preferredPort

        try {
            awaitReady(child, preferredPort, startupTimeout, logFile)
        } catch (e: Exception) {
            stop()
            throw e
        }

        serverVersion = probe(preferredPort)
        return port
    }

    /** Stops the child process gracefully (SIGTERM/PowerShell-terminate), then forcefully. */
    fun stop() {
        val child = process ?: return
        if (!managed) return
        try {
            if (child.isAlive) {
                child.destroy()
                if (!child.waitFor(GRACEFUL_STOP_SECONDS, TimeUnit.SECONDS)) {
                    child.destroyForcibly()
                    child.waitFor(5, TimeUnit.SECONDS)
                }
            }
        } finally {
            process = null
            managed = false
        }
    }

    /** Reads the last lines of the host log; used in failure messages. */
    fun logTail(lines: Int = 40): String {
        val logFile = dataDir.resolve("logs").resolve("suwayomi-host.log")
        if (!Files.exists(logFile)) return "(no host log at $logFile)"
        return runCatching {
            Files.readAllLines(logFile).takeLast(lines).joinToString("\n")
        }.getOrDefault("(cannot read $logFile)")
    }

    private fun awaitReady(
        child: Process,
        targetPort: Int,
        timeout: Duration,
        logFile: Path,
    ) {
        val deadline = System.nanoTime() + timeout.toNanos()
        while (System.nanoTime() < deadline) {
            if (!child.isAlive) {
                val tail = logTail()
                if (tail.contains("MutexCheckFailed") || tail.contains("Another instance")) {
                    throw PortConflictException(
                        targetPort,
                        "Suwayomi aborted: another instance already owns 127.0.0.1:$targetPort. " +
                            "Stop it (or let Shiori reuse it) before starting a managed host.",
                    )
                }
                throw SourceHostException(
                    "Suwayomi host exited during startup (code=${child.exitValue()}). Log tail:\n$tail",
                )
            }

            if (probe(targetPort) != null) return
            Thread.sleep(400)
        }

        throw SourceHostException(
            "Suwayomi host did not become ready on port $targetPort within ${timeout.seconds}s. " +
                "Log: $logFile\nLog tail:\n${logTail()}",
        )
    }

    /**
     * Returns the Suwayomi version string when `http://127.0.0.1:<port>/api/v1/settings/about`
     * answers with a Suwayomi payload, else null.
     */
    fun probe(port: Int): String? {
        return try {
            val request = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:$port/api/v1/settings/about"))
                .timeout(Duration.ofSeconds(3))
                .GET()
                .build()
            val response = probeClient.send(request, HttpResponse.BodyHandlers.ofString())
            if (response.statusCode() != 200) return null
            val json = Json.parseToJsonElement(response.body()).jsonObject
            val name = json["name"]?.jsonPrimitive?.content
            if (name != "Suwayomi-Server") return null
            json["version"]?.jsonPrimitive?.content
        } catch (_: Exception) {
            null
        }
    }

    private fun isPortFree(port: Int): Boolean = try {
        ServerSocket().use { socket ->
            socket.reuseAddress = true
            socket.bind(InetSocketAddress("127.0.0.1", port))
        }
        true
    } catch (_: Exception) {
        false
    }

    /**
     * Writes the port into Suwayomi's HOCON config (`<dataDir>/server.conf`).
     * Preserves any pre-existing lines for other settings.
     *
     * Suwayomi locates its data directory through the platform app-dirs API
     * (`%LOCALAPPDATA%/Tachidesk` on Windows), not through the process working directory,
     * so [dataDir] must be that directory for the port override to take effect.
     */
    private fun writeServerConf(port: Int) {
        val confFile = dataDir.resolve("server.conf")
        val existing = if (Files.exists(confFile)) {
            Files.readAllLines(confFile).filterNot { it.trimStart().startsWith("server.port") }
        } else {
            emptyList()
        }
        val lines = buildList {
            addAll(existing)
            if (isNotEmpty() && last().isNotBlank()) add("")
            add("# Updated by Shiori extension host launcher")
            add("server.port = $port")
        }
        Files.write(confFile, lines)
    }

    companion object {
        const val DEFAULT_PORT = 4567
        private const val GRACEFUL_STOP_SECONDS = 20L

        fun defaultJavaExecutable(): Path {
            val exe = if (System.getProperty("os.name").orEmpty().lowercase().contains("win")) {
                "java.exe"
            } else {
                "java"
            }
            return Paths.get(System.getProperty("java.home"), "bin", exe)
        }

        /**
         * Suwayomi's own data directory (extensions, database, server.conf).
         *
         * It is resolved by Suwayomi through the platform app-dirs API and is **not** the
         * process working directory, so Shiori must target the same directory when it wants
         * to influence `server.port` or reuse installed extensions.
         */
        fun defaultDataDir(): Path {
            val os = System.getProperty("os.name").orEmpty().lowercase()
            val home = Paths.get(System.getProperty("user.home"))
            val base = when {
                os.contains("win") ->
                    System.getenv("LOCALAPPDATA")?.takeIf { it.isNotBlank() }?.let { Paths.get(it) }
                        ?: home.resolve("AppData").resolve("Local")
                os.contains("mac") || os.contains("darwin") ->
                    home.resolve("Library").resolve("Application Support")
                else ->
                    System.getenv("XDG_DATA_HOME")?.takeIf { it.isNotBlank() }?.let { Paths.get(it) }
                        ?: home.resolve(".local").resolve("share")
            }
            return base.resolve("Tachidesk")
        }

        /**
         * Locates the Suwayomi fat jar without hard-coding a machine path:
         *   1. `-Dshiori.suwayomi.jar=<path>`
         *   2. `SHIORI_SUWAYOMI_JAR` environment variable
         *   3. `%APPDATA%/Shiori/suwayomi/suwayomi.jar` (the distribution layout)
         *   4. `<cwd>/vendor/suwayomi/suwayomi.jar` for in-repo development
         */
        fun locateJar(): Path {
            System.getProperty("shiori.suwayomi.jar")
                ?.takeIf { it.isNotBlank() }
                ?.let { return Paths.get(it) }
            System.getenv("SHIORI_SUWAYOMI_JAR")
                ?.takeIf { it.isNotBlank() }
                ?.let { return Paths.get(it) }

            val dataDir = runCatching { appDataShioriDir() }.getOrNull()
            if (dataDir != null) {
                val candidate = dataDir.resolve("suwayomi").resolve("suwayomi.jar")
                if (Files.isRegularFile(candidate)) return candidate
            }

            val repoCandidate = Paths.get("vendor", "suwayomi", "suwayomi.jar")
            if (Files.isRegularFile(repoCandidate)) return repoCandidate.toAbsolutePath()

            throw SourceHostException(
                "Suwayomi jar not found. Set SHIORI_SUWAYOMI_JAR or copy suwayomi.jar to " +
                    "%APPDATA%/Shiori/suwayomi/suwayomi.jar.",
            )
        }

        private fun appDataShioriDir(): Path {
            val os = System.getProperty("os.name").orEmpty().lowercase()
            val home = Paths.get(System.getProperty("user.home"))
            return when {
                os.contains("win") ->
                    System.getenv("APPDATA")?.takeIf { it.isNotBlank() }?.let { Paths.get(it) }
                        ?: home.resolve("AppData").resolve("Roaming")
                os.contains("mac") || os.contains("darwin") ->
                    home.resolve("Library").resolve("Application Support")
                else ->
                    System.getenv("XDG_DATA_HOME")?.takeIf { it.isNotBlank() }?.let { Paths.get(it) }
                        ?: home.resolve(".local").resolve("share")
            }.resolve("Shiori")
        }
    }
}
