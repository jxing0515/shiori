package app.shiori.engine.server

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.zip.GZIPInputStream

/**
 * One repository index, already resolved to the payload that actually listed the extensions.
 *
 * [requestedUrl] is what the user typed (a legacy `index.min.json`, a `repo.json`, an `index.pb`…);
 * [indexUrl] is the URL that served this list. Upstream Komikku follows the same chain:
 * legacy array index → `repo.json` → `index_v2` (`index.pb`). Keeping both lets a saved store be
 * re-resolved even after the repository moves its canonical index.
 */
internal data class RepositorySnapshot(
    val requestedUrl: String,
    val indexUrl: String,
    val name: String,
    val badgeLabel: String,
    val signingKey: String,
    val contactWebsite: String,
    val contactDiscord: String?,
    val isLegacy: Boolean,
    /** `json`, `protobuf` or `legacy-json` — shown in the UI so "why is my repo a stub" is visible. */
    val format: String,
    val extensions: List<WireRepositoryExtension>,
)

/**
 * T76/T87: extension repository client.
 *
 * Upstream Komikku lets the user add several repositories and install extensions from their
 * indexes. T76 read one JSON index; T87 adds what upstream actually serves today:
 *
 *  - **`index.pb` (protobuf, usually gzip-compressed)** — Keiyoushi's real catalogue lives here.
 *    kotlinx-serialization-protobuf is not in this machine's offline Gradle cache, so the wire
 *    format is decoded by a small, strict protobuf reader below (varint / length-delimited only).
 *  - **legacy JSON arrays** (`index.min.json`): the array only carries extension rows, so the store
 *    name / signing key come from the sibling `repo.json`; when that file has `index_v2` (as
 *    Keiyoushi does) this class follows it and reads the protobuf catalogue instead of the stub.
 *  - **modern JSON stores** (`{name, extensionList:{extensions:[…]}}` or `{extensions:[…]}`),
 *    including an external `extensionListUrl`.
 *
 * Guardrails (unchanged from T76 unless noted):
 *  - http(s) only, 15s connect / 90s download timeout;
 *  - index capped at 8 MiB on the wire and 32 MiB after gzip decompression (a zip bomb must not
 *    become an OOM); apk capped at 80 MiB;
 *  - unresolvable payloads are `repository_invalid`, an empty catalogue is `repository_empty`, a
 *    network failure is `repository_unreachable` — a parse failure is never reported as "no
 *    extensions";
 *  - only the host's own installer writes extension files: this class downloads into the engine's
 *    cache directory and deletes the file after the host has copied it.
 */
