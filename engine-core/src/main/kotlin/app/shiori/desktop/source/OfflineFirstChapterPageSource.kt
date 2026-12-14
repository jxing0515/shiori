package app.shiori.desktop.source

import app.shiori.desktop.reader.readerUrl
import app.shiori.ui.reader.ChapterPageSource
import app.shiori.ui.reader.ReaderPage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import shiori.log.JvmLog
import shiori.log.JvmLogLevel
import tachiyomi.data.download.DownloadEngine
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.manga.repository.MangaRepository
import java.io.File
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * T13 — offline-first chapter pages.
 *
 * Wraps the host-backed [ChapterPageSource] with the T12 download engine so a downloaded chapter
 * reads from disk and never needs the extension host:
 *
 * ```
 * chapterUrl ──▶ chapterId (DB) ──▶ DownloadEngine.downloadedChapter()
 *                                     │
 *              fully downloaded ──────┴─▶ local files only   (host not contacted at all)
 *              partially downloaded ────┬─▶ online : host page list, local files where present
 *                                       └─▶ offline: local files + explicit "not downloaded" pages
 *              nothing downloaded ──────▶ host page list (unchanged behaviour)
 * ```
 *
 * Contract notes (the [ChapterPageSource] seam is unchanged, so the reader/UI does not change):
 *
 *  - a **complete** download short-circuits before the host is called, so a stopped/unreachable
 *    host cannot make the reader hang or spin;
 *  - the host call is bounded by [REMOTE_TIMEOUT_MS]; a timeout is treated as "offline";
 *  - local page URLs are normalised with [readerUrl] (`file:///C:/...`), the form Coil 3's JVM
 *    `file:` fetcher understands — see T5's `scheme=file:/E` pitfall;
 *  - files that disappeared (deleted outside Shiori) are treated as missing: online they fall back
 *    to the host URL, offline they become a [MissingPageUrls] placeholder that renders an explicit
 *    "page not available offline" error instead of crashing the chapter;
 *  - when nothing is available (not downloaded + host unreachable) this throws
 *    [ChapterOfflineException]; the reader already renders that as an error with retry/back.
 *
 * The chapter id is resolved through the database ([ChapterIdResolver]) because the page source's
 * contract only carries URLs while the download engine is keyed by row id.
 */
class OfflineFirstChapterPageSource(
    private val remote: ChapterPageSource,
    private val downloads: DownloadEngine,
    private val chapterIds: ChapterIdResolver,
) : ChapterPageSource {

    override val description: String = "离线优先：已下载章节读本地文件，其余经扩展宿主"

    override val isDemo: Boolean = false

    override suspend fun pages(
        sourceId: String,
        mangaUrl: String,
        chapterUrl: String,
    ): List<ReaderPage> = withContext(Dispatchers.IO) {
        val chapterId = runCatching { chapterIds.chapterIdOf(sourceId, mangaUrl, chapterUrl) }
            .getOrNull()
        val local = if (chapterId != null) localPages(chapterId) else LocalPages.EMPTY

        // 1. Complete download: no host call at all (works with the host process gone).
        if (local.isComplete) {
            JvmLog.log(
                JvmLogLevel.DEBUG.priority,
                TAG,
                "offline hit: chapter=$chapterId pages=${local.totalPages}",
            )
            return@withContext local.toReaderPages(chapterUrl)
        }

        // 2. Ask the host for the authoritative page list (bounded: never spin forever).
        val remotePages = withTimeoutOrNull(REMOTE_TIMEOUT_MS) {
            runCatching { remote.pages(sourceId, mangaUrl, chapterUrl) }
                .onFailure { error ->
                    JvmLog.log(
                        JvmLogLevel.WARN.priority,
                        TAG,
                        "host page list failed chapter=$chapterUrl: ${error.message}",
                    )
                }
                .getOrNull()
        }

        if (remotePages != null) {
            // Online: keep the host's ordering/count, swap in local files where they exist.
            return@withContext remotePages.map { page ->
                local.files[page.index]
                    ?.takeIf { it.isUsable() }
                    ?.let { page.copy(url = it.readerUrl()) }
                    ?: page
            }
        }

        // 3. Offline. Nothing on disk -> the reader shows its error state (retry/back), no crash.
        if (local.files.isEmpty()) {
            throw ChapterOfflineException(
                "章节尚未下载，且扩展宿主当前不可用（离线）：$chapterUrl",
            )
        }

        // 4. Offline + partial: readable pages stay readable, the rest is an explicit placeholder.
        JvmLog.log(
            JvmLogLevel.WARN.priority,
            TAG,
            "offline partial: chapter=$chapterId have=${local.files.size} of=${local.totalPages}",
        )
        local.toReaderPages(chapterUrl)
    }

    // --- local pages ----------------------------------------------------------------------

    private suspend fun localPages(chapterId: Long): LocalPages {
        // Any storage failure degrades to "no local pages" instead of breaking the chapter.
        val downloaded = runCatching { downloads.downloadedChapter(chapterId) }.getOrNull()
            ?: return LocalPages.EMPTY
        val row = runCatching { downloads.statusOf(chapterId) }.getOrNull()

        val existing = downloaded.pages
            .filter { it.file.isUsable() }
            .associate { it.index to it.file }
        if (existing.isEmpty()) return LocalPages.EMPTY

        return LocalPages(
            files = existing,
            // Row page count is what the download planned; it lets a partial/offline chapter keep
            // the real page count instead of pretending the missing tail does not exist.
            totalPages = row?.totalPages?.takeIf { it > 0 } ?: 0,
        )
    }

    /** A page is usable only when it is still a non-empty regular file (external deletes). */
    private fun File.isUsable(): Boolean = isFile && length() > 0

    private data class LocalPages(
        val files: Map<Int, File>,
        val totalPages: Int,
    ) {
        val isComplete: Boolean
            get() = totalPages > 0 && files.size >= totalPages && (0 until totalPages).all { files.containsKey(it) }

        fun toReaderPages(chapterUrl: String): List<ReaderPage> {
            val total = maxOf(totalPages, (files.keys.maxOrNull() ?: -1) + 1)
            return (0 until total).map { index ->
                val number = index + 1
                val file = files[index]
                if (file != null) {
                    ReaderPage(index = index, number = number, url = file.readerUrl())
                } else {
                    ReaderPage(
                        index = index,
                        number = number,
                        url = MissingPageUrls.encode(chapterUrl, number),
                    )
                }
            }
        }

        companion object {
            val EMPTY: LocalPages = LocalPages(emptyMap(), 0)
        }
    }

    companion object {
        private const val TAG = "OfflineReading"

        /** Upper bound for one host page-list call; beyond this the reader treats it as offline. */
        private const val REMOTE_TIMEOUT_MS: Long = 30_000
    }
}

