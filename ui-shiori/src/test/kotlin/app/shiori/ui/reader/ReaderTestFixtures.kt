package app.shiori.ui.reader

import app.shiori.ui.data.Catalogue
import app.shiori.ui.model.BrowseOrder
import app.shiori.ui.model.CataloguePage
import app.shiori.ui.model.ChapterItem
import app.shiori.ui.model.MangaDetails
import app.shiori.ui.model.MangaStatus
import app.shiori.ui.model.MangaSummary
import app.shiori.ui.model.SourceRef
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.Color
import java.awt.Font
import java.awt.GradientPaint
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/**
 * Test doubles for the T5 reader tests: a locally generated page source (the same shape as the
 * desktop fixture source, but kept independent so the UI module's tests do not depend on the
 * desktop module) and a two/three-chapter catalogue with no network and no latency.
 */
internal object ReaderTestFixtures {

    const val PAGE_WIDTH = 900
    const val PAGE_HEIGHT = 1200

    /** Deterministic local PNG pages in [dir]; the returned URLs are Coil-compatible `file:` URIs. */
    fun pages(dir: File, chapterUrl: String, count: Int = 6): List<ReaderPage> {
        val chapterDir = File(dir, "pages-${chapterUrl.hashCode().toUInt().toString(16)}")
        chapterDir.mkdirs()
        return (0 until count).map { index ->
            val file = File(chapterDir, "page-%02d.png".format(index + 1))
            if (!file.isFile || file.length() == 0L) {
                writePage(file, index + 1, count, chapterUrl)
            }
            ReaderPage(
                index = index,
                number = index + 1,
                url = file.readerUrl(),
                aspectRatio = PAGE_WIDTH.toFloat() / PAGE_HEIGHT.toFloat(),
            )
        }
    }

    fun writePage(file: File, number: Int, total: Int, label: String) {
        val image = BufferedImage(PAGE_WIDTH, PAGE_HEIGHT, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            val hue = ((number * 53) % 360) / 360f
            g.paint = GradientPaint(
                0f,
                0f,
                Color.getHSBColor(hue, 0.5f, 0.35f),
                0f,
                PAGE_HEIGHT.toFloat(),
                Color.getHSBColor((hue + 0.1f) % 1f, 0.6f, 0.12f),
            )
            g.fillRect(0, 0, PAGE_WIDTH, PAGE_HEIGHT)
            g.color = Color.WHITE
            g.font = Font(Font.SANS_SERIF, Font.BOLD, 220)
            g.drawString("$number", 80, 400)
            g.font = Font(Font.SANS_SERIF, Font.PLAIN, 48)
            g.drawString("$label  ·  page $number / $total", 80, 520)
            g.font = Font(Font.SANS_SERIF, Font.PLAIN, 36)
            g.drawString("Shiori T5 reader fixture", 80, PAGE_HEIGHT - 80)
        } finally {
            g.dispose()
        }
        file.parentFile?.mkdirs()
        ImageIO.write(image, "png", file)
    }

    /**
     * Page source bound to a fixed page count, so tests can assert exact page indicators.
     * Throws for the chapter marked as failing (error-state coverage).
     */
    class LocalPageSource(
        private val dir: File,
        private val count: Int = 6,
        private val failingChapterUrl: String? = null,
    ) : ChapterPageSource {
        override val description: String = "test fixture pages"
        override val isDemo: Boolean = true

        override suspend fun pages(
            sourceId: String,
            mangaUrl: String,
            chapterUrl: String,
        ): List<ReaderPage> = withContext(Dispatchers.IO) {
            if (chapterUrl == failingChapterUrl) error("page list unavailable")
            ReaderTestFixtures.pages(dir, chapterUrl, count)
        }
    }

    /** Catalogue with a fixed manga + chapter list; ordering is the list order. */
    class TestCatalogue(
        private val chapters: List<ChapterItem>,
        private val title: String = "Reader Test Manga",
    ) : Catalogue {
        override val description: String = "test catalogue"
        override val isDemo: Boolean = true

        val manga: MangaSummary = MangaSummary(
            sourceId = "test.source",
            url = "test://manga/1",
            title = title,
            author = "Test Author",
            status = MangaStatus.ONGOING,
            chapterCount = chapters.size,
        )

        override suspend fun sources(): List<SourceRef> = emptyList()

        override suspend fun popular(sourceId: String, page: Int): CataloguePage =
            CataloguePage(emptyList(), hasNextPage = false)

        override suspend fun latest(sourceId: String, page: Int): CataloguePage =
            CataloguePage(emptyList(), hasNextPage = false)

        override suspend fun search(sourceId: String, query: String, page: Int): CataloguePage =
            CataloguePage(emptyList(), hasNextPage = false)

        override suspend fun page(
            sourceId: String,
            order: BrowseOrder,
            page: Int,
        ): CataloguePage = CataloguePage(emptyList(), hasNextPage = false)

        override suspend fun details(sourceId: String, mangaUrl: String): MangaDetails =
            MangaDetails(manga = manga, chapters = chapters)
    }

    /** Chapter list in the given reading order: `chapter(1)` is the first chapter. */
    fun chapters(count: Int, mangaUrl: String = "test://manga/1", pages: Int = 6): List<ChapterItem> =
        (1..count).map { number ->
            ChapterItem(
                url = "$mangaUrl/chapter/$number",
                name = "Chapter $number",
                chapterNumber = number.toFloat(),
                uploadedAt = 1_700_000_000_000L + number,
                read = false,
                pageCount = pages,
            )
        }
}

