package app.shiori.desktop.reader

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
 * T43 — Coil 3 fetcher for local `file:` pages, owned by the engine.
 *
 * This is a **verbatim mirror** of `app.shiori.ui.reader.LocalFileUriFetcher`, which stays in
 * `:ui-shiori` (it is public API there and `ReaderPageImage` + five UI tests use it). `:engine-core`
 * cannot depend on `:ui-shiori` (that would put Compose on the engine classpath), and the engine's
 * own image pipeline ([ShioriImageLoaders]) needs the same registration: Coil's JVM artifact keeps
 * its `FileUriFetcher` internal and does not register it, so without this class reading a
 * downloaded `.cbz` page from disk fails with "Unable to create a fetcher that supports: file:/…".
 *
 * Deliberate duplication, scoped: when phase 4 deletes the Compose UI (PLAN-desktop-shell §4),
 * the `:ui-shiori` copy goes with it and this one remains the only implementation. Behaviour is
 * identical — single-slash `file:/C:/…` URLs are re-parsed with [java.net.URI] so the drive letter
 * is not glued to the scheme.
 */
internal class LocalFileUriFetcher(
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
            // `java.io.File.toURI()` string (`file:/C:/…`) is parsed with the drive letter glued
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
 * `File.toURI()` returns a single-slash form (`file:/C:/…`), which Coil's Uri parser reads as
 * scheme `file:/C` — the triple-slash form (`file:///C:/…`) is unambiguous and works with both
 * Coil and external tools. Used by [FixtureChapterPageSource] and
 * [app.shiori.desktop.source.OfflineFirstChapterPageSource].
 *
 * T43: engine-side mirror of `app.shiori.ui.reader.readerUrl` (see [LocalFileUriFetcher] for why).
 */
internal fun File.readerUrl(): String = toURI().toString().replaceFirst("file:/", "file:///")