/**
 * Thrown when a chapter can be read neither from disk nor from the host.
 *
 * It is a normal exception (not an Error): the reader's page loading catches everything and turns
 * it into an inline error with retry/back, so the app never crashes and never spins forever.
 */
class ChapterOfflineException(message: String) : RuntimeException(message)

/**
 * `chapterUrl -> chapter id` lookup used to address the download store.
 *
 * The page source only gets URLs, but downloads are keyed by `Chapter.id`; this keeps the mapping
 * in one place and lets tests substitute an in-memory resolver.
 */
fun interface ChapterIdResolver {
    suspend fun chapterIdOf(sourceId: String, mangaUrl: String, chapterUrl: String): Long?
}

/** SQL-backed resolver: same repositories the rest of the app uses, no path guessing. */
class SqlChapterIdResolver(
    private val mangaRepository: MangaRepository,
    private val chapterRepository: ChapterRepository,
    /** Same source-id mapping the catalogue/progress bridge uses (T6's `SourceKeys.resolver()`). */
    private val sourceKey: (String) -> Long,
) : ChapterIdResolver {

    override suspend fun chapterIdOf(
        sourceId: String,
        mangaUrl: String,
        chapterUrl: String,
    ): Long? {
        val manga = mangaRepository.getMangaByUrlAndSourceId(mangaUrl, sourceKey(sourceId))
            ?: return null
        return chapterRepository.getChapterByUrlAndMangaId(chapterUrl, manga.id)?.id
    }
}

/**
 * URL scheme for "this page is not available offline".
 *
 * It is not a real image URL: [app.shiori.desktop.reader.MissingPageFetcher] turns it into a
 * readable failure ("第 N 页未下载…"), which `ReaderPageImage` shows inline. The chapter URL is kept
 * in the query so the message/screenshot can name the chapter, and so Coil's cache key stays
 * unique per chapter.
 */
object MissingPageUrls {

    const val SCHEME = "shiori-missing"
    private const val AUTHORITY = "page"

    fun encode(chapterUrl: String, pageNumber: Int): String =
        "$SCHEME://$AUTHORITY/$pageNumber?chapter=" +
            URLEncoder.encode(chapterUrl, Charsets.UTF_8)

    /** Returns the page number when [model] is a missing-page marker. */
    fun parse(model: String): Int? {
        val uri = runCatching { URI(model) }.getOrNull() ?: return null
        if (!SCHEME.equals(uri.scheme, ignoreCase = true)) return null
        if (!AUTHORITY.equals(uri.authority, ignoreCase = true)) return null
        return uri.path?.removePrefix("/")?.toIntOrNull()
    }

    fun chapterOf(model: String): String? {
        val uri = runCatching { URI(model) }.getOrNull() ?: return null
        val query = uri.rawQuery ?: return null
        val encoded = query.removePrefix("chapter=")
        return runCatching { URLDecoder.decode(encoded, Charsets.UTF_8) }.getOrNull()
    }
}

