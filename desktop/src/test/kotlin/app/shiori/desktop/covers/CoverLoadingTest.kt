package app.shiori.desktop.covers

import app.shiori.desktop.reader.ShioriImageLoaders
import app.shiori.sourcehost.api.CoverUrlResolver
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.PlatformContext
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import javax.imageio.ImageIO
import java.io.ByteArrayOutputStream

/**
 * T19 desktop-side acceptance.
 *
 * Covers two things the UI tests cannot:
 *  - relative cover URLs are resolved in the host, not guessed by the UI
 *    ([CoverUrlResolver], used by `NativeSourceHost`);
 *  - real HTTP covers go through the production Coil loader with its disk cache, so scrolling a
 *    list twice does not refetch the same bytes (the local HTTP server counts requests).
 */
class CoverLoadingTest {

    @Test
    fun resolverHandlesAbsoluteProtocolRelativeAndRelativeUrls() {
        assertEquals(
            "https://cdn.example/cover.jpg",
            CoverUrlResolver.resolve("https://cdn.example/cover.jpg", "https://manga.example"),
        )
        assertEquals(
            "https://manga.example/uploads/cover.jpg",
            CoverUrlResolver.resolve("/uploads/cover.jpg", "https://manga.example"),
        )
        assertEquals(
            "https://manga.example/uploads/cover.jpg",
            CoverUrlResolver.resolve("uploads/cover.jpg", "https://manga.example/"),
        )
        assertEquals(
            // Protocol-relative URLs inherit the source base scheme.
            "http://cdn.example/x.jpg",
            CoverUrlResolver.resolve("//cdn.example/x.jpg", "http://manga.example"),
        )
        // Unresolvable combinations degrade to null (UI placeholder) rather than a fake URL.
        assertNull(CoverUrlResolver.resolve("uploads/cover.jpg", null))
        assertNull(CoverUrlResolver.resolve("uploads/cover.jpg", "not-a-url"))
        assertNull(CoverUrlResolver.resolve("   ", "https://manga.example"))
        assertNull(CoverUrlResolver.resolve(null, "https://manga.example"))
        // data: URIs are already self-contained.
        assertEquals("data:image/png;base64,AAAA", CoverUrlResolver.resolve("data:image/png;base64,AAAA", null))
    }

    @Test
    fun coverHttpLoadsThroughCoilAndIsServedFromCacheOnSecondLoad() {
        val dir = createTempDir("shiori-cover-http")
        val png = pngBytes()
        val hits = AtomicInteger(0)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/cover.png") { exchange ->
            hits.incrementAndGet()
            exchange.responseHeaders.add("Content-Type", "image/png")
            exchange.sendResponseHeaders(200, png.size.toLong())
            exchange.responseBody.use { it.write(png) }
        }
        server.start()
        val cacheDir = File(dir, "cache/images")
        val loader = ShioriImageLoaders.build(cacheDir = cacheDir)
        try {
            val url = "http://127.0.0.1:${server.address.port}/cover.png"
            val request = ImageRequest.Builder(PlatformContext.INSTANCE).data(url).build()

            val first = runBlocking { loader.execute(request) }
            assertTrue(first is SuccessResult, "first cover load should succeed, got $first")

            val second = runBlocking { loader.execute(request) }
            assertTrue(second is SuccessResult, "cached cover load should succeed, got $second")

            assertEquals(1, hits.get(), "second load must come from Coil's cache, not the network")

            // Disk cache: wait for Coil's writer, then assert bytes landed under the app data dir.
            val deadline = System.currentTimeMillis() + 5_000
            var cacheFiles = emptyList<File>()
            while (System.currentTimeMillis() < deadline) {
                cacheFiles = cacheDir.walkTopDown().filter { it.isFile }.toList()
                if (cacheFiles.isNotEmpty()) break
                Thread.sleep(50)
            }
            assertTrue(cacheFiles.isNotEmpty(), "expected Coil disk cache files under $cacheDir")
            assertTrue(cacheFiles.sumOf { it.length() } > 0, "cache files must be non-empty")
        } finally {
            loader.shutdown()
            server.stop(0)
        }
    }

    @Test
    fun failedCoverReturnsErrorResultInsteadOfThrowing() {
        val dir = createTempDir("shiori-cover-fail")
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/missing.png") { exchange ->
            exchange.sendResponseHeaders(404, -1)
            exchange.close()
        }
        server.start()
        val loader = ShioriImageLoaders.build(cacheDir = File(dir, "cache/images"))
        try {
            val url = "http://127.0.0.1:${server.address.port}/missing.png"
            val result = runBlocking {
                loader.execute(ImageRequest.Builder(PlatformContext.INSTANCE).data(url).build())
            }
            assertTrue(result is coil3.request.ErrorResult, "404 must yield an ErrorResult, got $result")
        } finally {
            loader.shutdown()
            server.stop(0)
        }
    }

    /** Manual temp dir: Coil keeps the disk-cache journal open, so JUnit @TempDir cleanup fails on Windows. */
    private fun createTempDir(prefix: String): File =
        java.nio.file.Files.createTempDirectory(prefix).toFile().apply { deleteOnExit() }

    private fun pngBytes(): ByteArray {
        val image = BufferedImage(120, 180, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        try {
            g.color = Color(30, 90, 160)
            g.fillRect(0, 0, 120, 180)
            g.color = Color.WHITE
            g.font = g.font.deriveFont(40f)
            g.drawString("T19", 20, 100)
        } finally {
            g.dispose()
        }
        val out = ByteArrayOutputStream()
        ImageIO.write(image, "png", out)
        return out.toByteArray()
    }
}
