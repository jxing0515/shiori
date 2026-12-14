package mihon.core.archive

import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.util.zip.ZipFile

/**
 * JVM port of upstream `mihon.core.archive.ArchiveReader`.
 *
 * Upstream mmaps a `ParcelFileDescriptor` and drives libarchive through JNI, plus
 * Android Keystore for encrypted CBZ. On desktop (ADR-0001 D3: "CBZ/ZIP first") the same
 * public surface is served by `java.util.zip.ZipFile`:
 *
 * - [size], [archiveHashCode], [useEntries], [getInputStream], [close] keep their meaning;
 * - [encrypted] is always false and [wrongPassword] always null — AES-encrypted CBZ is not
 *   supported yet (CbzCrypto port is deferred, see core-archive/PORT_MANIFEST.md).
 *
 * `EpubReader` is upstream-verbatim and only depends on this API.
 */
class ArchiveReader(
    file: File,
) : Closeable {

    private val zipFile: ZipFile = ZipFile(file)

    val size: Long = file.length()

    var encrypted: Boolean = false
        private set

    var wrongPassword: Boolean? = null
        private set

    val archiveHashCode: Int = file.path.hashCode()

    inline fun <T> useEntries(block: (Sequence<ArchiveEntry>) -> T): T = block(entries())

    fun entries(): Sequence<ArchiveEntry> = zipFile.entries().asSequence().map { entry ->
        ArchiveEntry(
            name = entry.name,
            isFile = !entry.isDirectory,
            isEncrypted = false,
        )
    }

    fun getInputStream(entryName: String): InputStream? {
        val entry = zipFile.getEntry(entryName) ?: return null
        if (entry.isDirectory) return null
        return zipFile.getInputStream(entry)
    }

    override fun close() {
        zipFile.close()
    }
}
