package app.shiori.desktop.reader

import coil3.ImageLoader
import coil3.Uri
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import okio.Buffer
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Coil 3 fetcher for extension-host pages.
 *
 * The reader hands Coil a page URL string; for real sources that URL is produced by
 * [app.shiori.desktop.source.ExtensionChapterPageSource] and looks like
 * `shiori-host://<sourceId>/<url-encoded page url>`.
 *
 * Why not give Coil the raw `https://...` page URL?
 *
 *  - the extension host downloads images through the extension's own OkHttp client, which carries
 *    the source's cookies / user agent / headers (many Chinese sources reject hot-linked images);
 *  - failures are reported through the same typed `SourceHostException` path as everything else;
 *  - Coil's own disk cache still applies (the fetched bytes are cached under this URL).
 *
 * This keeps the "page source -> Coil -> screen" chain intact instead of pre-downloading a whole
 * chapter before the reader can open it.
 */
class HostPageFetcher(
    private val sourceId: String,
    private val pageUrl: String,
    private val options: Options,
    private val download: suspend (sourceId: String, pageUrl: String) -> ByteArray,
) : Fetcher {

    override suspend fun fetch(): FetchResult {
        val bytes = download(sourceId, pageUrl)
        return SourceFetchResult(
            source = ImageSource(source = Buffer().write(bytes), fileSystem = options.fileSystem),
            mimeType = null,
            dataSource = DataSource.NETWORK,
        )
    }

    class Factory(
        private val download: suspend (sourceId: String, pageUrl: String) -> ByteArray,
    ) : Fetcher.Factory<Uri> {
        override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? {
            val (sourceId, pageUrl) = HostPageUrls.parse(data.toString()) ?: return null
            return HostPageFetcher(sourceId, pageUrl, options, download)
        }
    }
}

/**
 * URL scheme used between the page source and the Coil fetcher.
 *
 * `shiori-host://<sourceId>/<percent-encoded original page url>`. The source id and page URL are
 * both part of Coil's cache key, so two sources exposing the same URL never collide.
 */
object HostPageUrls {

    const val SCHEME = "shiori-host"

    fun encode(sourceId: String, pageUrl: String): String =
        "$SCHEME://$sourceId/${URLEncoder.encode(pageUrl, Charsets.UTF_8)}"

    fun parse(model: String): Pair<String, String>? {
        val uri = runCatching { URI(model) }.getOrNull() ?: return null
        if (!SCHEME.equals(uri.scheme, ignoreCase = true)) return null
        val sourceId = uri.authority?.takeIf { it.isNotBlank() } ?: return null
        val encoded = uri.path.orEmpty().removePrefix("/")
        if (encoded.isBlank()) return null
        val pageUrl = runCatching { URLDecoder.decode(encoded, Charsets.UTF_8) }.getOrNull() ?: return null
        return sourceId to pageUrl
    }
}
