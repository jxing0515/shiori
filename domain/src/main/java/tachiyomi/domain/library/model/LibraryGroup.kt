package tachiyomi.domain.library.model

/**
 * JVM port of upstream `tachiyomi.domain.library.model.LibraryGroup`.
 *
 * Upstream returns moko-resources `StringResource`s (which need Android resources and the
 * `:i18n` module — ADR-0001 R1). Desktop keeps the same group constants and returns plain
 * display names until the i18n pipeline is decided (M3).
 */
object LibraryGroup {

    const val BY_DEFAULT = 0
    const val BY_SOURCE = 1
    const val BY_STATUS = 2
    const val BY_TRACK_STATUS = 3
    const val UNGROUPED = 4

    /** Upstream name: `groupTypeStringRes(type: Int): StringResource`. */
    fun groupTypeName(type: Int): String {
        return when (type) {
            BY_STATUS -> "Status"
            BY_SOURCE -> "Sources"
            BY_TRACK_STATUS -> "Tracking status"
            UNGROUPED -> "Ungrouped"
            else -> "Categories"
        }
    }
}
