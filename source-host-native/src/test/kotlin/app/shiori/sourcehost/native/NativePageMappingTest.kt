package app.shiori.sourcehost.native

import app.shiori.sourcehost.api.PageDto
import eu.kanade.tachiyomi.source.model.Page
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class NativePageMappingTest {
    private val chapter = "/api/v1/books/test-book"

    @Test
    fun komgaSinglePageKeepsServerPageOneButIsFirstForReaderAndDownload() {
        val route = "$chapter/pages/1?convert=png"
        val image = "https://example.invalid$route&name=A%2BB"
        val page = Page(index = 1, url = route, imageUrl = image)

        val dto = NativeSourceHost.PageMapping.toDtos(listOf(page), chapter).single()

        assertEquals(PageDto(index = 0, url = route, imageUrl = image, chapterId = chapter.hashCode()), dto)
    }

    @Test
    fun listPositionWinsWithoutSortingDroppingOrRewritingPages() {
        for (labels in listOf(emptyList(), listOf(0, 1), listOf(1, 2), listOf(8, 2, 2, -1))) {
            val pages = labels.mapIndexed { position, label ->
                // The download URL and image URL can differ; null alone falls back to Page.url.
                Page(index = label, url = "request/$position", imageUrl = if (position == 0) null else "image/$position")
            }
            val result = NativeSourceHost.PageMapping.toDtos(pages, chapter)

            assertEquals(labels.indices.toList(), result.map { it.index })
            assertEquals(pages.map { it.url }, result.map { it.url })
            assertEquals(pages.map { it.imageUrl ?: it.url }, result.map { it.imageUrl })
        }
    }
}
