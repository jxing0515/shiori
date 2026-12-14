package app.shiori.desktop.reader

import app.shiori.ui.reader.ChapterPageSource
import app.shiori.ui.reader.ReaderPage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.absoluteValue

/**
 * Local fixture pages for the T5 reader (task requirement: no extension-host image download in
 * this milestone).
 *
 * The real page source is the extension host (T2/T6). Until that is wired, this source renders a
 * deterministic set of PNG pages into `<data dir>/reader-fixtures/...` and returns their
 * `file:` URLs — the very same [ChapterPageSource] contract T6 will implement on top of the
 * host, so the reader, Coil decode path, caches, paging and progress code are all exercised for
 * real instead of being stubbed out.
 *
 * Pages are generated on first use per chapter, then reused, so a restart reads the exact same
 * files (which is what makes "resume where I left off" reproducible).
 */
class FixtureChapterPageSource(
    private val root: File,
    private val pagesPerChapter: Int = DEFAULT_PAGES_PER_CHAPTER,
) : ChapterPageSource {

    override val description: String = "本地 fixture 图片"
    override val isDemo: Boolean = true

    override suspend fun pages(
        sourceId: String,
        mangaUrl: String,
        chapterUrl: String,
    ): List<ReaderPage> = withContext(Dispatchers.IO) {
        val dir = File(root, chapterDirName(sourceId, mangaUrl, chapterUrl))
        val files = ensurePages(dir, chapterUrl)
        files.mapIndexed { index, file ->
            ReaderPage(
                index = index,
                number = index + 1,
                url = file.readerUrl(),
                aspectRatio = pageWidth().toFloat() / pageHeight(index, chapterUrl.hashCode()).toFloat(),
            )
        }
    }

    /** Where a chapter's fixture images live (used by tests and docs as evidence). */
    fun chapterDirectory(sourceId: String, mangaUrl: String, chapterUrl: String): File =
        File(root, chapterDirName(sourceId, mangaUrl, chapterUrl))

    private fun chapterDirName(sourceId: String, mangaUrl: String, chapterUrl: String): String {
        val key = "${sourceId}|${mangaUrl}|${chapterUrl}".hashCode().toUInt().toString(16)
        return "chapter-$key"
    }

    private fun ensurePages(dir: File, chapterUrl: String): List<File> {
        dir.mkdirs()
        return (0 until pagesPerChapter).map { index ->
            val file = File(dir, "page-%02d.png".format(index + 1))
            if (!file.isFile || file.length() == 0L) {
                renderPage(
                    file = file,
                    index = index,
                    total = pagesPerChapter,
                    chapterLabel = chapterLabel(chapterUrl),
                    seed = chapterUrl.hashCode(),
                )
            }
            file
        }
    }

    /** `demo://mangadex/3/123/chapter/7` -> `chapter/7`. */
    private fun chapterLabel(chapterUrl: String): String {
        val tail = chapterUrl.substringAfterLast("/", chapterUrl)
        return if (tail.isBlank()) chapterUrl else "CHAPTER $tail"
    }

    private fun pageWidth(): Int = PAGE_WIDTH

    private fun pageHeight(index: Int, seed: Int): Int =
        PAGE_HEIGHTS[(seed.absoluteValue + index) % PAGE_HEIGHTS.size]

    /**
     * Draws one page: a deterministic gradient, a huge page number, the chapter label and a
     * light grid, so paging/zoom/scroll is obvious both in screenshots and by eye.
     */
    private fun renderPage(file: File, index: Int, total: Int, chapterLabel: String, seed: Int) {
        val width = pageWidth()
        val height = pageHeight(index, seed)
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)

            val hue = ((seed.absoluteValue + index * 41) % 360) / 360f
            val top = Color.getHSBColor(hue, 0.45f, 0.30f)
            val bottom = Color.getHSBColor((hue + 0.08f) % 1f, 0.55f, 0.14f)
            g.paint = java.awt.GradientPaint(0f, 0f, top, 0f, height.toFloat(), bottom)
            g.fillRect(0, 0, width, height)

            // Grid: page-relative so it scales with the generated size.
            g.color = Color(255, 255, 255, 28)
            val step = width / 6
            var x = step
            while (x < width) {
                g.drawLine(x, 0, x, height)
                x += step
            }
            var y = step
            while (y < height) {
                g.drawLine(0, y, width, y)
                y += step
            }

            g.color = Color(255, 255, 255, 235)
            g.font = Font(Font.SANS_SERIF, Font.BOLD, width / 3)
            val number = "${index + 1}"
            val numberWidth = g.fontMetrics.stringWidth(number)
            g.drawString(number, (width - numberWidth) / 2, height / 2 + g.fontMetrics.ascent / 3)

            g.color = Color(255, 255, 255, 200)
            g.font = Font(Font.SANS_SERIF, Font.PLAIN, width / 22)
            g.drawString(chapterLabel, width / 12, height / 10)
            g.drawString("PAGE ${index + 1} / $total", width / 12, height - height / 12)

            g.color = Color(255, 255, 255, 120)
            g.font = Font(Font.SANS_SERIF, Font.PLAIN, width / 34)
            g.drawString(
                "Shiori fixture ${width}x$height",
                width / 12,
                height - height / 26,
            )

            g.color = Color(255, 255, 255, 60)
            g.drawRect(0, 0, width - 1, height - 1)
        } finally {
            g.dispose()
        }
        file.parentFile?.mkdirs()
        ImageIO.write(image, "png", file)
    }

    companion object {
        const val DEFAULT_PAGES_PER_CHAPTER: Int = 8
        private const val PAGE_WIDTH = 900
        private val PAGE_HEIGHTS = intArrayOf(1200, 1264, 1336, 1408, 1480)
    }
}



