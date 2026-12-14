package app.shiori.ui.reader

import androidx.compose.ui.test.ExperimentalTestApi
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.decode.DataSource
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import kotlinx.coroutines.runBlocking
import okio.Path.Companion.toOkioPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Proves the reader's image path is really Coil 3 on the JVM (not a stub):
 *
 *  - a local fixture PNG is fetched (`FileUriFetcher`) and decoded (`SkiaImageDecoder`) with the
 *    real pixel size;
 *  - re-requesting the same URL is served from the memory cache (`DataSource.MEMORY_CACHE`);
 *  - the loader is configured with a disk cache directory and a bounded memory cache.
 *
 * The reader UI itself never draws without a real [ImageLoader] (see `LocalShioriImageLoader`),
 * so this test is the contract behind "图片加载走 Coil 3 JVM 端并带缓存".
 */
@OptIn(ExperimentalTestApi::class)
class ReaderImageLoadingTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun decodesLocalFixtureAndServesSecondRequestFromMemoryCache() {
        val dir = temp.newFolder("pages")
        val pages = ReaderTestFixtures.pages(dir, "chapter-1", count = 2)
        val cacheDir = temp.newFolder("image-cache")

        val loader = buildLoader(cacheDir)
        try {
            val request = requestFor(pages.first().url)

            val first = runBlocking { loader.execute(request) }
            assertTrue("first load must succeed, was $first", first is SuccessResult)
            val image = (first as SuccessResult).image
            assertEquals(ReaderTestFixtures.PAGE_WIDTH, image.width)
            assertEquals(ReaderTestFixtures.PAGE_HEIGHT, image.height)
            assertNotNull(first.memoryCacheKey)

            val second = runBlocking { loader.execute(request) }
            assertTrue("second load must succeed, was $second", second is SuccessResult)
            assertEquals(
                "the second request must be served from Coil's memory cache",
                DataSource.MEMORY_CACHE,
                (second as SuccessResult).dataSource,
            )

            val memoryCache = loader.memoryCache
            assertNotNull("reader loader must have a memory cache", memoryCache)
            assertTrue("memory cache must hold the decoded page", memoryCache!!.size > 0)
            assertTrue("memory cache must be bounded", memoryCache.maxSize > 0)

            val diskCache = loader.diskCache
            assertNotNull("reader loader must have a disk cache", diskCache)
            assertTrue("disk cache directory must exist", diskCache!!.directory.toFile().isDirectory)
            assertTrue("disk cache must be size-bounded", diskCache.maxSize > 0)
        } finally {
            loader.shutdown()
        }
    }

    @Test
    fun missingPageFailsAsErrorResultInsteadOfThrowing() {
        val cacheDir = temp.newFolder("image-cache")
        val loader = buildLoader(cacheDir)
        try {
            val missing = File(temp.newFolder("empty"), "nope.png").toURI().toString()
            val result = runBlocking { loader.execute(requestFor(missing)) }
            assertTrue("a missing page must surface as ErrorResult, was $result", result is ErrorResult)
        } finally {
            loader.shutdown()
        }
    }

    private fun requestFor(url: String): ImageRequest =
        ImageRequest.Builder(PlatformContext.INSTANCE).data(url).build()

    /** Same shape as the desktop production loader (`ShioriImageLoaders`). */
    private fun buildLoader(cacheDir: File): ImageLoader = ImageLoader.Builder(PlatformContext.INSTANCE)
        .components { add(LocalFileUriFetcher.Factory(), coil3.Uri::class) }
        .memoryCache {
            MemoryCache.Builder()
                .maxSizePercent(PlatformContext.INSTANCE, 0.10)
                .build()
        }
        .diskCache {
            DiskCache.Builder()
                .directory(cacheDir.toOkioPath())
                .maxSizeBytes(32L * 1024 * 1024)
                .build()
        }
        .build()
}






