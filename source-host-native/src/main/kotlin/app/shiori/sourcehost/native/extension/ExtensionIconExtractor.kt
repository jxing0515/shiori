package app.shiori.sourcehost.native.extension

import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipFile

/**
 * Extracts an extension's launcher icon **inside the host process** (T29).
 *
 * The UI process must never load extension bytecode, so an icon has to become plain bytes here and
 * cross the IPC boundary as a file URI (see [ExtensionIconCache]). This class only handles bytes:
 * `AndroidManifest.xml`/`resources.arsc` parsing and PNG selection.
 *
 * Lookup order for an APK:
 *  1. `META-INF/shiori/icon.png` — the icon the installer embedded when the APK was installed
 *     (T22 + T29), so installed extensions keep their icon even without the original APK;
 *  2. `application@icon` from the binary manifest -> `resources.arsc` -> the highest-density
 *     **PNG** value of that resource (adaptive icons carry PNG layers under the same resource id);
 *  3. a plain `res/**/*.png` fallback (largest image) for APKs whose manifest icon is an XML
 *     vector/adaptive drawable: taking the largest PNG is the documented "use the foreground
 *     layer" behaviour;
 *  4. otherwise no icon.
 *
 * An icon that is **only** an XML vector drawable is skipped with a reason instead of dragging an
 * Android rendering stack into the host; the UI falls back to its text tile.
 *
 * Nothing here throws: a corrupt or missing package yields `bytes = null` plus a reason, and the
 * extension itself keeps loading.
 */
object ExtensionIconExtractor {

    /** Entry written by the installer for APK-installed extensions (T29). */
    const val EMBEDDED_ENTRY = "META-INF/shiori/icon.png"

    private const val MAX_ICON_BYTES = 4 * 1024 * 1024

    private val PNG_MAGIC = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
    )

    data class Extraction(
        /** PNG bytes, or null when no usable icon exists. */
        val bytes: ByteArray?,
        /** Human-readable origin or skip reason (reported in diagnostics/evidence). */
        val origin: String,
    ) {
        val found: Boolean get() = bytes != null
    }

    /** Extracts from a jar (installed extension) or an apk (install time / sibling file). */
    fun fromPackage(file: Path, isApk: Boolean): Extraction {
        if (!Files.isRegularFile(file)) return Extraction(null, "package-missing")
        val zip = try {
            ZipFile(file.toFile())
        } catch (e: Throwable) {
            return Extraction(null, "not-a-zip: ${e::class.java.simpleName}: ${e.message}")
        }
        return zip.use { open ->
            val names = open.entries().asSequence().map { it.name }.toHashSet()

            // 1. Installer-embedded PNG (self-contained installed extension).
            if (names.contains(EMBEDDED_ENTRY)) {
                val bytes = readEntry(open, EMBEDDED_ENTRY)
                if (bytes != null && isPng(bytes)) {
                    return Extraction(bytes, "embedded:$EMBEDDED_ENTRY")
                }
            }

            // 2. Manifest icon resource -> resources.arsc -> highest-density PNG value.
            if (isApk && names.contains("AndroidManifest.xml") && names.contains("resources.arsc")) {
                val manifest = runCatching { AndroidManifestParser.parse(readEntry(open, "AndroidManifest.xml")!!) }
                    .getOrNull()
                val iconId = manifest?.iconResourceId
                if (iconId != null && iconId != 0L) {
                    val table = runCatching { ResourceTable(readEntry(open, "resources.arsc")!!) }.getOrNull()
                    val values = table?.resolve(iconId).orEmpty()
                    if (values.isNotEmpty()) {
                        val pngValues = values
                            .filter { it.path.endsWith(".png", ignoreCase = true) && names.contains(it.path) }
                            .sortedByDescending { it.density }
                        for (value in pngValues) {
                            val bytes = readEntry(open, value.path)
                            if (bytes != null && isPng(bytes)) {
                                return Extraction(bytes, "manifest-icon:${value.path}")
                            }
                        }
                        if (values.any { it.path.endsWith(".xml", ignoreCase = true) }) {
                            // Vector / adaptive-only icon: try the largest PNG layer (foreground).
                            val layer = largestResPng(open, names)
                            if (layer != null) {
                                return Extraction(
                                    layer.bytes,
                                    "res-fallback:${layer.name} (vector ${values.map { it.path }} skipped)",
                                )
                            }
                            return Extraction(
                                null,
                                "vector-only:${values.joinToString(",") { it.path }}",
                            )
                        }
                    }
                }
            }

            // 3. Plain res PNG fallback (no manifest icon id, or unresolvable resources).
            val fallback = largestResPng(open, names)
            if (fallback != null) {
                return Extraction(fallback.bytes, "res-fallback:${fallback.name}")
            }
            val vector = names.filter { it.startsWith("res/") && it.endsWith(".xml", ignoreCase = true) }
            if (vector.isNotEmpty()) {
                return Extraction(null, "vector-only:${vector.joinToString(",")}")
            }
            return Extraction(null, "no-icon")
        }
    }

    private data class ResLayer(val name: String, val bytes: ByteArray)

    /** Largest `res/**/*.png` by pixel area, then by byte size. */
    private fun largestResPng(zip: ZipFile, names: Set<String>): ResLayer? {
        var best: ResLayer? = null
        var bestArea = -1L
        for (name in names) {
            if (!name.startsWith("res/") || !name.endsWith(".png", ignoreCase = true)) continue
            val bytes = readEntry(zip, name) ?: continue
            if (!isPng(bytes)) continue
            val area = pngArea(bytes)
            if (area > bestArea || (area == bestArea && bytes.size > (best?.bytes?.size ?: -1))) {
                best = ResLayer(name, bytes)
                bestArea = area
            }
        }
        return best
    }

    private fun readEntry(zip: ZipFile, name: String): ByteArray? {
        val entry = zip.getEntry(name) ?: return null
        if (entry.size > MAX_ICON_BYTES) return null
        return runCatching { zip.getInputStream(entry).use { it.readBytes() } }.getOrNull()
    }

    private fun isPng(bytes: ByteArray): Boolean =
        bytes.size >= PNG_MAGIC.size && PNG_MAGIC.indices.all { bytes[it] == PNG_MAGIC[it] }

    /** Width * height from the PNG IHDR; 0 when the header is malformed. */
    private fun pngArea(bytes: ByteArray): Long {
        if (bytes.size < 24) return 0
        val width = ((bytes[16].toLong() and 0xFF) shl 24) or ((bytes[17].toLong() and 0xFF) shl 16) or
            ((bytes[18].toLong() and 0xFF) shl 8) or (bytes[19].toLong() and 0xFF)
        val height = ((bytes[20].toLong() and 0xFF) shl 24) or ((bytes[21].toLong() and 0xFF) shl 16) or
            ((bytes[22].toLong() and 0xFF) shl 8) or (bytes[23].toLong() and 0xFF)
        if (width <= 0 || height <= 0) return 0
        return width * height
    }
}

/**
 * Minimal reader for Android's `resources.arsc` table: resolves one resource id to its configured
 * string values (density + file path).
 *
 * Only what icon extraction needs: the package chunk, its global string pool, and the
 * `ResTable_type` entries. Any structural surprise aborts the lookup (the caller falls back to the
 * res/ heuristic or reports no icon), never crashes extension loading.
 */
internal class ResourceTable(private val data: ByteArray) {

    data class Value(val density: Int, val path: String)

    private val globalStrings: List<String>
    private val packages = mutableListOf<PackageChunk>()

    private class PackageChunk(
        val id: Long,
        val offset: Int,
        val headerSize: Int,
        val size: Int,
    )

    init {
        require(chunkType(0) == 0x0002) { "not a resource table" }
        val headerSize = u16(2)
        val tableSize = minOf(u32(4).toLong(), data.size.toLong()).toInt()
        var offset = headerSize
        var strings: List<String> = emptyList()
        val pending = mutableListOf<Int>()
        while (offset + 8 <= tableSize) {
            val type = u16(offset)
            val size = u32(offset + 4)
            if (size < 8 || offset + size > tableSize) break
            when (type) {
                0x0001 -> strings = parseStringPool(offset)
                0x0200 -> {
                    pending += offset
                }
            }
            offset += size
        }
        globalStrings = strings
        for (pkgOffset in pending) {
            val pkgSize = u32(pkgOffset + 4)
            val id = u32(pkgOffset + 8).toLong() and 0xFFFFFFFFL
            val header = u16(pkgOffset + 2)
            packages += PackageChunk(id, pkgOffset, header, pkgSize)
        }
    }

    fun resolve(resourceId: Long): List<Value> {
        val packageId = (resourceId ushr 24) and 0xFF
        val typeId = ((resourceId ushr 16) and 0xFF).toInt()
        val entryIndex = (resourceId and 0xFFFF).toInt()
        val pkg = packages.firstOrNull { it.id == packageId } ?: return emptyList()
        val result = mutableListOf<Value>()
        var offset = pkg.offset + pkg.headerSize
        val end = pkg.offset + pkg.size
        while (offset + 8 <= end) {
            val type = u16(offset)
            val size = u32(offset + 4)
            if (size < 8 || offset + size > end) break
            if (type == 0x0201 && (data[offset + 8].toInt() and 0xFF) == typeId) {
                val headerSize = u16(offset + 2)
                val entryCount = u32(offset + 12)
                val entriesStart = u32(offset + 16)
                if (entryIndex < entryCount) {
                    val offsetsBase = offset + headerSize
                    val entryOffset = u32(offsetsBase + entryIndex * 4)
                    if (entryOffset != -1 && entryOffset != 0xFFFFFFFF.toInt()) {
                        val entryPos = offset + entriesStart + entryOffset
                        if (entryPos + 8 <= end) {
                            val entrySize = u16(entryPos)
                            val flags = u16(entryPos + 2)
                            if ((flags and 0x0001) == 0 && entryPos + entrySize + 8 <= data.size) {
                                val valuePos = entryPos + entrySize
                                val dataType = data[valuePos + 3].toInt() and 0xFF
                                val valueData = u32(valuePos + 4).toLong() and 0xFFFFFFFFL
                                if (dataType == 0x03 && valueData < globalStrings.size) {
                                    val density = runCatching {
                                        val config = offset + 20
                                        val configSize = u32(config)
                                        if (configSize >= 16) u16(config + 14) else 0
                                    }.getOrDefault(0)
                                    result += Value(density = density, path = globalStrings[valueData.toInt()])
                                }
                            }
                        }
                    }
                }
            }
            offset += size
        }
        return result
    }

    private fun parseStringPool(chunk: Int): List<String> {
        require(chunkType(chunk) == 0x0001) { "not a string pool" }
        val count = u32(chunk + 8)
        val flags = u32(chunk + 16)
        val stringsStart = u32(chunk + 20)
        val utf8 = (flags and 0x100) != 0
        val base = chunk + stringsStart
        return (0 until count).map { index ->
            var position = base + u32(chunk + 28 + index * 4)
            if (utf8) {
                var length = data[position].toInt() and 0xFF
                if (length and 0x80 != 0) {
                    length = ((length and 0x7F) shl 8) or (data[position + 1].toInt() and 0xFF)
                    position += 2
                } else {
                    position += 1
                }
                var byteLength = data[position].toInt() and 0xFF
                if (byteLength and 0x80 != 0) {
                    byteLength = ((byteLength and 0x7F) shl 8) or (data[position + 1].toInt() and 0xFF)
                    position += 2
                } else {
                    position += 1
                }
                String(data, position, byteLength, Charsets.UTF_8)
            } else {
                var length = u16(position)
                if (length and 0x8000 != 0) {
                    length = ((length and 0x7FFF) shl 16) or u16(position + 2)
                    position += 4
                } else {
                    position += 2
                }
                String(data, position, length * 2, Charsets.UTF_16LE)
            }
        }
    }

    private fun chunkType(offset: Int): Int = u16(offset)

    private fun u16(offset: Int): Int {
        require(offset >= 0 && offset + 2 <= data.size) { "u16 out of bounds" }
        return (data[offset].toInt() and 0xFF) or ((data[offset + 1].toInt() and 0xFF) shl 8)
    }

    private fun u32(offset: Int): Int {
        require(offset >= 0 && offset + 4 <= data.size) { "u32 out of bounds" }
        return (data[offset].toInt() and 0xFF) or
            ((data[offset + 1].toInt() and 0xFF) shl 8) or
            ((data[offset + 2].toInt() and 0xFF) shl 16) or
            ((data[offset + 3].toInt() and 0xFF) shl 24)
    }
}


