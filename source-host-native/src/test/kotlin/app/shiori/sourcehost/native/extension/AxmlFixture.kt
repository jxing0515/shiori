package app.shiori.sourcehost.native.extension

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

/**
 * Builds a minimal **binary** `AndroidManifest.xml` for parser tests.
 *
 * The real files come from extension APKs (`dex2jar` acceptance covers one), but unit tests need a
 * deterministic document that exercises the same chunks: string pool, `manifest` attributes
 * (`package` / `versionName` / `versionCode`), `application` label and `<meta-data>` entries.
 *
 * Only what the parser reads is emitted: no namespaces, no resource map.
 */
object AxmlFixture {

    private const val NO_INDEX = 0xFFFFFFFFL

    private val strings = mutableListOf<String>()

    fun manifest(
        packageName: String = "eu.kanade.tachiyomi.extension.zh.picacomic",
        versionName: String = "1.4.8",
        versionCode: Int = 8,
        entryClass: String? = ".Picacomic",
        label: String? = null,
        nsfw: Boolean? = null,
    ): ByteArray {
        strings.clear()
        val attributes = linkedMapOf<String, Attribute>()
        attributes["package"] = Attribute.StringValue(packageName)
        attributes["versionName"] = Attribute.StringValue(versionName)
        attributes["versionCode"] = Attribute.IntValue(versionCode)
        val manifestStart = startElement("manifest", attributes)
        val manifestEnd = endElement("manifest")

        val children = ByteArrayOutputStream()
        if (label != null) {
            children.write(startElement("application", linkedMapOf("label" to Attribute.StringValue(label))))
        }
        if (entryClass != null) {
            children.write(
                startElement(
                    "meta-data",
                    linkedMapOf(
                        "name" to Attribute.StringValue("tachiyomi.extension.class"),
                        "value" to Attribute.StringValue(entryClass),
                    ),
                ),
            )
            children.write(endElement("meta-data"))
        }
        if (nsfw != null) {
            children.write(
                startElement(
                    "meta-data",
                    linkedMapOf(
                        "name" to Attribute.StringValue("tachiyomi.extension.nsfw"),
                        "value" to Attribute.StringValue(if (nsfw) "1" else "0"),
                    ),
                ),
            )
            children.write(endElement("meta-data"))
        }

        val pool = stringPool(strings)
        val body = ByteArrayOutputStream().apply {
            write(manifestStart)
            write(children.toByteArray())
            write(manifestEnd)
        }.toByteArray()
        val total = 8 + pool.size + body.size
        val out = ByteArrayOutputStream()
        // ResXMLTree_header: type=0x0003, headerSize=8, size
        out.writeU16(0x0003)
        out.writeU16(8)
        out.writeU32(total)
        out.write(pool)
        out.write(body)
        return out.toByteArray()
    }

    private sealed interface Attribute {
        data class StringValue(val value: String) : Attribute

        data class IntValue(val value: Int) : Attribute
    }

    private fun startElement(name: String, attributes: Map<String, Attribute>): ByteArray {
        val nameIndex = index(name)
        val encoded = attributes.map { (attrName, value) ->
            val attrIndex = index(attrName)
            val raw: Long
            val type: Int
            val data: Long
            when (value) {
                is Attribute.StringValue -> {
                    raw = index(value.value).toLong()
                    type = 0x03
                    data = raw
                }
                is Attribute.IntValue -> {
                    raw = NO_INDEX
                    type = 0x10
                    data = value.value.toLong()
                }
            }
            Triple(attrIndex, raw, type to data)
        }
        val size = 16 + 20 + encoded.size * 20
        val out = ByteArrayOutputStream()
        out.writeU16(0x0102) // START_ELEMENT
        out.writeU16(16)     // header size
        out.writeU32(size)
        out.writeU32(1)      // line number
        out.writeU32(NO_INDEX.toInt()) // comment
        out.writeU32(NO_INDEX.toInt()) // ns
        out.writeU32(nameIndex)
        out.writeU16(20)     // attributeStart (relative to attrExt)
        out.writeU16(20)     // attributeSize
        out.writeU16(encoded.size)
        out.writeU16(0)      // idIndex
        out.writeU16(0)      // classIndex
        out.writeU16(0)      // styleIndex
        for ((attrName, raw, typed) in encoded) {
            out.writeU32(NO_INDEX.toInt()) // attribute ns
            out.writeU32(attrName)
            out.writeU32(raw.toInt())
            out.writeU16(8) // typed value size
            out.write(0)    // res0
            out.write(typed.first)
            out.writeU32(typed.second.toInt())
        }
        return out.toByteArray()
    }

    private fun endElement(name: String): ByteArray {
        val out = ByteArrayOutputStream()
        out.writeU16(0x0103) // END_ELEMENT
        out.writeU16(16)
        out.writeU32(24)
        out.writeU32(1)      // line number
        out.writeU32(NO_INDEX.toInt()) // comment
        out.writeU32(NO_INDEX.toInt()) // ns
        out.writeU32(index(name))
        return out.toByteArray()
    }

    private fun index(value: String): Int {
        val existing = strings.indexOf(value)
        if (existing >= 0) return existing
        strings += value
        return strings.size - 1
    }

    private fun stringPool(values: List<String>): ByteArray {
        val encoded = values.map { value ->
            val bytes = value.toByteArray(StandardCharsets.UTF_8)
            val out = ByteArrayOutputStream()
            writeUleb(out, value.length)      // UTF-16 length
            writeUleb(out, bytes.size)        // UTF-8 byte length
            out.write(bytes)
            out.write(0)
            out.toByteArray()
        }
        val offsets = mutableListOf<Int>()
        var cursor = 0
        encoded.forEach { offsets += cursor; cursor += it.size }
        val dataStart = 28 + values.size * 4
        val chunkSize = dataStart + cursor
        val out = ByteArrayOutputStream()
        out.writeU16(0x0001) // STRING_POOL
        out.writeU16(28)     // header size
        out.writeU32(chunkSize)
        out.writeU32(values.size)
        out.writeU32(0)      // style count
        out.writeU32(0x00000100) // UTF8_FLAG
        out.writeU32(dataStart)
        out.writeU32(0)      // styles start
        offsets.forEach { out.writeU32(it) }
        encoded.forEach { out.write(it) }
        return out.toByteArray()
    }

    private fun writeUleb(out: ByteArrayOutputStream, value: Int) {
        var remaining = value
        while (true) {
            val byte = remaining and 0x7F
            remaining = remaining ushr 7
            if (remaining == 0) {
                out.write(byte)
                return
            }
            out.write(byte or 0x80)
        }
    }

    private fun ByteArrayOutputStream.writeU16(value: Int) {
        write(value and 0xFF)
        write((value ushr 8) and 0xFF)
    }

    private fun ByteArrayOutputStream.writeU32(value: Int) {
        write(value and 0xFF)
        write((value ushr 8) and 0xFF)
        write((value ushr 16) and 0xFF)
        write((value ushr 24) and 0xFF)
    }
}


