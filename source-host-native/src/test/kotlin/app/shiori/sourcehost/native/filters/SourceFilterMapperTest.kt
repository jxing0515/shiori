package app.shiori.sourcehost.native.filters

import app.shiori.sourcehost.api.filters.AutoCompleteFilterDto
import app.shiori.sourcehost.api.filters.CheckBoxFilterDto
import app.shiori.sourcehost.api.filters.FilterListDto
import app.shiori.sourcehost.api.filters.GroupFilterDto
import app.shiori.sourcehost.api.filters.HeaderFilterDto
import app.shiori.sourcehost.api.filters.SelectFilterDto
import app.shiori.sourcehost.api.filters.SeparatorFilterDto
import app.shiori.sourcehost.api.filters.SortFilterDto
import app.shiori.sourcehost.api.filters.TextFilterDto
import app.shiori.sourcehost.api.filters.TriStateFilterDto
import app.shiori.sourcehost.api.filters.TriStateValue
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

// Concrete test filters: upstream's Filter subclasses are abstract.
private class TText(name: String, state: String = "") : Filter.Text(name, state)
private class TCheck(name: String, state: Boolean = false) : Filter.CheckBox(name, state)
private class TTri(name: String, state: Int = Filter.TriState.STATE_IGNORE) : Filter.TriState(name, state)
private class TSelect(name: String, values: List<String>, state: Int = 0) :
    Filter.Select<String>(name, values.toTypedArray(), state)
private class TSort(name: String, values: List<String>, state: Filter.Sort.Selection? = null) :
    Filter.Sort(name, values.toTypedArray(), state)
private class TGroup(name: String, state: List<Filter<*>>) : Filter.Group<Filter<*>>(name, state)
private class TAuto(name: String, state: List<String> = emptyList()) :
    Filter.AutoComplete(name, "hint", listOf("suggestion-a", "suggestion-b"), emptyList(), emptyList(), state)

/** An option whose rendering fails, used to exercise the degrade path. */
private object BadValue {
    override fun toString(): String = error("boom")
}

private class TBadSelect(name: String) : Filter.Select<Any>(name, arrayOf(BadValue), 0)

class SourceFilterMapperTest {

    private fun sampleBase(): FilterList = FilterList(
        Filter.Header("header"),
        Filter.Separator("sep"),
        TText("author", "old-author"),
        TCheck("completed", false),
        TTri("tag", Filter.TriState.STATE_IGNORE),
        TSelect("status", listOf("all", "ongoing", "completed"), 0),
        TSort("sort", listOf("popularity", "update"), Filter.Sort.Selection(1, ascending = false)),
        TGroup(
            "groups",
            listOf(
                TCheck("action", false),
                TSelect("age", listOf("all", "teen", "adult"), 0),
            ),
        ),
        TAuto("tags", listOf("old-tag")),
    )

    @Test
    fun `serialize all filter types into pure DTOs`() {
        val dto = SourceFilterMapper.serialize(sampleBase())

        assertEquals(9, dto.filters.size)
        assertInstanceOf(HeaderFilterDto::class.java, dto.filters[0])
        assertInstanceOf(SeparatorFilterDto::class.java, dto.filters[1])
        assertEquals(TextFilterDto("author", "old-author"), dto.filters[2])
        assertEquals(CheckBoxFilterDto("completed", false), dto.filters[3])
        assertEquals(TriStateFilterDto("tag", TriStateValue.IGNORE), dto.filters[4])

        val select = assertInstanceOf(SelectFilterDto::class.java, dto.filters[5])
        assertEquals(listOf("all", "ongoing", "completed"), select.options)
        assertEquals(0, select.selected)

        val sort = assertInstanceOf(SortFilterDto::class.java, dto.filters[6])
        assertEquals(listOf("popularity", "update"), sort.options)
        assertEquals(1, sort.selected)
        assertEquals(false, sort.ascending)

        val group = assertInstanceOf(GroupFilterDto::class.java, dto.filters[7])
        assertEquals("groups", group.name)
        assertEquals(2, group.children.size)
        assertEquals(CheckBoxFilterDto("action", false), group.children[0])
        assertInstanceOf(SelectFilterDto::class.java, group.children[1])

        val auto = assertInstanceOf(AutoCompleteFilterDto::class.java, dto.filters[8])
        assertEquals(listOf("old-tag"), auto.values)
        assertEquals(listOf("suggestion-a", "suggestion-b"), auto.suggestions)
        assertEquals("hint", auto.hint)
        assertNull(dto.unsupportedReason)
    }

