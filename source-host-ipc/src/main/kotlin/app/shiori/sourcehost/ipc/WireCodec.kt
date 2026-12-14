package app.shiori.sourcehost.ipc

import app.shiori.sourcehost.api.ChapterDto
import app.shiori.sourcehost.api.ExtensionInstallCode
import app.shiori.sourcehost.api.ExtensionInstallResultDto
import app.shiori.sourcehost.api.ExtensionPreferenceDto
import app.shiori.sourcehost.api.ExtensionPreferenceEntryDto
import app.shiori.sourcehost.api.ExtensionPreferenceScreenDto
import app.shiori.sourcehost.api.ExtensionPreferenceType
import app.shiori.sourcehost.api.ExtensionPreferenceUpdateCode
import app.shiori.sourcehost.api.ExtensionPreferenceUpdateDto
import app.shiori.sourcehost.api.ExtensionUninstallCode
import app.shiori.sourcehost.api.ExtensionUninstallResultDto
import app.shiori.sourcehost.api.HostInfo
import app.shiori.sourcehost.api.InstalledExtensionDto
import app.shiori.sourcehost.api.MangaDto
import app.shiori.sourcehost.api.MangaPageDto
import app.shiori.sourcehost.api.PageDto
import app.shiori.sourcehost.api.SourceDto
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * DTO <-> JSON mapping for the IPC boundary.
 *
 * `:source-host-api` stays dependency-free (no kotlinx-serialization annotations), so the wire
 * mapping lives here where both sides can share it. Every field of the public DTOs is mapped
 * explicitly, which also makes an accidental DTO change a compile error on both sides.
 */
object WireCodec {

    fun hostInfoToJson(info: HostInfo): JsonObject = buildJsonObject {
        put("apiVersion", info.apiVersion)
        put("hostVersion", info.hostVersion)
        put("serverVersion", info.serverVersion)
        put("baseUrl", info.baseUrl)
        put("port", info.port)
        put("managed", info.managed)
        put("dataDir", info.dataDir)
    }

    fun jsonToHostInfo(json: JsonObject): HostInfo = HostInfo(
        apiVersion = json.int("apiVersion"),
        hostVersion = json.string("hostVersion") ?: "",
        serverVersion = json.string("serverVersion") ?: "",
        baseUrl = json.string("baseUrl") ?: "",
        port = json.int("port"),
        managed = json.boolean("managed") ?: false,
        dataDir = json.string("dataDir") ?: "",
    )

    fun sourceDtoToJson(dto: SourceDto): JsonObject = buildJsonObject {
        put("id", dto.id)
        put("name", dto.name)
        put("displayName", dto.displayName)
        put("lang", dto.lang)
        put("supportsLatest", dto.supportsLatest)
        put("contentWarning", dto.contentWarning)
        put("isConfigurable", dto.isConfigurable)
        put("iconUrl", dto.iconUrl)
        put("extensionName", dto.extensionName)
        put("extensionPackage", dto.extensionPackage)
        put("extensionVersion", dto.extensionVersion)
    }

    fun jsonToSourceDto(json: JsonObject): SourceDto = SourceDto(
        id = json.string("id") ?: error("source without id"),
        name = json.string("name") ?: "",
        displayName = json.string("displayName") ?: json.string("name") ?: "",
        lang = json.string("lang") ?: "",
        supportsLatest = json.boolean("supportsLatest") ?: false,
        contentWarning = json.string("contentWarning") ?: "",
        isConfigurable = json.boolean("isConfigurable") ?: false,
        iconUrl = json.string("iconUrl"),
        extensionName = json.string("extensionName"),
        extensionPackage = json.string("extensionPackage"),
        extensionVersion = json.string("extensionVersion"),
    )

    fun mangaDtoToJson(dto: MangaDto): JsonObject = buildJsonObject {
        put("id", dto.id)
        put("sourceId", dto.sourceId)
        put("url", dto.url)
        put("title", dto.title)
        put("artist", dto.artist)
        put("author", dto.author)
        put("description", dto.description)
        put("genre", buildJsonArray { dto.genre.forEach { add(JsonPrimitive(it)) } })
        put("status", dto.status)
        put("thumbnailUrl", dto.thumbnailUrl)
        put("initialized", dto.initialized)
        put("updateStrategy", dto.updateStrategy)
    }

