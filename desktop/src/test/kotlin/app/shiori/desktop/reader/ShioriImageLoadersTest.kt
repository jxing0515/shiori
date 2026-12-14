package app.shiori.desktop.reader

import coil3.PlatformContext
import coil3.decode.DataSource
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * The production desktop image pipeline (`ShioriImageLoaders`): the same loader the running app
 * hands to the reader, exercised against the same fixture pages.
 *
 * Proves the reader's images go through Coil 3 on the JVM — decode, memory cache and the
 * configured disk cache — rather than being drawn some other way.
 */
class ShioriImageLoadersTest {

    @Test
    fun decodesFixturePagesAndServesRepeatsFromMemoryCache(@TempDir dir: File) = runBlocking {
        val pages = FixtureChapterPageSource(File(dir, "fixtures"))
            .pages("demo.mangadex", "demo://mangadex/0/42", "demo://mangadex/0/42/chapter/1")
        val loader = ShioriImageLoaders.build(File(dir, "cache/images"))
        try {
            val request = ImageRequest.Builder(PlatformContext.INSTANCE)
                .data(pages.first().url)
                .build()

            val first = loader.execute(request)
            assertTrue(first is SuccessResult, "first load must succeed, was $first")
            val image = (first as SuccessResult).image
            assertEquals(900, image.width)
            assertEquals(
                image.width.toFloat() / image.height.toFloat(),
                pages.first().aspectRatio,
                0.0001f,
                "decoded pixels must match the aspect hint the reader laid out with",
            )
            assertNotNull(first.memoryCacheKey)

            val second = loader.execute(request)
            assertEquals(
                DataSource.MEMORY_CACHE,
                (second as SuccessResult).dataSource,
                "re-reading a page must hit Coil's memory cache",
            )

            val diskCache = loader.diskCache
            assertNotNull(diskCache)
            assertTrue(diskCache!!.directory.toFile().isDirectory, "disk cache dir must exist")
            assertTrue(diskCache.maxSize > 0)
        } finally {
            loader.shutdown()
        }
    }

    @Test
    fun memoryCacheIsBoundedAndHoldPages(@TempDir dir: File) = runBlocking {
        val pages = FixtureChapterPageSource(File(dir, "fixtures"))
            .pages("demo.mangadex", "demo://mangadex/0/42", "demo://mangadex/0/42/chapter/2")
        val loader = ShioriImageLoaders.build(File(dir, "cache/images"))
        try {
            loader.execute(
                ImageRequest.Builder(PlatformContext.INSTANCE).data(pages[0].url).build(),
            )
            loader.execute(
                ImageRequest.Builder(PlatformContext.INSTANCE).data(pages[1].url).build(),
            )
            val memoryCache = loader.memoryCache
            assertNotNull(memoryCache)
            assertTrue(memoryCache!!.maxSize > 0, "memory cache must be size-bounded")
            assertTrue(memoryCache.size > 0, "decoded pages must be cached")
        } finally {
            loader.shutdown()
        }
    }
}
