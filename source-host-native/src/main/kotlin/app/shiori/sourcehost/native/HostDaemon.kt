package app.shiori.sourcehost.native

import app.shiori.sourcehost.ipc.HostLauncher
import app.shiori.sourcehost.ipc.WireCodec
import app.shiori.sourcehost.ipc.WireFrames
import app.shiori.sourcehost.ipc.WireRequest
import app.shiori.sourcehost.ipc.WireResponse
import app.shiori.sourcehost.ipc.optionalString
import app.shiori.sourcehost.ipc.optionalStringList
import app.shiori.sourcehost.ipc.requireInt
import app.shiori.sourcehost.ipc.requireString
import app.shiori.sourcehost.api.SourceHostException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * Out-of-process host entry point (ADR-0005 / T6R).
 *
 * Started by `RemoteSourceHost` with:
 *   - `-Dsuwayomi.tachidesk.config.server.rootDir=<data dir>` (AndroidCompat data redirect)
 *   - `--data-dir <dir>` / `--extensions-dir <dir>`
 *
 * Protocol: one framed JSON request -> one framed JSON response on stdin/stdout (see WireFrames).
 * **stdout is the protocol channel** — any diagnostic output goes to stderr, and stdout itself is
 * redirected to stderr before the AndroidCompat runtime boots so no library can corrupt the stream.
 */
fun main(args: Array<String>) {
    val protocolOut = DataOutputStream(FileDescriptorOut.buffered())
    val protocolIn = DataInputStream(FileDescriptorIn.buffered())

    // Capture before redirecting: everything else in this JVM (AndroidCompat, logback, extensions)
    // must never write to the real stdout again.
    System.setOut(java.io.PrintStream(java.io.FileOutputStream(java.io.FileDescriptor.err), true))

    val cli = parseArgs(args)
    val dataDir = cli["data-dir"]
        ?: System.getenv("SHIORI_HOST_DATA_DIR")?.takeIf { it.isNotBlank() }
        ?: run {
            System.err.println("SHIORI_HOST_FATAL: --data-dir / SHIORI_HOST_DATA_DIR is required")
            kotlin.system.exitProcess(2)
        }
    val extensionsDir = cli["extensions-dir"]
        ?: System.getenv("SHIORI_HOST_EXTENSIONS_DIR")?.takeIf { it.isNotBlank() }
        ?: ExtensionLoader.defaultExtensionsDir().toString()

    val dataPath = Paths.get(dataDir).toAbsolutePath().normalize()
    Files.createDirectories(dataPath)

    // Authoritative redirect for AppDirs -> Tachidesk. Keeping the platform directory untouched is
    // a T6R acceptance criterion, so this happens before AndroidCompatRuntime.start().
    System.setProperty(HostLauncher.ANDROIDCOMPAT_ROOT_PROPERTY, dataPath.toString())

    System.err.println(
        "SHIORI_HOST_START pid=${ProcessHandle.current().pid()} dataDir=$dataPath " +
            "extensionsDir=$extensionsDir rootProperty=$dataPath",
    )

    val host = NativeSourceHost(Paths.get(extensionsDir), AndroidCompatRuntime(dataPath))
    val server = HostServer(host)

    try {
        kotlinx.coroutines.runBlocking { server.serve(protocolIn, protocolOut) }
    } catch (t: Throwable) {
        System.err.println("SHIORI_HOST_FATAL: ${t::class.java.simpleName}: ${t.message}")
        t.printStackTrace(System.err)
        kotlin.system.exitProcess(3)
    } finally {
        runCatching { host.close() }
        System.err.println("SHIORI_HOST_STOP pid=${ProcessHandle.current().pid()}")
    }
}

private fun parseArgs(args: Array<String>): Map<String, String> {
    val result = LinkedHashMap<String, String>()
    var i = 0
    while (i < args.size) {
        val arg = args[i]
        if (arg.startsWith("--") && i + 1 < args.size) {
            result[arg.removePrefix("--")] = args[i + 1]
            i += 2
        } else {
            i += 1
        }
    }
    return result
}

/**
 * Request dispatcher. One request at a time; `fetchImage` answers with a binary frame.
 */
class HostServer(private val host: NativeSourceHost) {