    fun jsonToMangaDto(json: JsonObject): MangaDto = MangaDto(
        id = json.int("id"),
        sourceId = json.string("sourceId") ?: "",
        url = json.string("url") ?: "",
        title = json.string("title") ?: "",
        artist = json.string("artist"),
        author = json.string("author"),
        description = json.string("description"),
        genre = (json["genre"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.textOrNull() } ?: emptyList(),
        status = json.string("status") ?: "UNKNOWN",
        thumbnailUrl = json.string("thumbnailUrl"),
        initialized = json.boolean("initialized") ?: false,
        updateStrategy = json.string("updateStrategy"),
    )

    fun mangaPageToJson(page: MangaPageDto): JsonObject = buildJsonObject {
        put("mangas", buildJsonArray { page.mangas.forEach { add(mangaDtoToJson(it)) } })
        put("hasNextPage", page.hasNextPage)
    }

    fun jsonToMangaPage(json: JsonObject): MangaPageDto = MangaPageDto(
        mangas = (json["mangas"] as? JsonArray)?.map { jsonToMangaDto(it.jsonObject) } ?: emptyList(),
        hasNextPage = json.boolean("hasNextPage") ?: false,
    )

    fun chapterDtoToJson(dto: ChapterDto): JsonObject = buildJsonObject {
        put("id", dto.id)
        put("name", dto.name)
        put("url", dto.url)
        put("chapterNumber", dto.chapterNumber)
        put("scanlator", dto.scanlator)
        put("dateUpload", dto.dateUpload)
        put("pageCount", dto.pageCount)
    }

    fun jsonToChapterDto(json: JsonObject): ChapterDto = ChapterDto(
        id = json.int("id"),
        name = json.string("name") ?: "",
        url = json.string("url") ?: "",
        chapterNumber = json.float("chapterNumber") ?: 0f,
        scanlator = json.string("scanlator"),
        dateUpload = json.long("dateUpload") ?: 0L,
        pageCount = json.int("pageCount"),
    )

    fun pageDtoToJson(dto: PageDto): JsonObject = buildJsonObject {
        put("index", dto.index)
        put("url", dto.url)
        put("imageUrl", dto.imageUrl)
        put("chapterId", dto.chapterId)
    }

    fun jsonToPageDto(json: JsonObject): PageDto = PageDto(
        index = json.int("index"),
        url = json.string("url") ?: "",
        imageUrl = json.string("imageUrl") ?: "",
        chapterId = json.int("chapterId"),
    )

    // --- T22: extension inventory / install / uninstall ----------------------------------

    fun installedExtensionToJson(dto: InstalledExtensionDto): JsonObject = buildJsonObject {
        put("packageName", dto.packageName)
        put("versionName", dto.versionName)
        put("versionCode", dto.versionCode)
        put("fileName", dto.fileName)
        put("path", dto.path)
        put("lang", dto.lang)
        put("displayName", dto.displayName)
        put("sourceIds", jsonArrayOfStrings(dto.sourceIds))
        put("sourceNames", jsonArrayOfStrings(dto.sourceNames))
        put("isConfigurable", dto.isConfigurable)
        put("iconUrl", dto.iconUrl)
        put("loaded", dto.loaded)
        put("loadError", dto.loadError)
    }

    fun jsonToInstalledExtension(json: JsonObject): InstalledExtensionDto = InstalledExtensionDto(
        packageName = json.string("packageName") ?: "",
        versionName = json.string("versionName") ?: "0",
        versionCode = json.long("versionCode") ?: 0L,
        fileName = json.string("fileName") ?: "",
        path = json.string("path") ?: "",
        lang = json.string("lang"),
        displayName = json.string("displayName"),
        sourceIds = json.stringList("sourceIds"),
        sourceNames = json.stringList("sourceNames"),
        isConfigurable = json.boolean("isConfigurable") ?: false,
        iconUrl = json.string("iconUrl"),
        loaded = json.boolean("loaded") ?: false,
        loadError = json.string("loadError"),
    )

    fun installResultToJson(dto: ExtensionInstallResultDto): JsonObject = buildJsonObject {
        put("ok", dto.ok)
        put("code", dto.code.name)
        put("message", dto.message)
        put("packageName", dto.packageName)
        put("versionName", dto.versionName)
        put("versionCode", dto.versionCode)
        put("fileName", dto.fileName)
        put("previousVersionName", dto.previousVersionName)
        put("addedSources", jsonArrayOfStrings(dto.addedSources))
        put("warnings", jsonArrayOfStrings(dto.warnings))
    }

    fun jsonToInstallResult(json: JsonObject): ExtensionInstallResultDto = ExtensionInstallResultDto(
        ok = json.boolean("ok") ?: false,
        code = enumOrDefault(json.string("code"), ExtensionInstallCode.INTERNAL_ERROR),
        message = json.string("message") ?: "",
        packageName = json.string("packageName"),
        versionName = json.string("versionName"),
        versionCode = json.long("versionCode") ?: 0L,
        fileName = json.string("fileName"),
        previousVersionName = json.string("previousVersionName"),
        addedSources = json.stringList("addedSources"),
        warnings = json.stringList("warnings"),
    )

    fun uninstallResultToJson(dto: ExtensionUninstallResultDto): JsonObject = buildJsonObject {
        put("ok", dto.ok)
        put("code", dto.code.name)
        put("message", dto.message)
        put("packageName", dto.packageName)
        put("removedFiles", jsonArrayOfStrings(dto.removedFiles))
        put("removedSources", jsonArrayOfStrings(dto.removedSources))
    }

    fun jsonToUninstallResult(json: JsonObject): ExtensionUninstallResultDto = ExtensionUninstallResultDto(
        ok = json.boolean("ok") ?: false,
        code = enumOrDefault(json.string("code"), ExtensionUninstallCode.INTERNAL_ERROR),
        message = json.string("message") ?: "",
        packageName = json.string("packageName") ?: "",
        removedFiles = json.stringList("removedFiles"),
        removedSources = json.stringList("removedSources"),
    )

    // --- T23: extension settings ---------------------------------------------------------

    fun extensionPreferenceToJson(dto: ExtensionPreferenceDto): JsonObject = buildJsonObject {
        put("key", dto.key)
        put("type", dto.type.name)
        put("title", dto.title)
        put("summary", dto.summary)
        put("enabled", dto.enabled)
        put("visible", dto.visible)
        put("defaultValue", dto.defaultValue)
        put("defaultValues", jsonArrayOfStrings(dto.defaultValues))
        put("value", dto.value)
        put("values", jsonArrayOfStrings(dto.values))
        put(
            "entries",
            buildJsonArray {
                dto.entries.forEach {
                    add(
                        buildJsonObject {
                            put("value", it.value)
                            put("label", it.label)
                        },
                    )
                }
            },
        )
        put("children", buildJsonArray { dto.children.forEach { add(extensionPreferenceToJson(it)) } })
    }

    fun jsonToExtensionPreference(json: JsonObject): ExtensionPreferenceDto = ExtensionPreferenceDto(
        key = json.string("key"),
        type = enumOrDefault(json.string("type"), ExtensionPreferenceType.UNKNOWN),
        title = json.string("title"),
        summary = json.string("summary"),
        enabled = json.boolean("enabled") ?: true,
        visible = json.boolean("visible") ?: true,
        defaultValue = json.string("defaultValue"),
        defaultValues = json.stringList("defaultValues"),
        value = json.string("value"),
        values = json.stringList("values"),
        entries = (json["entries"] as? JsonArray)?.map { element ->
            val entry = element.jsonObject
            ExtensionPreferenceEntryDto(
                value = entry.string("value") ?: "",
                label = entry.string("label") ?: entry.string("value") ?: "",
            )
        }.orEmpty(),
        children = (json["children"] as? JsonArray)?.map { jsonToExtensionPreference(it.jsonObject) }.orEmpty(),
    )

    fun extensionPreferenceScreenToJson(dto: ExtensionPreferenceScreenDto): JsonObject = buildJsonObject {
        put("sourceId", dto.sourceId)
        put("sourceName", dto.sourceName)
        put("supported", dto.supported)
        put("preferences", buildJsonArray { dto.preferences.forEach { add(extensionPreferenceToJson(it)) } })
        put("diagnostics", jsonArrayOfStrings(dto.diagnostics))
        put("readOnlyReason", dto.readOnlyReason)
    }

    fun jsonToExtensionPreferenceScreen(json: JsonObject): ExtensionPreferenceScreenDto =
        ExtensionPreferenceScreenDto(
            sourceId = json.string("sourceId") ?: "",
            sourceName = json.string("sourceName") ?: "",
            supported = json.boolean("supported") ?: false,
            preferences = (json["preferences"] as? JsonArray)
                ?.map { jsonToExtensionPreference(it.jsonObject) }
                .orEmpty(),
            diagnostics = json.stringList("diagnostics"),
            readOnlyReason = json.string("readOnlyReason"),
        )

    fun extensionPreferenceUpdateToJson(dto: ExtensionPreferenceUpdateDto): JsonObject = buildJsonObject {
        put("ok", dto.ok)
        put("code", dto.code.name)
        put("message", dto.message)
        dto.screen?.let { put("screen", extensionPreferenceScreenToJson(it)) }
    }

    fun jsonToExtensionPreferenceUpdate(json: JsonObject): ExtensionPreferenceUpdateDto =
        ExtensionPreferenceUpdateDto(
            ok = json.boolean("ok") ?: false,
            code = enumOrDefault(json.string("code"), ExtensionPreferenceUpdateCode.INTERNAL_ERROR),
            message = json.string("message") ?: "",
            screen = (json["screen"] as? JsonObject)?.let { jsonToExtensionPreferenceScreen(it) },
        )

    // --- request parameter builders -------------------------------------------------------

    fun empty(): JsonObject = JsonObject(emptyMap())

    fun pageParams(sourceId: String, page: Int): JsonObject = buildJsonObject {
        put("sourceId", sourceId)
        put("page", page)
    }

    fun searchParams(sourceId: String, query: String, page: Int): JsonObject = buildJsonObject {
        put("sourceId", sourceId)
        put("query", query)
        put("page", page)
    }

    fun mangaParams(sourceId: String, url: String): JsonObject = buildJsonObject {
        put("sourceId", sourceId)
        put("url", url)
    }

    fun chapterParams(sourceId: String, mangaUrl: String): JsonObject = buildJsonObject {
        put("sourceId", sourceId)
        put("mangaUrl", mangaUrl)
    }

    fun pageListParams(sourceId: String, chapterUrl: String): JsonObject = buildJsonObject {
        put("sourceId", sourceId)
        put("chapterUrl", chapterUrl)
    }

    fun imageParams(sourceId: String, pageUrl: String): JsonObject = buildJsonObject {
        put("sourceId", sourceId)
        put("pageUrl", pageUrl)
    }

    fun installParams(filePath: String): JsonObject = buildJsonObject {
        put("filePath", filePath)
    }

    fun uninstallParams(packageName: String): JsonObject = buildJsonObject {
        put("packageName", packageName)
    }

    fun preferencesParams(sourceId: String): JsonObject = buildJsonObject {
        put("sourceId", sourceId)
    }

    fun setPreferenceParams(
        sourceId: String,
        key: String,
        value: String?,
        values: List<String>?,
    ): JsonObject = buildJsonObject {
        put("sourceId", sourceId)
        put("key", key)
        if (value != null) put("value", value)
        if (values != null) put("values", jsonArrayOfStrings(values))
    }

    private fun jsonArrayOfStrings(values: List<String>): JsonArray =
        buildJsonArray { values.forEach { add(JsonPrimitive(it)) } }

    private fun JsonObject.stringList(key: String): List<String> =
        (this[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p !is JsonNull }?.content }
            ?: emptyList()

    private inline fun <reified T : Enum<T>> enumOrDefault(name: String?, default: T): T =
        name?.let { value -> enumValues<T>().firstOrNull { it.name == value } } ?: default

    // --- tiny typed accessors -------------------------------------------------------------

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content

    private fun JsonObject.int(key: String): Int =
        (this[key] as? JsonPrimitive)?.content?.toIntOrNull() ?: 0

    private fun JsonObject.long(key: String): Long? =
        (this[key] as? JsonPrimitive)?.content?.toLongOrNull()

    private fun JsonObject.float(key: String): Float? =
        (this[key] as? JsonPrimitive)?.content?.toFloatOrNull()

    private fun JsonObject.boolean(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.content?.toBooleanStrictOrNull()

    private fun JsonPrimitive.textOrNull(): String? = if (this is JsonNull) null else content
}

/** Convenience for reading a request parameter that must exist. */
fun JsonObject.requireString(key: String): String =
    (this[key] as? JsonPrimitive)?.content?.takeIf { it.isNotEmpty() }
        ?: throw WireProtocolException("missing parameter '$key'")

fun JsonObject.requireInt(key: String): Int =
    (this[key] as? JsonPrimitive)?.content?.toIntOrNull()
        ?: throw WireProtocolException("missing parameter '$key'")

/** Optional string parameter (`null` when absent or JSON null). */
fun JsonObject.optionalString(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content

/** Optional string-array parameter. */
fun JsonObject.optionalStringList(key: String): List<String>? =
    (this[key] as? JsonArray)?.mapNotNull { element ->
        (element as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content
    }

/** Small helper to keep result building readable in the host dispatcher. */
fun jsonArrayOf(elements: List<JsonElement>): JsonArray = JsonArray(elements)