    @Test
    fun `apply writes values back onto the live filters`() {
        val base = sampleBase()
        val dto = FilterListDto(
            filters = listOf(
                HeaderFilterDto("header"),
                SeparatorFilterDto("sep"),
                TextFilterDto("author", "Oda"),
                CheckBoxFilterDto("completed", true),
                TriStateFilterDto("tag", TriStateValue.EXCLUDE),
                SelectFilterDto("status", listOf("all", "ongoing", "completed"), 2),
                SortFilterDto("sort", listOf("popularity", "update"), 0, ascending = true),
                GroupFilterDto(
                    "groups",
                    listOf(
                        CheckBoxFilterDto("action", true),
                        SelectFilterDto("age", listOf("all", "teen", "adult"), 1),
                    ),
                ),
                AutoCompleteFilterDto("tags", "hint", emptyList(), listOf("new-tag")),
            ),
        )

        SourceFilterMapper.apply(base, dto)

        assertEquals("Oda", (base[2] as Filter.Text).state)
        assertEquals(true, (base[3] as Filter.CheckBox).state)
        assertEquals(Filter.TriState.STATE_EXCLUDE, (base[4] as Filter.TriState).state)
        assertEquals(2, (base[5] as Filter.Select<*>).state)
        assertEquals(Filter.Sort.Selection(0, true), (base[6] as Filter.Sort).state)
        val group = base[7] as Filter.Group<*>
        assertEquals(true, ((group.state[0]) as Filter.CheckBox).state)
        assertEquals(1, ((group.state[1]) as Filter.Select<*>).state)
        assertEquals(listOf("new-tag"), (base[8] as Filter.AutoComplete).state)
    }

    @Test
    fun `serialize then apply round-trips every value`() {
        val original = sampleBase()
        val first = SourceFilterMapper.serialize(original)

        val fresh = sampleBase()
        SourceFilterMapper.apply(fresh, first)
        val second = SourceFilterMapper.serialize(fresh)

        assertEquals(first, second)
        assertEquals("old-author", (fresh[2] as Filter.Text).state)
        assertEquals(1, (fresh[6] as Filter.Sort).state?.index)
        assertEquals(false, (fresh[6] as Filter.Sort).state?.ascending)
    }

    @Test
    fun `sort with null state maps to -1 and applies back to null`() {
        val sort = TSort("sort", listOf("a", "b"), null)
        val dto = SourceFilterMapper.serialize(FilterList(sort))
        val sortDto = dto.filters.single() as SortFilterDto
        assertEquals(-1, sortDto.selected)

        SourceFilterMapper.apply(FilterList(sort), FilterListDto(listOf(sortDto.copy(selected = -1))))
        assertNull(sort.state)
    }

    @Test
    fun `empty filter list serializes to empty dto`() {
        val dto = SourceFilterMapper.serialize(FilterList())
        assertEquals(0, dto.filters.size)
        assertNull(dto.unsupportedReason)
        assertEquals(FilterListDto.EMPTY, dto)
    }

    @Test
    fun `shape mismatch is rejected and applyOrBase degrades`() {
        val base = FilterList(TText("a"), TCheck("b"))
        val dto = FilterListDto(listOf(TextFilterDto("a", "x")))

        assertThrows(FilterMappingException::class.java) {
            SourceFilterMapper.apply(base, dto)
        }
        val (applied, error) = SourceFilterMapper.applyOrBase(base, dto)
        assertSame(base, applied)
        assertNotNull(error)
    }

    @Test
    fun `type mismatch between dto and live filter is rejected`() {
        val base = FilterList(TText("a"))
        val dto = FilterListDto(listOf(CheckBoxFilterDto("a", true)))

        assertThrows(FilterMappingException::class.java) {
            SourceFilterMapper.apply(base, dto)
        }
    }

    @Test
    fun `out of range select index is rejected without touching other filters`() {
        val base = FilterList(TSelect("s", listOf("a", "b"), 0), TText("t", "keep"))
        val dto = FilterListDto(
            listOf(
                SelectFilterDto("s", listOf("a", "b"), 5),
                TextFilterDto("t", "changed"),
            ),
        )

        assertThrows(FilterMappingException::class.java) {
            SourceFilterMapper.apply(base, dto)
        }
        // The bad index is rejected before the following filter is applied.
        assertEquals("keep", (base[1] as Filter.Text).state)
    }

    @Test
    fun `describe renders nested groups for diagnostics`() {
        val text = SourceFilterMapper.describe(SourceFilterMapper.serialize(sampleBase()))
        assert(text.contains("GROUP    groups"))
        assert(text.contains("  CHECKBOX action"))
        assert(text.contains("SORT     sort selected=1"))
    }

    @Test
    fun `serialization failure degrades to empty dto with a reason`() {
        assertThrows(Throwable::class.java) {
            SourceFilterMapper.serialize(FilterList(TBadSelect("bad")))
        }

        val degraded = SourceFilterMapper.serializeOrEmpty(FilterList(TBadSelect("bad")))
        assertEquals(0, degraded.filters.size)
        assertNotNull(degraded.unsupportedReason)
        assert(degraded.unsupportedReason!!.contains("boom"))
    }
}
