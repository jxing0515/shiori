package app.shiori.sourcehost.api

/**
 * One preference definition exposed by an installed extension (T23).
 *
 * Pure data: the UI renders it without knowing `androidx.preference` or any extension type. The
 * host builds it from the extension's `ConfigurableSource.setupPreferenceScreen` tree and reads
 * current values from the **same** `source_<id>` `SharedPreferences` the extension itself uses, so
 * extension code observes real values (no shadow copy on the UI side).
 */
enum class ExtensionPreferenceType {
    BOOLEAN,
    LIST,
    TEXT,
    MULTI_SELECT,
    GROUP,
    UNKNOWN,
}

/** One choice of a [ExtensionPreferenceType.LIST] / [ExtensionPreferenceType.MULTI_SELECT]. */
data class ExtensionPreferenceEntryDto(
    val value: String,
    val label: String,
)

data class ExtensionPreferenceDto(
    /** Null for a pure title row (group header) that cannot be edited. */
    val key: String?,
    val type: ExtensionPreferenceType,
    val title: String? = null,
    val summary: String? = null,
    val enabled: Boolean = true,
    /** Extension-controlled visibility (e.g. a dependent preference). */
    val visible: Boolean = true,
    /** Default as text (`true`/`false`, string, or the first value of a set). */
    val defaultValue: String? = null,
    val defaultValues: List<String> = emptyList(),
    /** Current persisted value for BOOLEAN/LIST/TEXT. */
    val value: String? = null,
    /** Current persisted values for MULTI_SELECT. */
    val values: List<String> = emptyList(),
    /** Choices for LIST/MULTI_SELECT. */
    val entries: List<ExtensionPreferenceEntryDto> = emptyList(),
    /** Child preferences for GROUP. */
    val children: List<ExtensionPreferenceDto> = emptyList(),
)

/**
 * The whole settings screen of one extension.
 *
 * [supported] is false when the extension is not configurable, exposes nothing editable, or the
 * screen could not be built; the UI then shows no settings entry. [diagnostics] lists preferences
 * that were skipped because their type could not be mapped (they never break the rest).
 */
data class ExtensionPreferenceScreenDto(
    val sourceId: String,
    val sourceName: String,
    val supported: Boolean,
    val preferences: List<ExtensionPreferenceDto> = emptyList(),
    val diagnostics: List<String> = emptyList(),
    val readOnlyReason: String? = null,
) {
    companion object {
        fun unsupported(sourceId: String, sourceName: String, reason: String): ExtensionPreferenceScreenDto =
            ExtensionPreferenceScreenDto(
                sourceId = sourceId,
                sourceName = sourceName,
                supported = false,
                readOnlyReason = reason,
            )
    }
}

enum class ExtensionPreferenceUpdateCode {
    UPDATED,
    UNKNOWN_KEY,
    INVALID_VALUE,
    NOT_CONFIGURABLE,
    IO_ERROR,
    INTERNAL_ERROR,
}

/** Result of writing one preference value; [screen] is the refreshed snapshot. */
data class ExtensionPreferenceUpdateDto(
    val ok: Boolean,
    val code: ExtensionPreferenceUpdateCode,
    val message: String,
    val screen: ExtensionPreferenceScreenDto? = null,
)
