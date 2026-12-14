package app.shiori.desktop.local

import app.shiori.ui.model.CataloguePage
import app.shiori.ui.model.ChapterItem
import app.shiori.ui.model.MangaDetails
import app.shiori.ui.model.MangaStatus
import app.shiori.ui.model.MangaSummary
import app.shiori.ui.model.SourceRef
import app.shiori.ui.reader.ReaderPage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.zip.ZipFile

/**
 * T77: the local source (upstream `source-local`).
 *
 * Upstream reads a folder through SAF (`UniFile`) and hands pages to Coil; the desktop engine has
 * neither, so the same **structure and rules** are kept and only the file access is swapped:
 *
 *  - `Archive`/`Format` semantics: a manga is one directory, a chapter is an archive file, an
 *    EPUB, a sub-directory of images, or the images sitting directly in the manga directory
 *    (ported from `komikku/source-local/.../io/Archive.kt` + `Format.kt`);
 *  - format lists are the upstream ones (`zip`, `cbz`, `rar`, `cbr`, `7z`, `cb7`, `tar`, `cbt`,
 *    `epub`); only ZIP/CBZ (and image directories) are decodable without the Android archive
 *    stack, the rest answer with an explicit "not supported on desktop" instead of an empty page;
 *  - chapter order is natural order (upstream `NaturalOrderComparator`), names lose their
 *    extension, and a leading number is parsed into `chapterNumber`.
 *
 * URLs are `file:` URIs of the underlying directory/file, which keeps library keys stable and
 * lets the reader reuse the existing `file:` image path (the engine only serves files under its
 * data directory or under this configured root).
 */
class LocalSource(private val dataDir: File) {

    /**
     * Upstream `StorageManager.getLocalSourceDirectory()` = `<base>/local`, created by the app.
     * The desktop analog is `<engine data>/local`; there is no folder picker, matching upstream.
     */
    private fun root(): Path {
        val dir = dataDir.toPath().resolve("local")
        Files.createDirectories(dir)
        return dir
    }

