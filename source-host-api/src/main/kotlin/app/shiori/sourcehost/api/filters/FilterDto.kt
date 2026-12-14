package app.shiori.sourcehost.api.filters

/**
 * Pure-data description of one source's filter tree.
 *
 * This is the only filter-shaped type the UI/domain may see: it deliberately does not
 * reference Komikku's `Filter` classes (extension ABI). The host serialises the live
 * `FilterList` into this tree and applies values back onto the *original* `Filter`
 * instances (so extension-specific value types, closures and defaults keep working).
 *
 * [unsupportedReason] is non-null when the source has no filters *or* when reading them
 * failed; callers then hide the filter entry point instead of failing the search.
 */
data class FilterListDto(
    val filters: List<FilterDto> = emptyList(),
    val unsupportedReason: String? = null,
) {
    val isEmpty: Boolean get() = filters.isEmpty()

    companion object {
        val EMPTY = FilterListDto()
    }
}

/** One node of the filter tree. [name] is the user-visible label. */
sealed interface FilterDto {
    val name: String
}

/** Section heading; no value. */
data class HeaderFilterDto(override val name: String) : FilterDto

/** Visual separator; no value. */
data class SeparatorFilterDto(override val name: String = "") : FilterDto

/** Free-text input (author, artist, tag, ...). */
data class TextFilterDto(
    override val name: String,
    val value: String,
) : FilterDto

/** Single checkbox (e.g. "completed only"). */
data class CheckBoxFilterDto(
    override val name: String,
    val checked: Boolean,
) : FilterDto

/** Three-state include/exclude/ignore filter (used for tags/categories). */
enum class TriStateValue { IGNORE, INCLUDE, EXCLUDE }

data class TriStateFilterDto(
    override val name: String,
    val state: TriStateValue,
) : FilterDto

/**
 * Single-select. [options] are display labels in the source's own order; [selected] is an
 * index into [options] (0 = the source's default).
 */
data class SelectFilterDto(
    override val name: String,
    val options: List<String>,
    val selected: Int,
) : FilterDto

/**
 * Sort control. [selected] is an index into [options]; -1 means "no selection yet"
 * (`Filter.Sort.state == null`). [ascending] is only meaningful when [selected] >= 0.
 */
data class SortFilterDto(
    override val name: String,
    val options: List<String>,
    val selected: Int,
    val ascending: Boolean = true,
) : FilterDto

/** Container with nested filters (e.g. a "Tags" group of checkboxes). */
data class GroupFilterDto(
    override val name: String,
    val children: List<FilterDto>,
) : FilterDto

/**
 * SY auto-complete tag input. [suggestions] are values the extension exposes for
 * auto-completion; [values] is the current selection (also the apply payload).
 */
data class AutoCompleteFilterDto(
    override val name: String,
    val hint: String,
    val suggestions: List<String>,
    val values: List<String>,
    val skipAutoFillTags: List<String> = emptyList(),
    val validPrefixes: List<String> = emptyList(),
) : FilterDto
