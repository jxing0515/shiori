package app.shiori.desktop.reader

import coil3.ImageLoader
import coil3.PlatformContext
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import okio.Path.Companion.toOkioPath
import java.io.File

/**
 * The desktop image pipeline (ADR-0001 R4 / milestone M2).
 *
 * On Android, Coil builds its `ImageLoader` from the application `Context` and ships a
 * `Context`-bound memory cache. On the JVM there is no Context, so the loader is constructed
 * explicitly here and handed to the UI through `LocalShioriImageLoader`:
 *
 *  - fetchers/decoders: the defaults registered by `coil-core`'s ServiceLoader
 *    (`FileUriFetcher` + `SkiaImageDecoder`), plus `coil-network-okhttp` on the classpath so the
 *    T6 extension-host page URLs (`https://...`) work without touching the reader;
 *  - memory cache: 15% of the heap, keyed by the page URL;
 *  - disk cache: `<data dir>/cache/images`, LRU, so re-reading a chapter (or a restart) does not
 *    decode the same bytes twice.
 */
object ShioriImageLoaders {

    private const val MEMORY_CACHE_FRACTION = 0.15
    private const val DISK_CACHE_BYTES = 256L * 1024 * 1024

    fun build(
        cacheDir: File,
        /**
         * T6: extension-host page downloader. When present, `shiori-host://` page URLs are fetched
         * through the host (extension headers/cookies) instead of plain HTTP; when absent (tests,
         * fixtures) only local `file:` pages work, exactly as in T5.
         */
        hostDownload: (suspend (sourceId: String, pageUrl: String) -> ByteArray)? = null,
    ): ImageLoader {
        cacheDir.mkdirs()
        val context = PlatformContext.INSTANCE
        return ImageLoader.Builder(context)
            // `file:` pages (T5 fixtures, downloaded archives later) are not covered by the JVM
            // variant's default components, unlike on Android — register the fetcher explicitly.
            // `https:` pages are covered by coil-network-okhttp's ServiceLoader target on the
            // classpath (T6 extension-host pages).
            .components {
                add(LocalFileUriFetcher.Factory(), coil3.Uri::class)
                // T13: downloaded pages are plain files (above); pages missing from a partial
                // download while offline get a readable error instead of a generic Coil failure.
                add(MissingPageFetcher.Factory(), coil3.Uri::class)
                hostDownload?.let { add(HostPageFetcher.Factory(it), coil3.Uri::class) }
            }
            .memoryCache {
                MemoryCache.Builder()
                    .maxSizePercent(context, MEMORY_CACHE_FRACTION)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.toOkioPath())
                    .maxSizeBytes(DISK_CACHE_BYTES)
                    .build()
            }
            .build()
    }
}



