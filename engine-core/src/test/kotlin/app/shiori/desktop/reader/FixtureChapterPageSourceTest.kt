package app.shiori.desktop.reader

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.URI
import javax.imageio.ImageIO

/**
 * The T5 page source: deterministic local PNG pages.
 *
 * These are real image files (decoded by ImageIO here, Coil in the app), so the reader's paging,
 * zoom and scroll are exercised against actual pixels instead of coloured rectangles in memory.
 */
class FixtureChapterPageSourceTest {

    @Test
    fun generatesReadablePagesWithMatchingAspectRatio(@TempDir dir: File) = runBlocking {
        val source = FixtureChapterPageSource(File(dir, "fixtures"))
        val pages = source.pages("demo.mangadex", "demo://mangadex/0/42", "demo://mangadex/0/42/chapter/7")

        assertEquals(8, pages.size, "a chapter gets a fixed number of fixture pages")
        pages.forEachIndexed { index, page ->
            assertEquals(index, page.index)
            assertEquals(index + 1, page.number)
            assertTrue(page.url.startsWith("file:///"), "URL must be a normalized file URL: ${page.url}")

            val file = File(URI(page.url))
            assertTrue(file.isFile, "page ${page.index} must exist on disk: $file")
            assertTrue(file.length() > 0, "page ${page.index} must not be empty")

            val image = ImageIO.read(file)
            assertEquals(900, image.width, "fixture page width")
            assertEquals(
                image.width.toFloat() / image.height.toFloat(),
                page.aspectRatio,
                0.0001f,
                "aspect ratio hint must match the real pixels (no layout jump in the strip viewer)",
            )
        }
    }

    @Test
    fun reusesExistingFilesInsteadOfRegenerating(@TempDir dir: File) = runBlocking {
        val source = FixtureChapterPageSource(File(dir, "fixtures"))
        val chapterUrl = "demo://mangadex/0/42/chapter/3"

        val first = source.pages("demo.mangadex", "demo://mangadex/0/42", chapterUrl)
        val firstFile = File(URI(first.first().url))
        val firstModified = firstFile.lastModified()
        val firstLength = firstFile.length()

        // re-asking for the same chapter must reuse the exact same files
        val second = source.pages("demo.mangadex", "demo://mangadex/0/42", chapterUrl)
        assertEquals(first.map { it.url }, second.map { it.url })
        assertEquals(firstModified, firstFile.lastModified())
        assertEquals(firstLength, firstFile.length())
    }

    @Test
    fun differentChaptersUseDifferentDirectories(@TempDir dir: File) = runBlocking {
        val source = FixtureChapterPageSource(File(dir, "fixtures"))
        val a = source.pages("demo.mangadex", "demo://mangadex/0/42", "demo://mangadex/0/42/chapter/1")
        val b = source.pages("demo.mangadex", "demo://mangadex/0/42", "demo://mangadex/0/42/chapter/2")

        assertNotEquals(File(URI(a.first().url)).parentFile, File(URI(b.first().url)).parentFile)
        assertTrue(source.chapterDirectory("demo.mangadex", "demo://mangadex/0/42", "demo://mangadex/0/42/chapter/1").isDirectory)
    }

    @Test
    fun readerUrlNormalizesSingleSlashFileUris(@TempDir dir: File) {
        val file = File(dir, "x.png").apply { writeBytes(byteArrayOf(1)) }
        val url = file.readerUrl()
        assertTrue(url.startsWith("file:///"), url)
        assertEquals(file, File(URI(url)))
    }
}
