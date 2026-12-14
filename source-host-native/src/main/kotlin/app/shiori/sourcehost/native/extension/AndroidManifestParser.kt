package app.shiori.sourcehost.native.extension

/**
 * Minimal reader for Android's **binary** XML (`AndroidManifest.xml` inside an APK).
 *
 * Tachiyomi-style extension APKs are the only input, so this parses exactly what that needs:
 * the string pool, `manifest` attributes (`package`, `versionName`, `versionCode`), the
 * `application` label and `<meta-data>` entries. It is deliberately self-contained: the host must
 * not gain a new dependency (aapt/apkanalyzer) just to read three strings.
 *
 * Format (Android `ResChunk`):
 * ```
 * XML   = header(8) + chunks
 * STRING_POOL(0x0001)  = header + stringCount/styleCount/flags/stringsStart/... + offsets + data
 * START_ELEMENT(0x0102) = header(16) + ns/name/attributeStart/attributeSize/attributeCount/... + attrs
 * END_ELEMENT(0x0103)   = header(16) + ns/name
 * ```
 * A malformed document raises [AxmlException]; callers translate it into a manifest error, never
 * into a crash.
 */
object AndroidManifestParser {

    data class Result(
        val packageName: String?,
        val versionName: String?,
        val versionCode: Long?,
        /** Fully-qualified entry class; `.Picacomic` in the manifest is resolved against the package. */
        val entryClass: String?,
        val displayName: String?,
        val lang: String?,
        val nsfw: Boolean,
        /** `application@icon` resource id (0x7f...), when the manifest declares one. */
        val iconResourceId: Long? = null,
    )

    class AxmlException(message: String) : Exception(message)

    private const val CHUNK_STRING_POOL = 0x0001
    private const val CHUNK_RESOURCE_MAP = 0x0180
    private const val CHUNK_START_ELEMENT = 0x0102
    private const val CHUNK_END_ELEMENT = 0x0103
    private const val CHUNK_XML = 0x0003

    private const val TYPE_REFERENCE = 0x01
    private const val TYPE_STRING = 0x03
    private const val TYPE_INT_DEC = 0x10
    private const val TYPE_INT_HEX = 0x11
    private const val TYPE_INT_BOOLEAN = 0x12

    private const val NO_INDEX = 0xFFFFFFFFL

    fun parse(bytes: ByteArray): Result {
        if (bytes.size < 8) throw AxmlException("manifest too short (${bytes.size} B)")
        if (u16(bytes, 0) != CHUNK_XML) {
            throw AxmlException("not a binary XML document (chunk type 0x${u16(bytes, 0).toString(16)})")
        }
        val headerSize = u16(bytes, 2)
        val total = u32(bytes, 4).toLong()
        val end = minOf(if (total in 8..bytes.size.toLong()) total.toInt() else bytes.size, bytes.size)

        var strings: List<String> = emptyList()
        var manifestPackage: String? = null
        var versionName: String? = null
        var versionCode: Long? = null
        var label: String? = null
        var entryClass: String? = null
        var nsfw = false
        var iconResourceId: Long? = null

        var offset = headerSize
        while (offset + 8 <= end) {
            val type = u16(bytes, offset)
            val chunkSize = u32(bytes, offset + 4)
            if (chunkSize < 8 || offset.toLong() + chunkSize > end.toLong()) {
                throw AxmlException("bad chunk 0x${type.toString(16)} size=$chunkSize at $offset")
            }
            when (type) {
                CHUNK_STRING_POOL -> strings = parseStringPool(bytes, offset, chunkSize)
                CHUNK_RESOURCE_MAP -> Unit
                CHUNK_START_ELEMENT -> {
                    val name = stringAt(strings, u32(bytes, offset + 20))
                    val attrs = attributes(bytes, offset, strings)
                    when (name) {
                        "manifest" -> {
                            manifestPackage = attrs.string("package") ?: manifestPackage
                            versionName = attrs.string("versionName") ?: versionName
                            versionCode = attrs.long("versionCode") ?: versionCode
                        }
                        "application" -> {
                            label = attrs.string("label") ?: label
                            iconResourceId = attrs.long("icon") ?: iconResourceId
                        }
                        "meta-data" -> {
                            when (attrs.string("name")) {
                                "tachiyomi.extension.class" ->
                                    entryClass = attrs.string("value") ?: attrs.string("resource")
                                "tachiyomi.extension.nsfw" -> {
                                    val value = attrs.string("value")
                                    nsfw = value == "1" || value.equals("true", ignoreCase = true)
                                }
                                else -> Unit
                            }
                        }
                    }
                }
                CHUNK_END_ELEMENT -> Unit
            }
            offset += chunkSize
        }

        val resolvedEntry = when {
            entryClass.isNullOrBlank() -> null
            entryClass!!.startsWith(".") && manifestPackage != null -> manifestPackage + entryClass
            else -> entryClass
        }
        return Result(
            packageName = manifestPackage?.takeIf { it.isNotBlank() },
            versionName = versionName?.takeIf { it.isNotBlank() },
            versionCode = versionCode,
            entryClass = resolvedEntry?.takeIf { it.isNotBlank() },
            displayName = label?.takeIf { it.isNotBlank() },
            lang = extensionLang(manifestPackage),
            nsfw = nsfw,
            iconResourceId = iconResourceId,
        )
    }

    /** `eu.kanade.tachiyomi.extension.<lang>.<rest>` -> `<lang>`; null when the layout differs. */
    fun extensionLang(packageName: String?): String? {
        val prefix = "eu.kanade.tachiyomi.extension."
        if (packageName == null || !packageName.startsWith(prefix)) return null
        return packageName.removePrefix(prefix).substringBefore('.').takeIf {
            it.isNotBlank() && it != packageName.removePrefix(prefix)
        }
    }