    suspend fun serve(input: DataInputStream, output: DataOutputStream) {
        while (true) {
            val request = try {
                WireFrames.readRequest(input)
            } catch (e: Throwable) {
                writeError(output, 0, e)
                return
            } ?: return

            try {
                when (request.method) {
                    "hostInfo" -> writeResult(output, request.id, WireCodec.hostInfoToJson(host.hostInfo()))
                    "listSources" -> writeResult(
                        output,
                        request.id,
                        buildJsonArray { host.listSources().forEach { add(WireCodec.sourceDtoToJson(it)) } },
                    )
                    "diagnostics" -> writeResult(
                        output,
                        request.id,
                        buildJsonObject {
                            put("failures", jsonArrayOfStrings(host.loadFailures()))
                            put("duplicates", jsonArrayOfStrings(host.loadDuplicates()))
                        },
                    )
                    // T22: extension inventory + install/uninstall. Both mutate the extension
                    // directory in this process and hot-reload; no process restart is involved.
                    "installedExtensions" -> writeResult(
                        output,
                        request.id,
                        buildJsonArray {
                            host.installedExtensions().forEach {
                                add(WireCodec.installedExtensionToJson(it))
                            }
                        },
                    )
                    "installExtension" -> writeResult(
                        output,
                        request.id,
                        WireCodec.installResultToJson(
                            host.installExtension(request.params.requireString("filePath")),
                        ),
                    )
                    "uninstallExtension" -> writeResult(
                        output,
                        request.id,
                        WireCodec.uninstallResultToJson(
                            host.uninstallExtension(request.params.requireString("packageName")),
                        ),
                    )
                    // T23: extension-specific settings (PreferenceScreen -> DTO, real values).
                    "extensionPreferences" -> writeResult(
                        output,
                        request.id,
                        WireCodec.extensionPreferenceScreenToJson(
                            host.extensionPreferences(request.params.requireString("sourceId")),
                        ),
                    )
                    "setExtensionPreference" -> writeResult(
                        output,
                        request.id,
                        WireCodec.extensionPreferenceUpdateToJson(
                            host.setExtensionPreference(
                                sourceId = request.params.requireString("sourceId"),
                                key = request.params.requireString("key"),
                                value = request.params.optionalString("value"),
                                values = request.params.optionalStringList("values"),
                            ),
                        ),
                    )
                    "popular" -> writeResult(
                        output,
                        request.id,
                        WireCodec.mangaPageToJson(
                            host.popular(request.params.requireString("sourceId"), request.params.requireInt("page")),
                        ),
                    )
                    "latest" -> writeResult(
                        output,
                        request.id,
                        WireCodec.mangaPageToJson(
                            host.latest(request.params.requireString("sourceId"), request.params.requireInt("page")),
                        ),
                    )
                    "search" -> writeResult(
                        output,
                        request.id,
                        WireCodec.mangaPageToJson(
                            host.search(
                                request.params.requireString("sourceId"),
                                request.params.requireString("query"),
                                null,
                                request.params.requireInt("page"),
                            ),
                        ),
                    )
                    "mangaDetails" -> writeResult(
                        output,
                        request.id,
                        WireCodec.mangaDtoToJson(
                            host.mangaDetails(
                                request.params.requireString("sourceId"),
                                request.params.requireString("url"),
                            ),
                        ),
                    )
                    "chapterList" -> writeResult(
                        output,
                        request.id,
                        buildJsonArray {
                            host.chapterList(
                                request.params.requireString("sourceId"),
                                request.params.requireString("mangaUrl"),
                            ).forEach { add(WireCodec.chapterDtoToJson(it)) }
                        },
                    )
                    "pageList" -> writeResult(
                        output,
                        request.id,
                        buildJsonArray {
                            host.pageList(
                                request.params.requireString("sourceId"),
                                request.params.requireString("chapterUrl"),
                            ).forEach { add(WireCodec.pageDtoToJson(it)) }
                        },
                    )
                    "fetchImage" -> {
                        val payload = host.fetchImage(
                            request.params.requireString("sourceId"),
                            request.params.requireString("pageUrl"),
                        )
                        WireFrames.writeResponse(
                            output,
                            WireResponse(
                                id = request.id,
                                ok = true,
                                result = buildJsonObject {
                                    put("contentType", payload.contentType)
                                    put("size", payload.size)
                                },
                            ),
                            binary = payload.bytes,
                        )
                    }
                    "shutdown" -> {
                        writeResult(output, request.id, JsonPrimitive("bye"))
                        return
                    }
                    else -> writeResult(
                        output,
                        request.id,
                        JsonPrimitive(""),
                        errorType = "UnknownMethod",
                        error = "unknown method '${request.method}'",
                    )
                }
            } catch (e: Throwable) {
                writeError(output, request.id, e)
            }
        }
    }

    private fun writeResult(
        output: DataOutputStream,
        id: Long,
        result: kotlinx.serialization.json.JsonElement,
        errorType: String? = null,
        error: String? = null,
    ) {
        WireFrames.writeResponse(
            output,
            WireResponse(
                id = id,
                ok = error == null,
                result = if (error == null) result else null,
                errorType = errorType,
                error = error,
            ),
        )
    }

    private fun writeError(output: DataOutputStream, id: Long, error: Throwable) {
        val root = generateSequence(error) { it.cause }.last()
        WireFrames.writeResponse(
            output,
            WireResponse(
                id = id,
                ok = false,
                errorType = error::class.java.simpleName,
                error = buildString {
                    append(error.message ?: error::class.java.simpleName)
                    if (root !== error) append(" (root: ${root::class.java.simpleName}: ${root.message})")
                },
            ),
        )
    }

    private fun jsonArrayOfStrings(values: List<String>): JsonArray =
        buildJsonArray { values.forEach { add(JsonPrimitive(it)) } }
}

// FileDescriptor access kept in one place; stdout is replaced immediately after these are opened.
private val FileDescriptorOut get() = java.io.FileOutputStream(java.io.FileDescriptor.out)
private val FileDescriptorIn get() = java.io.FileInputStream(java.io.FileDescriptor.`in`)

private fun java.io.OutputStream.buffered(): java.io.BufferedOutputStream =
    java.io.BufferedOutputStream(this, 64 * 1024)

private fun java.io.InputStream.buffered(): java.io.BufferedInputStream =
    java.io.BufferedInputStream(this, 64 * 1024)

@Suppress("unused")
private fun Path.display(): String = toAbsolutePath().toString()

@Suppress("unused")
private fun hostError(message: String): Nothing = throw SourceHostException(message)
