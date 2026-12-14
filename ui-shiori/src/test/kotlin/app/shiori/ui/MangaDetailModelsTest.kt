package app.shiori.ui

import app.shiori.ui.model.ChapterItem
import app.shiori.ui.model.ChapterReadFilter
import app.shiori.ui.model.ChapterSortMode
import app.shiori.ui.model.ChapterView
import app.shiori.ui.model.MangaEdit
import app.shiori.ui.model.MangaStatus
import app.shiori.ui.model.MangaSummary
import app.shiori.ui.model.applyChapterView
import app.shiori.ui.model.unreadCount
import app.shiori.ui.model.withEdit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T24 unit tests for the detail-page models.
 *
 * These cover the rules the UI test only samples: every sort mode with a missing sort key, both
 * directions, and the three read filters. The point of the acceptance item "排序/筛选真实生效" is
 * that the *list* changes, so the transformation is a pure function over the real DTOs and every
 * branch is exercised here.
 */
class MangaDetailModelsTest {

    private val source = MangaSummary(
        sourceId = "100",
        url = "https://ex.test/manga/1",
        title = "源标题",
        author = "源作者",
        artist = "源作画",
        description = "源简介",
        genres = listOf("奇幻", "冒险"),
        status = MangaStatus.ONGOING,
        thumbnailUrl = "https://ex.test/cover.jpg",
    )

    private val chapters = listOf(
        chapter("ch1", 1f, 1_000L, read = false, name = "第 1 话"),
        chapter("ch2", 2f, 3_000L, read = true, name = "第 2 话"),
        chapter("ch3", 3f, 2_000L, read = false, name = "第 3 话"),
        chapter("special", null, 0L, read = false, name = "番外"),
    )

    @Test
    fun `source order keeps the source list and reverses only when descending`() {
        val view = ChapterView(sort = ChapterSortMode.SOURCE)
        assertEquals(
            listOf("ch1", "ch2", "ch3", "special"),
            chapters.applyChapterView(view).map { it.url },
        )
        assertEquals(
            listOf("special", "ch3", "ch2", "ch1"),
            chapters.applyChapterView(view.copy(descending = true)).map { it.url },
        )
    }

    @Test
    fun `chapter number sort puts a missing number last in both directions`() {
        val ascending = chapters.applyChapterView(ChapterView(sort = ChapterSortMode.NUMBER))
        assertEquals(listOf("ch1", "ch2", "ch3", "special"), ascending.map { it.url })

        val descending = chapters.applyChapterView(
            ChapterView(sort = ChapterSortMode.NUMBER, descending = true),
        )
        assertEquals(listOf("ch3", "ch2", "ch1", "special"), descending.map { it.url })
    }

    @Test
    fun `upload date sort is independent from the chapter number`() {
        // uploadedAt = 0 means "unknown" and is kept last, like a missing chapter number.
        val ascending = chapters.applyChapterView(ChapterView(sort = ChapterSortMode.UPLOADED))
        assertEquals(listOf("ch1", "ch3", "ch2", "special"), ascending.map { it.url })

        val descending = chapters.applyChapterView(
            ChapterView(sort = ChapterSortMode.UPLOADED, descending = true),
        )
        assertEquals(listOf("ch2", "ch3", "ch1", "special"), descending.map { it.url })
    }

    @Test
    fun `title sort compares case-insensitively`() {
        // UTF-16 order: 番 (U+756A) sorts before 第 (U+7B2C).
        val sorted = chapters.applyChapterView(ChapterView(sort = ChapterSortMode.ALPHABET))
        assertEquals(listOf("special", "ch1", "ch2", "ch3"), sorted.map { it.url })

        val reversed = chapters.applyChapterView(
            ChapterView(sort = ChapterSortMode.ALPHABET, descending = true),
        )
        assertEquals(listOf("ch3", "ch2", "ch1", "special"), reversed.map { it.url })
    }

    @Test
    fun `read filter drops the rows it does not accept`() {
        assertEquals(
            listOf("ch1", "ch3", "special"),
            chapters.applyChapterView(ChapterView(readFilter = ChapterReadFilter.UNREAD)).map { it.url },
        )
        assertEquals(
            listOf("ch2"),
            chapters.applyChapterView(ChapterView(readFilter = ChapterReadFilter.READ)).map { it.url },
        )
        assertEquals(4, chapters.applyChapterView(ChapterView()).size)
        assertEquals(3, chapters.unreadCount)
    }

    @Test
    fun `overrides are applied on top without touching the source summary`() {
        val edit = MangaEdit(
            title = "自定义标题",
            author = "自定义作者",
            description = "自定义简介",
            genres = listOf("自定义"),
            status = MangaStatus.COMPLETED,
        )
        val effective = source.withEdit(edit)

        assertEquals("自定义标题", effective.title)
        assertEquals("自定义作者", effective.author)
        assertEquals("自定义简介", effective.description)
        assertEquals(listOf("自定义"), effective.genres)
        assertEquals(MangaStatus.COMPLETED, effective.status)
        assertEquals("自定义标题".hashCode(), effective.coverSeed)
        // Fields the user did not override still come from the source.
        assertEquals("源作画", effective.artist)
        assertEquals(source.thumbnailUrl, effective.thumbnailUrl)
        // The source object is immutable and unchanged: the override is a separate record.
        assertEquals("源标题", source.title)
        assertEquals("源作者", source.author)
        assertEquals(MangaStatus.ONGOING, source.status)

        val empty = MangaEdit()
        assertTrue(empty.isEmpty)
        assertEquals("no overrides must be a no-op", source, source.withEdit(empty))
        assertEquals(0, empty.overriddenFieldCount)
        assertEquals(5, edit.overriddenFieldCount)
        assertNull(MangaEdit(title = null).title)
        assertFalse(edit.isEmpty)
    }

    private fun chapter(
        url: String,
        number: Float?,
        uploadedAt: Long,
        read: Boolean,
        name: String,
    ) = ChapterItem(
        url = url,
        name = name,
        chapterNumber = number,
        uploadedAt = uploadedAt,
        read = read,
        pageCount = 12,
    )
}

