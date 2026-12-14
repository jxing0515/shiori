package app.shiori.sourcehost.native

import com.sun.net.httpserver.HttpServer
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.io.IOException
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger

class SourceImagesTest {
    @Test
    fun sourceCredentialsStayOnTheirServerAndFollowPreferenceChanges() {
        val api = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val cdn = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val base = "http://127.0.0.1:${api.address.port}"
        val publicImage = "http://127.0.0.1:${cdn.address.port}/image"
        val client = OkHttpClient()
        var key = "first-test-key"
        val publicHits = AtomicInteger()
        val source = object : HttpSource() {
            override val baseUrl = base
            override val name = "test"
            override val lang = "en"
            override val supportsLatest = false
            override val client = OkHttpClient()
            override val headers: Headers get() = Headers.Builder().add("X-API-Key", key).build()
            override fun imageRequest(page: Page) = Request.Builder().url(page.imageUrl!!).headers(headers)
                .header("Accept", "image/png").build()
        }
        api.createContext("/image") { x ->
            val bytes = (x.requestHeaders.getFirst("X-API-Key") + ":" + x.requestHeaders.getFirst("Accept")).toByteArray()
            x.sendResponseHeaders(200, bytes.size.toLong()); x.responseBody.use { it.write(bytes) }
        }
        api.createContext("/redirect") { x ->
            x.responseHeaders.set("Location", publicImage); x.sendResponseHeaders(302, -1); x.close()
        }
        cdn.createContext("/image") { x ->
            publicHits.incrementAndGet()
            val bytes = (x.requestHeaders.getFirst("X-API-Key") ?: "public").toByteArray()
            x.sendResponseHeaders(200, bytes.size.toLong()); x.responseBody.use { it.write(bytes) }
        }
        api.start(); cdn.start()
        try {
            fun read(url: String) = fetchSourceImage(source, url, client).use { it.body.string() }
            assertEquals("first-test-key:image/png", read("$base/image"))
            key = "second-test-key"
            assertEquals("second-test-key:image/png", read("$base/image"))
            assertEquals("public", read(publicImage))
            assertThrows(IOException::class.java) { read("$base/redirect") }
            assertEquals(1, publicHits.get(), "the credentialed redirect must not reach the second origin")
        } finally {
            api.stop(0); cdn.stop(0)
            client.connectionPool.evictAll(); source.client.connectionPool.evictAll()
        }
    }
}