    companion object {
        const val SOURCE_ID = "local"
        const val DISPLAY_NAME = "本地图源"

        private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "avif", "bmp")
        private val ARCHIVE_EXTENSIONS = setOf("zip", "cbz", "rar", "cbr", "7z", "cb7", "tar", "cbt")
        private const val EPUB_EXTENSION = "epub"
        private const val PAGE_SIZE = 30
        private const val IMAGES_FRAGMENT = "images"
    }

    fun directory(): Path = root()

    fun sourceRef(): SourceRef = SourceRef(
        id = SOURCE_ID,
        name = DISPLAY_NAME,
        lang = "other",
        extension = "内置",
        supportsLatest = true,
    )

    suspend fun browse(page: Int, order: app.shiori.ui.model.BrowseOrder): CataloguePage = withContext(Dispatchers.IO) {
        val root = root()
        val sorted = when (order) {
            app.shiori.ui.model.BrowseOrder.POPULAR ->
                series(root).sortedWith(Comparator { a, b -> naturalCompare(a.summary.title, b.summary.title) })
            app.shiori.ui.model.BrowseOrder.LATEST ->
                series(root).sortedByDescending { item ->
                    runCatching { Files.getLastModifiedTime(item.dir).toMillis() }.getOrDefault(0L)
                }
        }
        paginate(sorted.map { it.summary }, page)
    }

    /** Series count for the empty state / diagnostics. */
    fun seriesCount(): Int = runCatching { series(root()).size }.getOrDefault(0)

    suspend fun search(query: String, page: Int): CataloguePage = withContext(Dispatchers.IO) {
        val root = root()
        val needle = query.trim()
        if (needle.isEmpty()) return@withContext CataloguePage(emptyList(), false)
        paginate(series(root).filter { it.summary.title.contains(needle, ignoreCase = true) }.map { it.summary }, page)
    }

    suspend fun details(mangaUrl: String): MangaDetails = withContext(Dispatchers.IO) {
        val dir = seriesDir(root(), mangaUrl)
        val chapters = chaptersOf(dir)
        val summary = summaryOf(dir, chapters.size)
        MangaDetails(
            manga = summary,
            chapters = chapters.map { it.item },
            sourceManga = summary,
        )
    }

    suspend fun pages(mangaUrl: String, chapterUrl: String): List<ReaderPage> = withContext(Dispatchers.IO) {
        val root = root()
        val series = seriesDir(root, mangaUrl)
        val chapter = chapterPath(series, chapterUrl)
        val files = when {
            chapter.fragment == IMAGES_FRAGMENT -> imagesIn(series)
            Files.isDirectory(chapter.path) -> imagesIn(chapter.path)
            else -> archivePages(series, chapter.path)
        }
        if (files.isEmpty()) throw LocalSourceException("这一章没有可显示的图片")
        files.mapIndexed { index, file ->
            ReaderPage(index = index, number = index + 1, url = file.toUri().toString())
        }
    }

    // --- scanning ------------------------------------------------------------------------

    private class Series(val dir: Path, val summary: MangaSummary, val chapters: List<Chapter>)

    private class Chapter(val url: String, val name: String, val item: ChapterItem)

    private fun series(root: Path): List<Series> = Files.list(root).use { stream ->
        stream.filter { Files.isDirectory(it) && !it.fileName.toString().startsWith(".") }
            .map { dir ->
                val chapters = runCatching { chaptersOf(dir) }.getOrDefault(emptyList())
                Series(dir, summaryOf(dir, chapters.size), chapters)
            }
            .sorted(Comparator { a, b -> naturalCompare(a.summary.title, b.summary.title) })
            .toList()
    }

    private fun summaryOf(dir: Path, chapterCount: Int): MangaSummary = MangaSummary(
        sourceId = SOURCE_ID,
        url = dir.toUri().toString(),
        title = dir.fileName.toString(),
        description = "本地文件夹 · $chapterCount 个章节",
        status = MangaStatus.UNKNOWN,
        chapterCount = chapterCount,
        coverSeed = dir.fileName.toString().hashCode(),
    )

    private fun chaptersOf(dir: Path): List<Chapter> {
        val entries = Files.list(dir).use { stream -> stream.toList() }
        val chapters = mutableListOf<Chapter>()
        val archives = entries.filter { Files.isRegularFile(it) && chapterExtension(it) != null }
            .sortedWith(Comparator { a, b -> naturalCompare(a.fileName.toString(), b.fileName.toString()) })
        archives.forEach { file ->
            val ext = chapterExtension(file)!!
            val name = file.fileName.toString().removeSuffix(".$ext")
            chapters += Chapter(
                url = file.toUri().toString(),
                name = name,
                item = ChapterItem(
                    url = file.toUri().toString(),
                    name = name,
                    chapterNumber = chapterNumberIn(name),
                    uploadedAt = runCatching { Files.getLastModifiedTime(file).toMillis() }.getOrDefault(0L),
                    pageCount = pageCountOf(file, ext),
                ),
            )
        }
        val imageDirs = entries.filter { Files.isDirectory(it) && imagesIn(it).isNotEmpty() }
            .sortedWith(Comparator { a, b -> naturalCompare(a.fileName.toString(), b.fileName.toString()) })
        imageDirs.forEach { sub ->
            val name = sub.fileName.toString()
            chapters += Chapter(
                url = sub.toUri().toString(),
                name = name,
                item = ChapterItem(
                    url = sub.toUri().toString(),
                    name = name,
                    chapterNumber = chapterNumberIn(name),
                    uploadedAt = runCatching { Files.getLastModifiedTime(sub).toMillis() }.getOrDefault(0L),
                    pageCount = imagesIn(sub).size,
                ),
            )
        }
        val loose = imagesIn(dir)
        if (loose.isNotEmpty()) {
            val url = dir.toUri().toString() + "#" + IMAGES_FRAGMENT
            chapters += Chapter(
                url = url,
                name = "第 1 话",
                item = ChapterItem(url = url, name = "第 1 话", pageCount = loose.size),
            )
        }
        return chapters.sortedWith(Comparator { a, b -> naturalCompare(a.name, b.name) })
    }

    private fun chapterExtension(file: Path): String? {
        val ext = file.fileName.toString().substringAfterLast('.', "").lowercase()
        return ext.takeIf { it in ARCHIVE_EXTENSIONS || it == EPUB_EXTENSION }
    }

    private fun pageCountOf(file: Path, ext: String): Int = when (ext) {
        "zip", "cbz" -> runCatching {
            ZipFile(file.toFile()).use { zip -> zip.entries().asSequence().count { !it.isDirectory && isImage(it.name) } }
        }.getOrDefault(0)
        EPUB_EXTENSION -> 0
        else -> 0
    }

    private fun imagesIn(dir: Path): List<Path> = if (!Files.isDirectory(dir)) {
        emptyList()
    } else {
        Files.list(dir).use { stream ->
            stream.filter { Files.isRegularFile(it) && isImage(it.fileName.toString()) }
                .sorted(Comparator { a, b -> naturalCompare(a.fileName.toString(), b.fileName.toString()) })
                .toList()
        }
    }

    private fun isImage(name: String): Boolean =
        name.substringAfterLast('.', "").lowercase() in IMAGE_EXTENSIONS

    // --- archives ------------------------------------------------------------------------

    private fun archivePages(series: Path, archive: Path): List<Path> {
        val ext = archive.fileName.toString().substringAfterLast('.', "").lowercase()
        if (ext == EPUB_EXTENSION) throw LocalSourceException("桌面端暂不支持 EPUB 章节")
        if (ext !in setOf("zip", "cbz")) {
            throw LocalSourceException("桌面端暂不支持 ${ext.uppercase()} 压缩包；请转换为 ZIP/CBZ 或图片文件夹")
        }
        val cacheRoot = dataDir.toPath().resolve("cache/local").resolve(Integer.toHexString(series.fileName.toString().hashCode()))
        Files.createDirectories(cacheRoot)
        val pages = mutableListOf<Path>()
        ZipFile(archive.toFile()).use { zip ->
            val entries = zip.entries().asSequence()
                .filter { !it.isDirectory && isImage(it.name) }
                .sortedWith(Comparator { a, b -> naturalCompare(a.name, b.name) })
                .toList()
            if (entries.size > 10_000) throw LocalSourceException("压缩包内图片过多（${entries.size}）")
            entries.forEachIndexed { index, entry ->
                val safe = entry.name.substringAfterLast('/').replace(Regex("[^A-Za-z0-9._-]"), "_")
                val target = cacheRoot.resolve("%05d-%s".format(index, safe.ifBlank { "page" }))
                if (!Files.exists(target)) {
                    zip.getInputStream(entry).use { input ->
                        Files.newOutputStream(target).use { output -> input.copyTo(output) }
                    }
                }
                pages.add(target)
            }
        }
        return pages
    }

    // --- validation ----------------------------------------------------------------------

    private fun seriesDir(root: Path, mangaUrl: String): Path {
        val path = pathsOf(mangaUrl).first
        val normalized = path.toAbsolutePath().normalize()
        if (!normalized.startsWith(root)) throw LocalSourceException("路径不在本地文件夹内：$mangaUrl")
        if (!Files.isDirectory(normalized)) throw LocalSourceException("作品文件夹不存在：$normalized")
        return normalized
    }

    private class ChapterPath(val path: Path, val fragment: String)

    private fun chapterPath(series: Path, chapterUrl: String): ChapterPath {
        val uri = runCatching { java.net.URI(chapterUrl) }.getOrNull()
            ?: throw LocalSourceException("章节地址无效：$chapterUrl")
        val path = Paths.get(uri).toAbsolutePath().normalize()
        val fragment = uri.fragment ?: ""
        if (!path.startsWith(series)) throw LocalSourceException("章节不在作品文件夹内：$chapterUrl")
        if (!Files.exists(path)) throw LocalSourceException("章节不存在：$path")
        return ChapterPath(path, fragment)
    }

    private fun pathsOf(url: String): Pair<Path, String> {
        val uri = runCatching { java.net.URI(url) }.getOrNull()
            ?: throw LocalSourceException("地址无效：$url")
        return Paths.get(uri).toAbsolutePath().normalize() to (uri.fragment ?: "")
    }

    private fun chapterNumberIn(name: String): Float? =
        Regex("(\\d+(?:\\.\\d+)?)").find(name)?.groupValues?.get(1)?.toFloatOrNull()

    private fun paginate(items: List<MangaSummary>, page: Int): CataloguePage {
        val from = (page - 1).coerceAtLeast(0) * PAGE_SIZE
        if (from >= items.size) return CataloguePage(emptyList(), false)
        val slice = items.subList(from, minOf(items.size, from + PAGE_SIZE))
        return CataloguePage(slice, from + slice.size < items.size)
    }

    private fun configFile(dataDir: File): Path = dataDir.toPath().resolve("local-source.txt")

    /** Natural order: `2 < 10`, matching upstream's `NaturalOrderComparator`. */
    private fun naturalCompare(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            val ca = a[i]
            val cb = b[j]
            if (ca.isDigit() && cb.isDigit()) {
                var ni = i
                var nj = j
                while (ni < a.length && a[ni].isDigit()) ni++
                while (nj < b.length && b[nj].isDigit()) nj++
                val da = a.substring(i, ni).trimStart('0').ifEmpty { "0" }
                val db = b.substring(j, nj).trimStart('0').ifEmpty { "0" }
                val byLength = da.length.compareTo(db.length)
                if (byLength != 0) return byLength
                val byValue = da.compareTo(db)
                if (byValue != 0) return byValue
                i = ni
                j = nj
                continue
            }
            val cmp = ca.lowercaseChar().compareTo(cb.lowercaseChar())
            if (cmp != 0) return cmp
            i++
            j++
        }
        return (a.length - i).compareTo(b.length - j)
    }

}

class LocalSourceException(message: String) : Exception(message)
