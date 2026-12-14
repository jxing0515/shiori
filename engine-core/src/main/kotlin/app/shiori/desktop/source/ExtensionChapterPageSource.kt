package app.shiori.desktop.source

import app.shiori.desktop.reader.HostPageUrls
import app.shiori.sourcehost.api.SourceHostApi
import app.shiori.ui.reader.ChapterPageSource
import app.shiori.ui.reader.ReaderPage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import shiori.log.JvmLog
import shiori.log.JvmLogLevel
import java.io.File

/**
 * Real chapter pages through the lightweight extension host — T5 wiring point #1.
 *
 * `pageList` is one host call per chapter (fast); the bytes are fetched lazily by Coil through
 * [app.shiori.desktop.reader.HostPageFetcher], so opening a 200-page chapter does not block until
 * every page downloaded. Coil's configured disk cache (`<data>/cache/images`) then serves a
 * re-read or a restart without touching the network.
 *
 * The page URL handed to the reader is `shiori-host://...` (see [HostPageUrls]); the Coil fetcher
 * maps it back to the source id + original page URL, which is exactly what `SourceHostApi`
 * expects.
 */
class ExtensionChapterPageSource(
    private val host: SourceHostApi,
) : ChapterPageSource {

    /** Pages are downloaded on demand, so the data directory is not needed here. */
    @Suppress("unused")
    private val cacheDirHint: File? = null

    override val description: String = "扩展宿主（按需下载，Coil 磁盘缓存）"

    override val isDemo: Boolean = false

    override suspend fun pages(
        sourceId: String,
        mangaUrl: String,
        chapterUrl: String,
    ): List<ReaderPage> = withContext(Dispatchers.IO) {
        val dtos = host.pageList(sourceId, chapterUrl)
        JvmLog.log(
            JvmLogLevel.INFO.priority,
            "ExtensionChapterPageSource",
            "source=$sourceId chapter=$chapterUrl pages=${dtos.size}",
        )
        dtos.mapIndexed { position, dto ->
            // Prefer the absolute image URL surfaced by the host; fall back to Page.url (some
            // extensions put the absolute URL there already).
            val target = dto.imageUrl.takeIf { it.isNotBlank() } ?: dto.url
            ReaderPage(
                index = dto.index.takeIf { it >= 0 } ?: position,
                number = (dto.index.takeIf { it >= 0 } ?: position) + 1,
                url = HostPageUrls.encode(sourceId, target),
                // Height reservation only; the real aspect ratio is known after decode. Manga
                // pages are portrait, so a 2:3-ish hint avoids a large layout jump.
                aspectRatio = DEFAULT_ASPECT_RATIO,
            )
        }
    }

    companion object {
        const val DEFAULT_ASPECT_RATIO = 0.72f
    }
}