    // --- chunk readers --------------------------------------------------------------------

    private fun parseStringPool(bytes: ByteArray, chunk: Int, chunkSize: Int): List<String> {
        if (chunkSize < 28) throw AxmlException("string pool too short")
        val count = u32(bytes, chunk + 8)
        val flags = u32(bytes, chunk + 16)
        val stringsStart = u32(bytes, chunk + 20)
        if (count < 0 || count > 1_000_000) throw AxmlException("string pool count=$count")
        if (28 + count * 4 > chunkSize) throw AxmlException("string pool offsets exceed chunk")
        val utf8 = (flags and 0x100) != 0
        val base = chunk + stringsStart
        if (base < chunk || base > chunk + chunkSize) throw AxmlException("string pool data offset out of range")
        val limit = chunk + chunkSize
        return (0 until count).map { index ->
            val relative = u32(bytes, chunk + 28 + index * 4)
            var position = base + relative
            if (position < base || position >= limit) throw AxmlException("string #$index outside pool")
            if (utf8) {
                // UTF-8 pools carry two lengths: UTF-16 length, then UTF-8 byte length.
                val (_, p1) = ulebLengthUtf8(bytes, position, limit)
                val (byteLength, p2) = ulebLengthUtf8(bytes, p1, limit)
                if (p2 + byteLength > limit) throw AxmlException("string #$index truncated")
                String(bytes, p2, byteLength, Charsets.UTF_8)
            } else {
                val (charLength, p1) = utf16Length(bytes, position, limit)
                if (p1 + charLength * 2 > limit) throw AxmlException("string #$index truncated")
                String(bytes, p1, charLength * 2, Charsets.UTF_16LE)
            }
        }
    }

    /** Returns (value, nextOffset) for a UTF-8 pool length prefix (1 or 2 bytes). */
    private fun ulebLengthUtf8(bytes: ByteArray, offset: Int, limit: Int): Pair<Int, Int> {
        if (offset >= limit) throw AxmlException("length byte out of range")
        val first = bytes[offset].toInt() and 0xFF
        if (first and 0x80 == 0) return first to offset + 1
        if (offset + 1 >= limit) throw AxmlException("length byte out of range")
        val second = bytes[offset + 1].toInt() and 0xFF
        return (((first and 0x7F) shl 8) or second) to offset + 2
    }

    /** Returns (value, nextOffset) for a UTF-16 pool length prefix (2 or 4 bytes). */
    private fun utf16Length(bytes: ByteArray, offset: Int, limit: Int): Pair<Int, Int> {
        if (offset + 2 > limit) throw AxmlException("length word out of range")
        val first = u16(bytes, offset)
        if (first and 0x8000 == 0) return first to offset + 2
        if (offset + 4 > limit) throw AxmlException("length word out of range")
        val second = u16(bytes, offset + 2)
        return (((first and 0x7FFF) shl 16) or second) to offset + 4
    }

    private class Attr(val name: String, val raw: Long, val type: Int, val data: Long) {
        fun asString(strings: List<String>): String? = when {
            raw != NO_INDEX && raw < strings.size -> strings[raw.toInt()]
            type == TYPE_STRING && data < strings.size -> strings[data.toInt()]
            type == TYPE_INT_DEC -> data.toString()
            type == TYPE_INT_HEX -> "0x${data.toString(16)}"
            type == TYPE_INT_BOOLEAN -> if (data != 0L) "true" else "false"
            else -> null
        }

        fun asLong(): Long? = when {
            raw != NO_INDEX -> null
            type == TYPE_REFERENCE || type == TYPE_INT_DEC || type == TYPE_INT_HEX -> data
            else -> null
        }
    }

    private class Attributes(private val values: Map<String, Attr>, private val strings: List<String>) {
        fun string(name: String): String? = values[name]?.asString(strings)
        fun long(name: String): Long? = values[name]?.let { attr ->
            attr.asLong() ?: attr.asString(strings)?.toLongOrNull()
        }
    }

    private fun attributes(bytes: ByteArray, chunk: Int, strings: List<String>): Attributes {
        val attributeStart = u16(bytes, chunk + 24)
        val attributeSize = u16(bytes, chunk + 26)
        val attributeCount = u16(bytes, chunk + 28)
        if (attributeCount < 0 || attributeCount > 4096) {
            throw AxmlException("attribute count $attributeCount")
        }
        if (attributeSize < 20) throw AxmlException("attribute size $attributeSize")
        val base = chunk + 16 + attributeStart
        val map = LinkedHashMap<String, Attr>(attributeCount)
        for (index in 0 until attributeCount) {
            val at = base + index * attributeSize
            // Bounds: the chunk is validated by the caller, but attributes can still point outside.
            if (at + 20 > bytes.size) throw AxmlException("attribute #$index out of bounds")
            val nameIndex = u32(bytes, at + 4)
            val name = stringAt(strings, nameIndex) ?: continue
            val raw = u32(bytes, at + 8).toLong() and 0xFFFFFFFFL
            val type = bytes[at + 15].toInt() and 0xFF
            val data = u32(bytes, at + 16).toLong()
            map[name] = Attr(name, raw, type, data)
        }
        return Attributes(map, strings)
    }

    private fun stringAt(strings: List<String>, index: Int): String? =
        if (index in strings.indices) strings[index] else null

    private fun u16(bytes: ByteArray, offset: Int): Int {
        if (offset < 0 || offset + 2 > bytes.size) throw AxmlException("u16 out of bounds at $offset")
        return (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)
    }

    private fun u32(bytes: ByteArray, offset: Int): Int {
        if (offset < 0 || offset + 4 > bytes.size) throw AxmlException("u32 out of bounds at $offset")
        return (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)
    }
}


