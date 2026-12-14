package app.shiori.sourcehost.native.filters

import app.shiori.sourcehost.api.filters.AutoCompleteFilterDto
import app.shiori.sourcehost.api.filters.CheckBoxFilterDto
import app.shiori.sourcehost.api.filters.FilterDto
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

/** Raised when a filter tree cannot be mapped (unknown type, mismatched shape, bad index). */
class FilterMappingException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/**
 * Two-way mapping between Komikku's live `FilterList` and the pure-data DTO tree.
 *
 * **Serialise**: every filter becomes a DTO by concrete type. Nested `Filter.Group` states are
 * walked recursively; `Select`/`Sort` options are rendered with `toString()` for display only.
 *
 * **Apply**: values are written back onto the *original* filter instances (`base`), never onto
 * freshly constructed ones. This is what keeps extension-specific value types working: several
 * extensions define `Filter.Select<SomeEnum>` and read `values[state]` in their search code —
 * rebuilding the filter as `Select<String>` would break them, whereas setting `state` keeps the
 * original array. Groups are matched by position and their children recursively.
 *
 * Anything unsupported raises [FilterMappingException]; callers degrade the source to
 * "no filters" instead of failing the search.
 */
object SourceFilterMapper {

    fun serialize(filters: FilterList): FilterListDto =
        FilterListDto(filters.map { serializeOne(it) })

    /** Serialises, or returns an empty list with the reason on failure. */
    fun serializeOrEmpty(filters: FilterList): FilterListDto = try {
        serialize(filters)
    } catch (e: FilterMappingException) {
        FilterListDto(emptyList(), e.message)
    } catch (e: Throwable) {
        FilterListDto(emptyList(), "${e::class.java.simpleName}: ${e.message}")
    }

    fun apply(base: FilterList, dto: FilterListDto): FilterList {
        if (dto.filters.size != base.size) {
            throw FilterMappingException(
                "Filter shape mismatch: source has ${base.size} filters, payload has ${dto.filters.size}",
            )
        }
        dto.filters.forEachIndexed { index, child -> applyOne(base[index], child) }
        return base
    }

    /** Applies values if possible; otherwise returns [base] unchanged. */
    fun applyOrBase(base: FilterList, dto: FilterListDto?): Pair<FilterList, String?> {
        if (dto == null || dto.isEmpty) return base to null
        return try {
            apply(base, dto) to null
        } catch (e: Throwable) {
            base to "${e::class.java.simpleName}: ${e.message}"
        }
    }

    private fun serializeOne(filter: Filter<*>): FilterDto = when (filter) {
        is Filter.Header -> HeaderFilterDto(filter.name)

        is Filter.Separator -> SeparatorFilterDto(filter.name)

        is Filter.Text -> TextFilterDto(filter.name, filter.state)

        is Filter.CheckBox -> CheckBoxFilterDto(filter.name, filter.state)

        is Filter.TriState -> TriStateFilterDto(
            filter.name,
            when (filter.state) {
                Filter.TriState.STATE_INCLUDE -> TriStateValue.INCLUDE
                Filter.TriState.STATE_EXCLUDE -> TriStateValue.EXCLUDE
                else -> TriStateValue.IGNORE
            },
        )

        is Filter.Select<*> -> SelectFilterDto(
            name = filter.name,
            options = filter.values.map { it.toString() },
            selected = filter.state,
        )

        is Filter.Sort -> SortFilterDto(
            name = filter.name,
            options = filter.values.toList(),
            selected = filter.state?.index ?: -1,
            ascending = filter.state?.ascending ?: true,
        )

        is Filter.Group<*> -> GroupFilterDto(
            name = filter.name,
            children = (filter.state as List<*>)
                .filterIsInstance<Filter<*>>()
                .map { serializeOne(it) },
        )

        is Filter.AutoComplete -> AutoCompleteFilterDto(
            name = filter.name,
            hint = filter.hint,
            suggestions = filter.values,
            values = filter.state,
            skipAutoFillTags = filter.skipAutoFillTags,
            validPrefixes = filter.validPrefixes,
        )

        else -> throw FilterMappingException("Unsupported filter type: ${filter::class.java.name}")
    }