internal class ExtensionRepository(
    private val cacheDir: Path,
) {
    private val http: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(15))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build()

    /**
     * Reads [url] and returns the repository it describes, following `index.min.json` →
     * `repo.json` → `index_v2` when that is how the repository publishes its catalogue.
     */
    fun fetch(url: String): RepositorySnapshot {
        val requested = requireHttpUri(url).toString()
        return fetchResolved(requested, requested, depth = 0)
    }

    /** Downloads [url] into the cache and returns the temp file (caller deletes it). */
    fun downloadApk(url: String): Path {
        val uri = requireHttpUri(url)
        Files.createDirectories(cacheDir)
        // Keep the downloaded suffix: the host distinguishes jar-target extensions from apk ones.
        val suffix = if (uri.path?.endsWith(".jar", ignoreCase = true) == true) ".jar" else ".apk"
        // Keep the *served* file name, in a unique directory. A jar without Tachiyomi manifest
        // metadata is identified by its file name (`tachiyomi-<lang>.<pkg>-v<version>.jar`); a
        // random temp name would make the host install it as package "extension" with a numeric
        // version, so upgrades and the catalogue's installed-version lookup would both break.
        val servedName = uri.path?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "extension$suffix"
        val safeName = servedName.replace(Regex("[^A-Za-z0-9._()-]"), "_").take(120)
        val directory = Files.createTempDirectory(cacheDir, "download-")
        val target = directory.resolve(
            if (safeName.endsWith(suffix, ignoreCase = true)) safeName else safeName + suffix,
        )
        Files.createFile(target)
        val request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(90))
            .header("User-Agent", "Shiori/engine")
            .GET().build()
        val response = runCatching { http.send(request, HttpResponse.BodyHandlers.ofFile(target)) }
            .getOrElse { cause ->
                Files.deleteIfExists(target)
                Files.deleteIfExists(directory)
                throw HttpError(502, "download_failed", "下载扩展失败：${cause.message ?: cause::class.java.simpleName}")
            }
        if (response.statusCode() !in 200..299) {
            Files.deleteIfExists(target)
            Files.deleteIfExists(directory)
            throw HttpError(502, "download_failed", "下载扩展失败：HTTP ${response.statusCode()}")
        }
        val size = Files.size(target)
        if (size <= 0L || size > MAX_APK_BYTES) {
            Files.deleteIfExists(target)
            Files.deleteIfExists(directory)
            throw HttpError(502, "download_failed", "下载的扩展大小异常（$size 字节）")
        }
        return target
    }

    // --- resolution chain ---------------------------------------------------------------

    private fun fetchResolved(inputUrl: String, requestedUrl: String, depth: Int): RepositorySnapshot {
        if (depth > MAX_HOPS) {
            throw HttpError(502, "repository_invalid", "仓库索引跳转超过 $MAX_HOPS 层，已停止（可能是循环引用）")
        }
        val uri = requireHttpUri(inputUrl)
        val payload = download(uri, MAX_INDEX_BYTES, "索引")
        if (payload.isEmpty()) {
            throw HttpError(502, "repository_invalid", "仓库索引是空文件：$inputUrl")
        }
        val first = payload.firstNonWhitespace()
        return when (first) {
            '['.code.toByte() -> fromLegacyArray(uri, payload, requestedUrl, depth)
            '{'.code.toByte() -> fromJsonStore(uri, payload, requestedUrl, depth)
            else -> fromProtobuf(uri, payload, requestedUrl)
        }
    }

    /**
     * A legacy `index.min.json`: entries only. Store metadata comes from the sibling `repo.json`;
     * if that file advertises `index_v2`, the real catalogue lives there (Keiyoushi today) and this
     * delegates instead of returning the stub rows.
     */
    private fun fromLegacyArray(
        uri: URI,
        payload: ByteArray,
        requestedUrl: String,
        depth: Int,
    ): RepositorySnapshot {
        val entries = parseLegacyJsonEntries(payload, uri)
        val repoJsonUrl = sibling(uri, "repo.json")
        if (repoJsonUrl != null) {
            // The sibling `repo.json` carries the store metadata and, for Keiyoushi, `index_v2`
            // pointing at the real `index.pb`. It is a full store document in its own right, so it
            // is resolved through the same chain instead of being special-cased here.
            val resolved = runCatching { fetchResolved(repoJsonUrl, requestedUrl, depth + 1) }
            resolved.getOrNull()?.let { return it }
            if (entries.isEmpty()) {
                throw (resolved.exceptionOrNull() as? HttpError)
                    ?: HttpError(502, "repository_invalid", "仓库的 repo.json 无法解析：$repoJsonUrl")
            }
        }
        // No repo.json (T76-era repositories, loopback fixtures): still list the array rather than
        // refusing a repository that demonstrably serves entries. Documented in T87 §5.
        return snapshot(
            requestedUrl = requestedUrl,
            indexUrl = uri.toString(),
            name = uri.host ?: "扩展仓库",
            badgeLabel = "",
            signingKey = "",
            website = "",
            discord = null,
            isLegacy = true,
            format = "legacy-json",
            entries = entries,
        )
    }

    private fun fromJsonStore(
        uri: URI,
        payload: ByteArray,
        requestedUrl: String,
        depth: Int,
    ): RepositorySnapshot {
        val root = parseJsonObject(payload, uri)
        // Legacy repo.json first: it has `meta` and may advertise a v2 index.
        val meta = root["meta"] as? JsonObject
        if (meta != null) {
            root.string("index_v2")?.let { return fetchResolved(it, requestedUrl, depth + 1) }
            val sub = sibling(uri, "index.min.json")
            val entries = if (sub != null) {
                runCatching { parseLegacyJsonEntries(download(requireHttpUri(sub), MAX_INDEX_BYTES, "索引"), requireHttpUri(sub)) }
                    .getOrElse { emptyList() }
            } else {
                emptyList()
            }
            return snapshot(
                requestedUrl = requestedUrl,
                indexUrl = uri.toString(),
                name = meta.string("name") ?: uri.host ?: "扩展仓库",
                badgeLabel = meta.string("shortName") ?: meta.string("name") ?: "",
                signingKey = meta.string("signingKeyFingerprint") ?: "",
                website = meta.string("website") ?: "",
                discord = null,
                isLegacy = true,
                format = "legacy-json",
                entries = entries,
            )
        }
        root.string("index_v2")?.let { return fetchResolved(it, requestedUrl, depth + 1) }

        val modern = root["extensionList"] as? JsonObject
        val entries = when {
            modern != null -> parseModernJsonEntries(modern["extensions"], uri, requireRelative = false)
            root["extensions"] is JsonArray -> parseModernJsonEntries(root["extensions"], uri, requireRelative = true)
            else -> emptyList()
        }
        if (entries.isNotEmpty()) {
            return snapshot(
                requestedUrl = requestedUrl,
                indexUrl = uri.toString(),
                name = root.string("name") ?: uri.host ?: "扩展仓库",
                badgeLabel = root.string("badgeLabel") ?: "",
                signingKey = root.string("signingKey") ?: "",
                website = (root["contact"] as? JsonObject)?.string("website") ?: "",
                discord = (root["contact"] as? JsonObject)?.string("discord"),
                isLegacy = false,
                format = "json",
                entries = entries,
            )
        }

        val listUrl = root.string("extensionListUrl") ?: root.string("extensionListURL")
        if (listUrl != null) {
            val resolved = resolveUrl(uri, listUrl)
                ?: throw HttpError(502, "repository_invalid", "仓库的 extensionListUrl 无效：$listUrl")
            val listed = parseExtensionListPayload(requireHttpUri(resolved), resolved)
            if (listed.isEmpty()) {
                throw HttpError(502, "repository_empty", "仓库索引里没有扩展条目")
            }
            return snapshot(
                requestedUrl = requestedUrl,
                indexUrl = resolved,
                name = root.string("name") ?: uri.host ?: "扩展仓库",
                badgeLabel = root.string("badgeLabel") ?: "",
                signingKey = root.string("signingKey") ?: "",
                website = (root["contact"] as? JsonObject)?.string("website") ?: "",
                discord = (root["contact"] as? JsonObject)?.string("discord"),
                isLegacy = false,
                format = "json",
                entries = listed,
            )
        }

        // `{}` / `{"name":"…"}`: valid JSON but not an index. T76 reported this as "empty", keep it.
        throw HttpError(502, "repository_empty", "仓库索引里没有扩展条目（支持 index.pb、index.min.json、repo.json 或 extensionList 格式）")
    }

    private fun fromProtobuf(
        uri: URI,
        payload: ByteArray,
        requestedUrl: String,
    ): RepositorySnapshot {
        val store = try {
            ProtobufStore.parse(payload)
        } catch (cause: IllegalArgumentException) {
            throw HttpError(
                502,
                "repository_invalid",
                "仓库索引既不是 JSON 也无法按 index.pb 解析：${cause.message ?: "格式不支持"}",
            )
        }
        val inline = store.extensionList
        val entries = when {
            inline != null -> inline.mapNotNull(::protobufEntry)
            !store.extensionListUrl.isNullOrBlank() -> {
                val resolved = resolveUrl(uri, store.extensionListUrl)
                    ?: throw HttpError(502, "repository_invalid", "仓库的 extensionListUrl 无效：${store.extensionListUrl}")
                parseExtensionListPayload(requireHttpUri(resolved), resolved)
            }
            else -> emptyList()
        }
        if (entries.isEmpty()) {
            throw HttpError(502, "repository_empty", "仓库索引里没有扩展条目")
        }
        return RepositorySnapshot(
            requestedUrl = requestedUrl,
            indexUrl = uri.toString(),
            name = store.name.ifBlank { uri.host ?: "扩展仓库" },
            badgeLabel = store.badgeLabel,
            signingKey = store.signingKey,
            contactWebsite = store.website,
            contactDiscord = store.discord,
            isLegacy = false,
            format = "protobuf",
            extensions = entries,
        )
    }

    /** `extensionListUrl` may serve the modern JSON list or the protobuf `ExtensionList` message. */
    private fun parseExtensionListPayload(uri: URI, displayUrl: String): List<WireRepositoryExtension> {
        val payload = download(uri, MAX_INDEX_BYTES, "扩展列表")
        if (payload.isEmpty()) {
            throw HttpError(502, "repository_invalid", "扩展列表是空文件：$displayUrl")
        }
        if (payload.firstNonWhitespace() != '{'.code.toByte()) {
            val parsed = try {
                ProtobufStore.parseExtensionList(payload)
            } catch (cause: IllegalArgumentException) {
                throw HttpError(502, "repository_invalid", "扩展列表既不是 JSON 也不是 protobuf：${cause.message ?: "格式不支持"}")
            }
            return parsed.mapNotNull(::protobufEntry)
        }
        val root = parseJsonObject(payload, uri)
        val list = root["extensions"] ?: (root["extensionList"] as? JsonObject)?.get("extensions")
        return parseModernJsonEntries(list, uri, requireRelative = false)
    }

    // --- JSON entries ---------------------------------------------------------------------

    private fun parseLegacyJsonEntries(payload: ByteArray, base: URI): List<WireRepositoryExtension> {
        val root = runCatching { Json.parseToJsonElement(String(payload, UTF_8)) }
            .getOrElse { throw HttpError(502, "repository_invalid", "仓库索引不是合法 JSON：${it.message ?: "解析失败"}") }
        val rows = when (root) {
            is JsonArray -> root
            is JsonObject -> (root["extensions"] as? JsonArray) ?: JsonArray(emptyList())
            else -> JsonArray(emptyList())
        }
        return rows.mapNotNull { row ->
            (row as? JsonObject)?.let { legacyEntry(it, base) }
        }
    }

    private fun parseModernJsonEntries(
        node: JsonElement?,
        base: URI,
        requireRelative: Boolean,
    ): List<WireRepositoryExtension> {
        val rows = node as? JsonArray ?: return emptyList()
        return rows.mapNotNull { row ->
            (row as? JsonObject)?.let { modernEntry(it, base, requireRelative) }
        }
    }

    /**
     * Legacy `index.min.json` row: `{name, pkg, apk, lang, code, version}`; upstream serves the apk
     * under `<store>/apk/<apk>`.
     */
    private fun legacyEntry(row: JsonObject, base: URI): WireRepositoryExtension? {
        val pkg = row.string("pkg") ?: row.string("packageName") ?: return null
        val apk = row.string("apk") ?: return null
        val apkUrl = legacyApkUrl(base, apk) ?: return null
        return WireRepositoryExtension(
            // Legacy indexes prefix every name with "Tachiyomi: "; upstream strips it for display.
            name = row.string("name")?.removePrefix("Tachiyomi: ") ?: pkg,
            packageName = pkg,
            versionName = row.string("version") ?: row.string("versionName") ?: "?",
            versionCode = row.long("code") ?: row.long("versionCode") ?: 0L,
            lang = row.string("lang") ?: row.string("language") ?: "",
            apkUrl = apkUrl,
        )
    }

    /**
     * Modern row (`{packageName, resources:{apkUrl}, versionCode, sources:[{language}]}`) and the
     * T76 fixture shape (`{pkg, apk, version, code}`): relative paths resolve against the index URL
     * (or its `apk/` directory for legacy rows).
     */
    private fun modernEntry(row: JsonObject, base: URI, requireRelative: Boolean): WireRepositoryExtension? {
        val pkg = row.string("packageName") ?: row.string("pkg") ?: return null
        val resources = row["resources"] as? JsonObject
        val apk = resources?.string("apkUrl") ?: row.string("apk") ?: return null
        val apkUrl = when {
            apk.startsWith("http://") || apk.startsWith("https://") -> apk
            requireRelative -> resolveUrl(base.resolve("."), apk)
            else -> resolveUrl(base, apk)
        } ?: return null
        val language = row.string("lang") ?: row.string("language") ?: languagesOf(row["sources"])
        return WireRepositoryExtension(
            name = row.string("name") ?: pkg,
            packageName = pkg,
            versionName = row.string("versionName") ?: row.string("version") ?: "?",
            versionCode = row.long("versionCode") ?: row.long("code") ?: 0L,
            lang = language,
            apkUrl = apkUrl,
        )
    }

    private fun languagesOf(node: JsonElement?): String {
        val rows = (node as? JsonArray)?.mapNotNull { it as? JsonObject } ?: return ""
        val langs = rows.mapNotNull { it.string("language") ?: it.string("lang") }
            .filter { it.isNotBlank() }
            .toSet()
        return when (langs.size) {
            1 -> langs.first()
            0 -> ""
            else -> "all"
        }
    }

    private fun legacyApkUrl(base: URI, apk: String): String? {
        val trimmed = apk.trim()
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) return trimmed
        val relative = if (trimmed.startsWith("apk/")) trimmed else "apk/$trimmed"
        return resolveUrl(base.resolve("."), relative)
    }

    // --- protobuf entries ----------------------------------------------------------------

    private fun protobufEntry(extension: ProtobufStore.Extension): WireRepositoryExtension? {
        if (extension.packageName.isBlank() || extension.apkUrl.isBlank()) return null
        return WireRepositoryExtension(
            name = extension.name.ifBlank { extension.packageName },
            packageName = extension.packageName,
            versionName = extension.versionName.ifBlank { "?" },
            versionCode = extension.versionCode,
            lang = extension.lang,
            apkUrl = extension.apkUrl,
        )
    }

    // --- payload plumbing -----------------------------------------------------------------

    private fun parseJsonObject(payload: ByteArray, uri: URI): JsonObject {
        val root = runCatching { Json.parseToJsonElement(String(payload, UTF_8)) }
            .getOrElse { throw HttpError(502, "repository_invalid", "仓库索引不是合法 JSON：${it.message ?: "解析失败"}") }
        return root as? JsonObject
            ?: throw HttpError(502, "repository_invalid", "仓库索引不是 JSON 对象：$uri")
    }

    /**
     * One HTTP GET with both wire and decoded size caps. GitHub serves `index.pb` gzip-compressed
     * with `Content-Type: application/octet-stream`, so the gzip magic is checked instead of
     * trusting headers.
     */
    private fun download(uri: URI, limit: Long, what: String): ByteArray {
        val request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(30))
            .header("User-Agent", "Shiori/engine")
            .header("Accept", "application/json, application/octet-stream, */*")
            .GET().build()
        val response = runCatching { http.send(request, HttpResponse.BodyHandlers.ofInputStream()) }
            .getOrElse { cause ->
                throw HttpError(502, "repository_unreachable", "无法读取$what：${cause.message ?: cause::class.java.simpleName}")
            }
        if (response.statusCode() !in 200..299) {
            runCatching { response.body().close() }
            throw HttpError(502, "repository_unreachable", "无法读取$what：HTTP ${response.statusCode()}")
        }
        val raw = response.body().use { readLimited(it, limit, what) }
        if (raw.size < 2 || raw[0] != 0x1f.toByte() || raw[1] != 0x8b.toByte()) return raw
        val decoded = runCatching {
            GZIPInputStream(raw.inputStream()).use { readLimited(it, MAX_DECODED_BYTES, "$what（解压后）") }
        }.getOrElse { cause ->
            if (cause is HttpError) throw cause
            throw HttpError(502, "repository_invalid", "$what 的 gzip 解压失败：${cause.message ?: "数据损坏"}")
        }
        return decoded
    }

    private fun readLimited(stream: InputStream, limit: Long, what: String): ByteArray {
        val out = ByteArrayOutputStream(64 * 1024)
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val read = stream.read(buffer)
            if (read < 0) break
            total += read
            if (total > limit) {
                throw HttpError(502, "repository_too_large", "${what}超过 ${limit / 1024 / 1024} MiB")
            }
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private fun ByteArray.firstNonWhitespace(): Byte =
        firstOrNull { it != ' '.code.toByte() && it != '\n'.code.toByte() && it != '\r'.code.toByte() && it != '\t'.code.toByte() }
            ?: 0

    /** `https://host/a/b/index.min.json` → `https://host/a/b/<name>`. */
    private fun sibling(uri: URI, name: String): String? = runCatching {
        val path = uri.path ?: return null
        val parent = path.substring(0, path.lastIndexOf('/') + 1)
        URI(uri.scheme, uri.authority, parent + name, null, null).toString()
    }.getOrNull()

    private fun resolveUrl(base: URI, ref: String): String? = runCatching {
        base.resolve(ref.trim()).toString()
    }.getOrNull()

    private fun requireHttpUri(raw: String): URI {
        val uri = runCatching { URI.create(raw.trim()) }.getOrNull()
            ?: throw HttpError(400, "bad_parameter", "仓库地址无效：$raw")
        if (uri.scheme !in setOf("http", "https") || uri.host.isNullOrBlank()) {
            throw HttpError(400, "bad_parameter", "仓库地址必须是 http(s)：$raw")
        }
        return uri
    }

    private fun snapshot(
        requestedUrl: String,
        indexUrl: String,
        name: String,
        badgeLabel: String,
        signingKey: String,
        website: String,
        discord: String?,
        isLegacy: Boolean,
        format: String,
        entries: List<WireRepositoryExtension>,
    ): RepositorySnapshot {
        if (entries.isEmpty()) {
            throw HttpError(502, "repository_empty", "仓库索引里没有扩展条目（支持 index.pb、index.min.json、repo.json 或 extensionList 格式）")
        }
        return RepositorySnapshot(
            requestedUrl = requestedUrl,
            indexUrl = indexUrl,
            name = name,
            badgeLabel = badgeLabel,
            signingKey = signingKey,
            contactWebsite = website,
            contactDiscord = discord,
            isLegacy = isLegacy,
            format = format,
            extensions = entries,
        )
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    private fun JsonObject.long(key: String): Long? =
        (this[key] as? JsonPrimitive)?.let { it.longOrNull ?: it.intOrNull?.toLong() }

    companion object {
        const val DEFAULT_INDEX_URL: String =
            "https://raw.githubusercontent.com/keiyoushi/extensions/repo/index.min.json"

        private const val MAX_HOPS = 4
        private const val MAX_INDEX_BYTES = 8L * 1024 * 1024
        private const val MAX_DECODED_BYTES = 32L * 1024 * 1024
        private const val MAX_APK_BYTES = 80L * 1024 * 1024
    }
}

/**
 * The slice of the upstream `index.pb` schema Shiori needs, decoded by hand.
 *
 * `NetworkExtensionStore` (mihon.data.extension.model) as served by Keiyoushi:
 *
 * ```
 * message ExtensionStore {
 *   string name = 1;
 *   string badge_label = 2;
 *   string signing_key = 3;
 *   Contact contact = 4;            // 1 website, 2 discord
 *   ExtensionList extension_list = 101;
 *   string extension_list_url = 102;
 * }
 * message ExtensionList { repeated Extension extensions = 1; }
 * message Extension {
 *   string name = 1; string package_name = 2;
 *   Resources resources = 3;        // 1 apk_url, 2 icon_url
 *   string extension_lib = 4; int64 version_code = 5; string version_name = 6;
 *   ContentWarning content_warning = 7;
 *   repeated Source sources = 8;    // 1 id, 2 name, 3 language, 4 home_url
 * }
 * ```
 *
 * Unknown fields are skipped by wire type, so a newer schema cannot break the reader; a truncated
 * or malformed payload raises [IllegalArgumentException], never a half-parsed list.
 */
internal object ProtobufStore {

    data class Store(
        val name: String = "",
        val badgeLabel: String = "",
        val signingKey: String = "",
        val website: String = "",
        val discord: String? = null,
        val extensionList: List<Extension>? = null,
        val extensionListUrl: String? = null,
    )

    data class Extension(
        val name: String = "",
        val packageName: String = "",
        val apkUrl: String = "",
        val versionCode: Long = 0L,
        val versionName: String = "",
        val lang: String = "",
    )

    fun parse(bytes: ByteArray): Store {
        var name = ""
        var badgeLabel = ""
        var signingKey = ""
        var website = ""
        var discord: String? = null
        var list: List<Extension>? = null
        var listUrl: String? = null
        val reader = ProtoReader(bytes)
        while (reader.hasMore()) {
            val tag = reader.readTag()
            val field = tag ushr 3
            val wire = tag and 0x07
            when (field) {
                1 -> if (wire == WIRE_BYTES) name = reader.readString() else reader.skip(wire)
                2 -> if (wire == WIRE_BYTES) badgeLabel = reader.readString() else reader.skip(wire)
                3 -> if (wire == WIRE_BYTES) signingKey = reader.readString() else reader.skip(wire)
                4 -> if (wire == WIRE_BYTES) {
                    val contact = ProtoReader(reader.readBytes())
                    while (contact.hasMore()) {
                        val contactTag = contact.readTag()
                        when (contactTag ushr 3) {
                            1 -> if (contactTag and 0x07 == WIRE_BYTES) website = contact.readString() else contact.skip(contactTag and 0x07)
                            2 -> if (contactTag and 0x07 == WIRE_BYTES) discord = contact.readString() else contact.skip(contactTag and 0x07)
                            else -> contact.skip(contactTag and 0x07)
                        }
                    }
                } else {
                    reader.skip(wire)
                }
                101 -> if (wire == WIRE_BYTES) list = parseExtensionList(reader.readBytes()) else reader.skip(wire)
                102 -> if (wire == WIRE_BYTES) listUrl = reader.readString() else reader.skip(wire)
                else -> reader.skip(wire)
            }
        }
        return Store(
            name = name,
            badgeLabel = badgeLabel,
            signingKey = signingKey,
            website = website,
            discord = discord,
            extensionList = list,
            extensionListUrl = listUrl,
        )
    }

    fun parseExtensionList(bytes: ByteArray): List<Extension> {
        val reader = ProtoReader(bytes)
        val out = mutableListOf<Extension>()
        while (reader.hasMore()) {
            val tag = reader.readTag()
            if ((tag ushr 3) == 1 && (tag and 0x07) == WIRE_BYTES) {
                out += parseExtension(reader.readBytes())
            } else {
                reader.skip(tag and 0x07)
            }
        }
        return out
    }

    private fun parseExtension(bytes: ByteArray): Extension {
        var name = ""
        var packageName = ""
        var apkUrl = ""
        var versionCode = 0L
        var versionName = ""
        val languages = linkedSetOf<String>()
        val reader = ProtoReader(bytes)
        while (reader.hasMore()) {
            val tag = reader.readTag()
            val field = tag ushr 3
            val wire = tag and 0x07
            when (field) {
                1 -> if (wire == WIRE_BYTES) name = reader.readString() else reader.skip(wire)
                2 -> if (wire == WIRE_BYTES) packageName = reader.readString() else reader.skip(wire)
                3 -> if (wire == WIRE_BYTES) {
                    val resources = ProtoReader(reader.readBytes())
                    while (resources.hasMore()) {
                        val resourceTag = resources.readTag()
                        if ((resourceTag ushr 3) == 1 && (resourceTag and 0x07) == WIRE_BYTES) {
                            apkUrl = resources.readString()
                        } else {
                            resources.skip(resourceTag and 0x07)
                        }
                    }
                } else {
                    reader.skip(wire)
                }
                5 -> if (wire == WIRE_VARINT) versionCode = reader.readVarint() else reader.skip(wire)
                6 -> if (wire == WIRE_BYTES) versionName = reader.readString() else reader.skip(wire)
                8 -> if (wire == WIRE_BYTES) {
                    val source = ProtoReader(reader.readBytes())
                    while (source.hasMore()) {
                        val sourceTag = source.readTag()
                        if ((sourceTag ushr 3) == 3 && (sourceTag and 0x07) == WIRE_BYTES) {
                            val language = source.readString()
                            if (language.isNotBlank()) languages += language
                        } else {
                            source.skip(sourceTag and 0x07)
                        }
                    }
                } else {
                    reader.skip(wire)
                }
                else -> reader.skip(wire)
            }
        }
        val lang = when (languages.size) {
            1 -> languages.first()
            else -> "all"
        }
        return Extension(
            name = name,
            packageName = packageName,
            apkUrl = apkUrl,
            versionCode = versionCode,
            versionName = versionName,
            lang = lang,
        )
    }

    private const val WIRE_VARINT = 0
    private const val WIRE_BYTES = 2

    /** Minimal protobuf wire reader: varint + length-delimited, with strict bounds checks. */
    private class ProtoReader(private val bytes: ByteArray) {
        private var position = 0

        fun hasMore(): Boolean = position < bytes.size

        fun readTag(): Int {
            val value = readVarint()
            if (value < 0 || value > Int.MAX_VALUE) fail("字段编号越界")
            return value.toInt()
        }

        fun readVarint(): Long {
            var shift = 0
            var result = 0L
            while (true) {
                if (position >= bytes.size) fail("varint 被截断")
                val byte = bytes[position++].toInt() and 0xFF
                result = result or ((byte and 0x7F).toLong() shl shift)
                if (byte and 0x80 == 0) return result
                shift += 7
                if (shift > 63) fail("varint 过长")
            }
        }

        fun readBytes(): ByteArray {
            val length = readVarint()
            if (length < 0 || length > bytes.size - position) fail("长度字段越界")
            val value = bytes.copyOfRange(position, position + length.toInt())
            position += length.toInt()
            return value
        }

        fun readString(): String = String(readBytes(), UTF_8)

        fun skip(wireType: Int) {
            when (wireType) {
                WIRE_VARINT -> readVarint()
                1 -> advance(8)
                2 -> {
                    // Length-delimited: read the length, then step over the payload. Calling
                    // readBytes() here would already advance the cursor and the extra advance
                    // would land in the middle of the next field.
                    val length = readVarint()
                    if (length < 0 || length > bytes.size - position) fail("长度字段越界")
                    position += length.toInt()
                }
                5 -> advance(4)
                else -> fail("不支持的 wire type：$wireType")
            }
        }

        private fun advance(count: Int) {
            if (count < 0 || position + count > bytes.size) fail("字段被截断")
            position += count
        }

        private fun fail(message: String): Nothing = throw IllegalArgumentException(message)
    }
}
