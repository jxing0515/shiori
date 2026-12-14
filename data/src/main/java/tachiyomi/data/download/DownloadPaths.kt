package tachiyomi.data.download

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Layout + file naming for downloaded chapters (T12), aligned with Komikku's
 * `DownloadProvider.getChapterDirName` / `getValidChapterDirNames`
 * (`komikku/app/src/main/java/eu/kanade/tachiyomi/data/download/DownloadProvider.kt:211` and `:298`).
 *
 * ```
 * <data>/downloads/<sourceId>/<mangaTitle>-<mangaId>/<chapterDir>/page_0001.jpg
 * ```
 *
 * `chapterDir` has two generations; both stay readable forever:
 *
 * | generation | name | written by |
 * |---|---|---|
 * | current | `<scanlator>_<chapterName>-<chapterId>` | this version and later |
 * | legacy  | `<chapterName>-<chapterId>` | Shiori builds before the scanlator segment |
 *
 * The current rule mirrors Komikku: the chapter's scanlator (汉化组) is prefixed with `_`
 * (`DownloadProvider.kt:221-223`) and the combined name is sanitised as before
 * (`DiskUtil.buildValidFilename`, `komikku/core/common/src/main/kotlin/eu/kanade/tachiyomi/util/storage/DiskUtil.kt:140`,
 * capped at `MAX_FILE_NAME_BYTES - 11` = 229 UTF-8 bytes, `DownloadProvider.kt:224-225`).
 * Komikku additionally appends a 6-char URL hash (`DownloadProvider.kt:226`, off by default);
 * Shiori keeps its own `-<chapterId>` suffix instead, which is unique across chapters and
 * stable across restarts, so the hash is not adopted.
 *
 * Writes always use the current name. Reads never assume a single name: [chapterDirCandidates]
 * lists every form a chapter may have on disk in Komikku's order (`DownloadProvider.kt:302-313`)
 * — current directory, current `.cbz`, legacy directory, legacy `.cbz` — and
 * [resolveChapterStorage] returns the first one that exists. Old directories are therefore
 * never renamed, moved or deleted, and a chapter already on disk is not downloaded again.
 * A chapter stored as `.cbz` is a Komikku archive; [ArchivePages] serves its entries, so the
 * read side accepts both storage forms.
 *
 * Every segment is sanitised for Windows/macOS/Linux. The ids make the directory stable across
 * restarts and unique when two mangas/chapters share a title (names alone would collide).
 *
 * Page files are `page_%04d.<ext>`; the extension comes from the host's content type but a
 * resume never depends on guessing it: [existingPages] parses the index from whatever file is
 * already there.
 */
object DownloadPaths {

    /** Separator between the scanlator and the chapter name; Komikku joins them with `_` too. */
    const val SCANLATOR_SEPARATOR = "_"

    /**
     * Cap for the scanlator part.
     *
     * Komikku caps the whole directory name at `MAX_FILE_NAME_BYTES - 11` = 229 UTF-8 bytes
     * (11 reserved for the URL-hash suffix, `DownloadProvider.kt:224-225`,
     * `DiskUtil.kt:206`); Shiori caps each part instead so a long group name can never squeeze
     * the chapter name out of the path. The chapter name keeps its existing 60-char cap, unchanged.
     */
    const val MAX_SCANLATOR_LENGTH = 32

    private val ILLEGAL = Regex("""[\\/:*?"<>|\u0000-\u001f]""")
    private val WHITESPACE = Regex("""\s+""")
    private val PAGE_REGEX = Regex("""page_(\d+)\.[A-Za-z0-9]+""")
    private val EXTENSION_REGEX = Regex("""[A-Za-z0-9]+""")

