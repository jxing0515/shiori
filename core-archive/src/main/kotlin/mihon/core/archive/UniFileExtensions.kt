package mihon.core.archive

import java.io.File

/**
 * JVM port of upstream `mihon.core.archive.UniFileExtensions` (UniFile + `Context` +
 * `ParcelFileDescriptor` -> plain `java.io.File`).
 */
fun File.archiveReader(): ArchiveReader = ArchiveReader(this)

fun File.epubReader(): EpubReader = EpubReader(archiveReader())
