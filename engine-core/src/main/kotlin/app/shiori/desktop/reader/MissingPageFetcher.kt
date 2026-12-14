package app.shiori.desktop.reader

import app.shiori.desktop.source.MissingPageUrls
import coil3.ImageLoader
import coil3.Uri
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.request.Options
import java.io.IOException
import java.net.URI

/**
 * T13 — makes "this page is not downloaded and we are offline" an explicit, readable failure
 * instead of Coil's generic "Unable to create a fetcher that supports: …".
 *
 * The offline page source encodes such pages as [MissingPageUrls] placeholders; this fetcher
 * recognises that scheme and throws an [IOException] whose message the reader renders inline
 * ("第 N 页未下载…"), so a partially downloaded chapter is fully browsable with clearly marked
 * gaps rather than a crash or an endless spinner.
 */
class MissingPageFetcher(
    private val pageNumber: Int,
    private val chapterUrl: String?,
) : Fetcher {

    override suspend fun fetch(): FetchResult {
        throw IOException(
            buildString {
                append("第 $pageNumber 页未下载，且当前无法连接扩展宿主（离线）")
                if (!chapterUrl.isNullOrBlank()) append("\n$chapterUrl")
            },
        )
    }

    class Factory : Fetcher.Factory<Uri> {
        override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? {
            val model = data.toString()
            val pageNumber = MissingPageUrls.parse(model) ?: return null
            return MissingPageFetcher(pageNumber, MissingPageUrls.chapterOf(model))
        }
    }
}

/** Parses a missing-page marker without going through Coil (tests, diagnostics). */
fun missingPageNumberOf(url: String): Int? = MissingPageUrls.parse(url)

/** True when [url] is a missing-page marker produced by the offline reader. */
fun isMissingPageUrl(url: String): Boolean {
    val scheme = runCatching { URI(url).scheme }.getOrNull() ?: return false
    return MissingPageUrls.SCHEME.equals(scheme, ignoreCase = true)
}
