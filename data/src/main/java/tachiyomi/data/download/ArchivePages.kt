package tachiyomi.data.download

import eu.kanade.tachiyomi.util.lang.compareToCaseInsensitiveNaturalOrder
import logcat.LogPriority
import mihon.core.archive.ArchiveReader
import tachiyomi.core.common.util.system.logcat
import java.io.File
import java.io.IOException

/**
 * Pages of a chapter stored as a `.cbz` archive (Komikku's layout).
 *
 * Shiori writes loose pages only — packing downloads into CBZ is still P2 — but the read side has
 * to accept archives, because Komikku's valid chapter names include `<name>.cbz`
 * (`DownloadProvider.kt:302-313`, `getValidChapterDirNames`) and a downloaded chapter must stay
 * readable whichever form it is in. The archive itself is never modified.
 *
 * Entries are extracted once into [cacheRoot] under a key derived from the archive's absolute
 * path, size and modification time. Extracted files use Shiori's own page layout
 * (`page_%04d.<ext>`, page order = case-insensitive natural order of the entry names, as
 * Komikku's `ArchivePageLoader` sorts them), so [DownloadPaths.existingPages] and the reader's
 * `file:` URLs work unchanged. Extraction is idempotent and published by renaming a staging
 * directory, so a killed process can never leave a half-extracted chapter that looks complete.
 *
 * The cache is derived data: deleting it only costs one re-extraction.
 */
internal class ArchivePages(private val cacheRoot: File) {

    /** Page index -> extracted file; empty when [archive] is not a readable image archive. */
    fun pages(archive: File): Map<Int, File> {
        val directory = cacheDirectory(archive)
        if (!extractIfNeeded(archive, directory)) return emptyMap()
        return DownloadPaths.existingPages(directory)
    }

    private fun cacheDirectory(archive: File): File {
        // The identity includes size + mtime, so a rewritten archive never reuses stale pages.
        val key = buildString {
            append(archive.absolutePath.hashCode().toUInt().toString(16))
            append('-').append(archive.length())
            append('-').append(archive.lastModified())
        }
        return File(cacheRoot, key)
    }

    private fun extractIfNeeded(archive: File, directory: File): Boolean {
        if (File(directory, MARKER).isFile) return true

        cacheRoot.mkdirs()
        val staging = File(cacheRoot, "${directory.name}.tmp-${System.nanoTime()}")
        return try {
            // A directory without the marker is an interrupted extraction; derived data, so it is
            // safe to rebuild it from scratch.
            if (directory.exists()) directory.deleteRecursively()
            if (!staging.mkdirs()) return false

            val extracted = extract(archive, staging)
            if (extracted == 0) {
                staging.deleteRecursively()
                return false
            }

            File(staging, MARKER).writeText(extracted.toString())
            if (staging.renameTo(directory)) {
                true
            } else {
                // Another reader published the same archive first; its files are equivalent.
                staging.deleteRecursively()
                File(directory, MARKER).isFile
            }
        } catch (e: IOException) {
            staging.deleteRecursively()
            logcat(LogPriority.WARN, e) { "Failed to read chapter archive ${archive.path}" }
            false
        }
    }

    private fun extract(archive: File, directory: File): Int = ArchiveReader(archive).use { reader ->
        var index = 0
        reader.useEntries { entries ->
            entries.asSequence()
                .filter { entry -> entry.isFile && isPageEntry(entry.name) }
                .sortedWith { first, second ->
                    first.name.compareToCaseInsensitiveNaturalOrder(second.name)
                }
                .forEach { entry ->
                    val extension = DownloadPaths.pageExtensionOf(entry.name) ?: "img"
                    val target = File(
                        directory,
                        "%s%04d.%s".format(DownloadPaths.PAGE_PREFIX, index, extension),
                    )
                    reader.getInputStream(entry.name)?.use { input ->
                        target.outputStream().use { output -> input.copyTo(output) }
                    }
                    if (target.isFile && target.length() > 0L) index++ else target.delete()
                }
        }
        index
    }

    /** Image entries only; archive junk (`__MACOSX/`, AppleDouble `._*`) is not a page. */
    private fun isPageEntry(name: String): Boolean {
        if (DownloadPaths.pageExtensionOf(name) == null) return false
        val baseName = name.substringAfterLast('/')
        return !name.startsWith("__MACOSX/") && !baseName.startsWith(".")
    }

    private companion object {
        const val MARKER = ".extracted"
    }
}

/**
 * Default location for pages extracted from `.cbz` chapters.
 *
 * The desktop runtime passes its own cache directory (`<dataDir>/cache/archive-pages`) so
 * "清除缓存" also clears this; tests and embedded uses fall back to the OS temp directory.
 */
fun defaultArchiveCacheRoot(): File = File(System.getProperty("java.io.tmpdir"), "shiori-archive-pages")
