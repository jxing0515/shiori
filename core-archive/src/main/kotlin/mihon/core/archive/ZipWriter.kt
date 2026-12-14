package mihon.core.archive

import java.io.Closeable
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * JVM port of upstream `mihon.core.archive.ZipWriter` (libarchive + `ParcelFileDescriptor`
 * + `Context` -> `java.util.zip.ZipOutputStream`).
 *
 * Differences (documented in core-archive/PORT_MANIFEST.md):
 * - entries are DEFLATED instead of STORED. Readers (including our [ArchiveReader]) read
 *   both; STORED would require pre-computing CRC/size for every entry.
 * - encrypted archives are not supported: `encrypt = true` fails loudly instead of silently
 *   writing an unencrypted file.
 */
class ZipWriter(
    outputFile: File,
    encrypt: Boolean = false,
) : Closeable {

    private val zip = ZipOutputStream(outputFile.outputStream().buffered())

    init {
        if (encrypt) {
            runCatching { zip.close() }
            throw UnsupportedOperationException(
                "Encrypted CBZ writing is not supported on desktop yet (see core-archive/PORT_MANIFEST.md)",
            )
        }
    }

    fun write(file: File, entryName: String = file.name) {
        require(file.isFile) { "Not a file: $file" }
        zip.putNextEntry(ZipEntry(entryName))
        file.inputStream().use { it.copyTo(zip) }
        zip.closeEntry()
    }

    fun write(fileData: ByteArray, fileName: String) {
        zip.putNextEntry(ZipEntry(fileName))
        zip.write(fileData)
        zip.closeEntry()
    }

    override fun close() {
        zip.close()
    }
}