    /** Lower-case extensions a `.cbz` entry may use to be a page image. */
    private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "avif", "bmp")

    const val PAGE_PREFIX = "page_"

    fun safeName(raw: String, maxLength: Int = 60): String {
        val cleaned = cleanSegment(raw).ifBlank { "untitled" }
        return truncate(cleaned, maxLength)
    }

    /**
     * The scanlator part of a chapter directory name, or `null` when the chapter has none.
     *
     * Returning `null` (instead of an empty string) is what keeps
     * [chapterDirName] from emitting a bare separator (`_Chapter 1-7`) or an empty segment.
     */
    fun scanlatorSegment(scanlator: String?): String? =
        cleanSegment(scanlator.orEmpty())
            .takeIf { it.isNotEmpty() }
            ?.let { truncate(it, MAX_SCANLATOR_LENGTH) }

    /**
     * Current generation: `<scanlator>_<chapterName>-<chapterId>`, or `<chapterName>-<chapterId>`
     * when the chapter has no scanlator (identical to the legacy name then).
     */
    fun chapterDirName(chapterName: String, scanlator: String?, chapterId: Long): String {
        val name = safeName(chapterName)
        val group = scanlatorSegment(scanlator)
        val base = if (group == null) name else "$group$SCANLATOR_SEPARATOR$name"
        return "$base-$chapterId"
    }

    /** Legacy generation (no scanlator): still read, never written. */
    fun legacyChapterDirName(chapterName: String, chapterId: Long): String =
        "${safeName(chapterName)}-$chapterId"

    /**
     * Every directory name a chapter may have used, most current first — the Shiori equivalent
     * of Komikku's `getValidChapterDirNames` (`DownloadProvider.kt:298`).
     *
     * Duplicates are collapsed: a chapter without scanlator yields exactly one name.
     */
    fun chapterDirNames(chapterName: String, scanlator: String?, chapterId: Long): List<String> {
        val current = chapterDirName(chapterName, scanlator, chapterId)
        val legacy = legacyChapterDirName(chapterName, chapterId)
        return if (current == legacy) listOf(current) else listOf(current, legacy)
    }

    /** Root of one manga's downloads: `<downloadsRoot>/<sourceId>/<mangaTitle>-<mangaId>`. */
    fun mangaDir(downloadsRoot: File, sourceId: Long, mangaTitle: String, mangaId: Long): File =
        File(File(downloadsRoot, safeName(sourceId.toString(), 24)), "${safeName(mangaTitle)}-$mangaId")

    /** Where the current generation writes: `<mangaDir>/<chapterDirName>`. */
    fun chapterDir(
        downloadsRoot: File,
        sourceId: Long,
        mangaTitle: String,
        mangaId: Long,
        chapterName: String,
        scanlator: String?,
        chapterId: Long,
    ): File = mangaDir(downloadsRoot, sourceId, mangaTitle, mangaId)
        .resolve(chapterDirName(chapterName, scanlator, chapterId))

    /**
     * Every on-disk form this chapter may have, in lookup order: current directory, current
     * `.cbz`, legacy directory, legacy `.cbz` (`DownloadProvider.kt:302-313`).
     *
     * Nothing here touches the filesystem; [resolveChapterStorage] picks the first hit.
     */
    fun chapterDirCandidates(
        downloadsRoot: File,
        sourceId: Long,
        mangaTitle: String,
        mangaId: Long,
        chapterName: String,
        scanlator: String?,
        chapterId: Long,
    ): List<File> {
        val directory = mangaDir(downloadsRoot, sourceId, mangaTitle, mangaId)
        return chapterDirNames(chapterName, scanlator, chapterId).flatMap { name ->
            listOf(File(directory, name), File(directory, "$name.cbz"))
        }
    }

    /**
     * Resolved storage for an existing chapter, or the current-generation directory that a new
     * download would use (so the returned [ChapterStorage.path] is always writable/readable).
     */
    fun chapterStorage(
        downloadsRoot: File,
        sourceId: Long,
        mangaTitle: String,
        mangaId: Long,
        chapterName: String,
        scanlator: String?,
        chapterId: Long,
    ): ChapterStorage {
        val candidates = chapterDirCandidates(
            downloadsRoot = downloadsRoot,
            sourceId = sourceId,
            mangaTitle = mangaTitle,
            mangaId = mangaId,
            chapterName = chapterName,
            scanlator = scanlator,
            chapterId = chapterId,
        )
        return resolveChapterStorage(candidates) ?: ChapterStorage.Directory(candidates.first())
    }

    /** First candidate that exists on disk, or `null` when the chapter is not downloaded. */
    fun resolveChapterStorage(candidates: List<File>): ChapterStorage? =
        candidates.firstNotNullOfOrNull { path ->
            when {
                path.isDirectory -> ChapterStorage.Directory(path)
                isArchive(path) -> ChapterStorage.Archive(path)
                else -> null
            }
        }

    /** True for an existing `.cbz` chapter archive (extension is matched case-insensitively). */
    fun isArchive(file: File): Boolean = file.isFile && file.extension.equals(ARCHIVE_EXTENSION, ignoreCase = true)

    /** Lower-case image extension of a file/archive entry name, or `null` when it is not a page. */
    fun pageExtensionOf(fileName: String): String? =
        fileName.substringAfterLast('.', missingDelimiterValue = "")
            .lowercase()
            .takeIf { it in IMAGE_EXTENSIONS }

    fun pageFileName(index: Int, contentType: String?): String =
        "$PAGE_PREFIX%04d.%s".format(index.coerceAtLeast(0), extensionFor(contentType))

    fun pageFile(directory: File, index: Int, contentType: String?): File =
        File(directory, pageFileName(index, contentType))

    fun pageIndex(fileName: String): Int? =
        PAGE_REGEX.matchEntire(fileName)?.groupValues?.get(1)?.toIntOrNull()

    /** index -> file for pages already on disk (ignores `.tmp` leftovers). */
    fun existingPages(directory: File): Map<Int, File> {
        if (!directory.isDirectory) return emptyMap()
        return directory.listFiles().orEmpty()
            .asSequence()
            .mapNotNull { file -> pageIndex(file.name)?.let { it to file } }
            .toMap()
    }

    /**
     * Writes via a sibling `.tmp` file + rename, so a killed process can never leave a
     * half-written page under the real name (resume would otherwise consider it complete).
     */
    fun writeAtomically(target: File, bytes: ByteArray) {
        val directory = target.parentFile ?: error("target has no parent: $target")
        directory.mkdirs()
        if (!directory.isDirectory) {
            throw DownloadException(
                DownloadErrorKind.STORAGE,
                "downloads path is not a directory: $directory",
            )
        }
        val tmp = File(directory, target.name + ".tmp")
        try {
            tmp.writeBytes(bytes)
            runCatching {
                Files.move(
                    tmp.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            }.onFailure {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (e: java.io.IOException) {
            tmp.delete()
            throw DownloadException(
                DownloadErrorKind.STORAGE,
                "failed to write ${target.name}: ${e.message}",
                e,
            )
        }
    }

    /** Removes leftover `.tmp` files from an interrupted atomic write. */
    fun cleanTemporaryFiles(directory: File) {
        directory.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".tmp") }
            ?.forEach { it.delete() }
    }

    fun extensionFor(contentType: String?): String {
        val mime = contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        return when {
            mime.endsWith("jpeg") || mime.endsWith("jpg") -> "jpg"
            mime.endsWith("png") -> "png"
            mime.endsWith("webp") -> "webp"
            mime.endsWith("gif") -> "gif"
            mime.endsWith("avif") -> "avif"
            mime.endsWith("bmp") -> "bmp"
            mime.startsWith("image/") -> "img"
            else -> "bin"
        }
    }

    /** Convenience for tests/readers: the extension of a produced file, if any. */
    fun extensionOf(file: File): String? =
        file.extension.takeIf { it.isNotBlank() && EXTENSION_REGEX.matches(it) }

    // --- internals ---------------------------------------------------------------------------

    /** Komikku's sanitiser equivalent: every Windows-illegal char becomes `_`, names are trimmed. */
    private fun cleanSegment(raw: String): String =
        raw.replace(ILLEGAL, "_")
            .replace(WHITESPACE, " ")
            .trim()
            .trimEnd('.', ' ')

    private fun truncate(value: String, maxLength: Int): String =
        if (value.length <= maxLength) value else value.take(maxLength).trimEnd('.', ' ')

    private const val ARCHIVE_EXTENSION = "cbz"
}

/**
 * Where a downloaded chapter actually lives on disk.
 *
 *  - [Directory]: Shiori's own layout, loose page images (`page_%04d.<ext>`) in a directory;
 *  - [Archive]: Komikku's layout, a `<name>.cbz` file next to where the directory would be.
 *
 * The archive is read-only from Shiori's point of view: it is never rewritten, renamed or
 * deleted by the download engine.
 */
sealed interface ChapterStorage {
    val path: File

    data class Directory(val directory: File) : ChapterStorage {
        override val path: File get() = directory
    }

    data class Archive(val archive: File) : ChapterStorage {
        override val path: File get() = archive
    }
}
