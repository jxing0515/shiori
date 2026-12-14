package app.shiori.ui.reader

import coil3.ImageLoader
import coil3.Uri
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import okio.Path.Companion.toOkioPath
import java.io.File
import java.net.URI

/**
 * Coil 3 fetcher for local `file:` pages.
 *
 * Coil's own `FileUriFetcher` exists in the JVM artifact but is `internal`, and the JVM variant
 * does not register it by default (Android does, through the app Context's loader). Without it
 * Coil fails with "Unable to create a fetcher that supports: file:/..." — so the desktop loader
 * registers this public equivalent, keeping the whole image path inside Coil (fetch -> decode ->
 * memory cache) instead of decoding files by hand.
 *
 * On Windows a `java.io.File.toURI()` produces `file:/E:/...` (single slash); [File] handles the
 * authority-less form, so no manual path munging is needed.
 */
class LocalFileUriFetcher(
    private val file: File,
    private val options: Options,
) : Fetcher {

    override suspend fun fetch(): FetchResult = SourceFetchResult(
        source = ImageSource(file = file.toOkioPath(), fileSystem = options.fileSystem),
        mimeType = null,
        dataSource = DataSource.DISK,
    )

    class Factory : Fetcher.Factory<Uri> {
        override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? {
            // Coil's own Uri parser expects `scheme://authority/path`; a plain
            // `java.io.File.toURI()` string (`file:/C:/...`) is parsed with the drive letter glued
            // to the scheme, so the URI is re-parsed with java.net.URI (which handles both forms)
            // and only the real `file` scheme is accepted.
            val javaUri = runCatching { URI(data.toString()) }.getOrNull() ?: return null
            if (!FILE_SCHEME.equals(javaUri.scheme, ignoreCase = true)) return null
            val file = runCatching { File(javaUri) }.getOrNull() ?: return null
            if (!file.isFile) return null
            return LocalFileUriFetcher(file, options)
        }
    }

    companion object {
        private const val FILE_SCHEME = "file"
    }
}

/**
 * Coil-compatible URL for a local page file.
 *
 * `File.toURI()` returns a single-slash form (`file:/C:/...`), which Coil's Uri parser reads as
 * scheme `file:/C` — the triple-slash form (`file:///C:/...`) is unambiguous and works with both
 * Coil and external tools. Used by the fixture page sources and the T6 page source.
 */
fun File.readerUrl(): String = toURI().toString().replaceFirst("file:/", "file:///")