    @Suppress("UNCHECKED_CAST")
    private fun applyOne(target: Filter<*>, dto: FilterDto) {
        val writable = target as Filter<Any?>
        when (target) {
            is Filter.Header -> requireType<HeaderFilterDto>(dto)
            is Filter.Separator -> requireType<SeparatorFilterDto>(dto)

            is Filter.Text -> {
                val text = requireType<TextFilterDto>(dto)
                writable.state = text.value
            }

            is Filter.CheckBox -> {
                val check = requireType<CheckBoxFilterDto>(dto)
                writable.state = check.checked
            }

            is Filter.TriState -> {
                val tri = requireType<TriStateFilterDto>(dto)
                writable.state = when (tri.state) {
                    TriStateValue.IGNORE -> Filter.TriState.STATE_IGNORE
                    TriStateValue.INCLUDE -> Filter.TriState.STATE_INCLUDE
                    TriStateValue.EXCLUDE -> Filter.TriState.STATE_EXCLUDE
                }
            }

            is Filter.Select<*> -> {
                val select = requireType<SelectFilterDto>(dto)
                if (select.selected !in target.values.indices) {
                    throw FilterMappingException(
                        "Select '${target.name}' index ${select.selected} out of range " +
                            "0..${target.values.lastIndex}",
                    )
                }
                writable.state = select.selected
            }

            is Filter.Sort -> {
                val sort = requireType<SortFilterDto>(dto)
                if (sort.selected >= sort.options.size) {
                    throw FilterMappingException(
                        "Sort '${target.name}' index ${sort.selected} out of range 0..${sort.options.lastIndex}",
                    )
                }
                writable.state = if (sort.selected < 0) {
                    null
                } else {
                    Filter.Sort.Selection(sort.selected, sort.ascending)
                }
            }

            is Filter.Group<*> -> {
                val group = requireType<GroupFilterDto>(dto)
                val children = (target.state as List<*>).filterIsInstance<Filter<*>>()
                if (children.size != group.children.size) {
                    throw FilterMappingException(
                        "Group '${target.name}' shape mismatch: source ${children.size}, payload ${group.children.size}",
                    )
                }
                children.forEachIndexed { index, child -> applyOne(child, group.children[index]) }
            }

            is Filter.AutoComplete -> {
                val auto = requireType<AutoCompleteFilterDto>(dto)
                writable.state = auto.values
            }

            else -> throw FilterMappingException("Unsupported filter type: ${target::class.java.name}")
        }
    }

    private inline fun <reified T : FilterDto> requireType(dto: FilterDto): T =
        dto as? T ?: throw FilterMappingException(
            "Filter type mismatch: expected ${T::class.java.simpleName}, got ${dto::class.java.simpleName}",
        )

    /** Human-readable tree dump used by diagnostics/acceptance logs. */
    fun describe(dto: FilterListDto, indent: String = ""): String =
        buildString {
            if (dto.filters.isEmpty()) {
                append(indent).append("(no filters")
                dto.unsupportedReason?.let { append(": ").append(it) }
                appendLine(")")
                return@buildString
            }
            dto.filters.forEach { appendLine(describeOne(it, indent)) }
        }

    private fun describeOne(dto: FilterDto, indent: String): String = when (dto) {
        is HeaderFilterDto -> "${indent}HEADER   ${dto.name}"
        is SeparatorFilterDto -> "${indent}--------- ${dto.name}"
        is TextFilterDto -> "${indent}TEXT     ${dto.name} = \"${dto.value}\""
        is CheckBoxFilterDto -> "${indent}CHECKBOX ${dto.name} = ${dto.checked}"
        is TriStateFilterDto -> "${indent}TRISTATE ${dto.name} = ${dto.state}"
        is SelectFilterDto ->
            "${indent}SELECT   ${dto.name} selected=${dto.selected} options=${dto.options}"
        is SortFilterDto ->
            "${indent}SORT     ${dto.name} selected=${dto.selected} ascending=${dto.ascending} " +
                "options=${dto.options}"
        is GroupFilterDto -> buildString {
            appendLine("${indent}GROUP    ${dto.name} (${dto.children.size})")
            dto.children.forEach { appendLine(describeOne(it, "$indent  ")) }
        }
        is AutoCompleteFilterDto ->
            "${indent}AUTOCOMPLETE ${dto.name} hint=\"${dto.hint}\" values=${dto.values} " +
                "suggestions=${dto.suggestions.size}"
    }
}
