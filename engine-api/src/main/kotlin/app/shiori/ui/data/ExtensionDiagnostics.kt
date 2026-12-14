package app.shiori.ui.data

/**
 * Extension-host diagnostics (T30), kept **out** of the browse screen's main surface.
 *
 * The browse page used to print the host's raw status lines: full `IllegalStateException` /
 * `NoSuchMethodException` text, 24 skipped duplicate file names and runtime details. That is
 * internal information, not something a reader needs at a glance. The browse screen now renders
 * only [summary] ("29 个源可用 · 1 个扩展不可用") plus a "查看详情" entry, and the full lists are
 * shown in 设置 → 高级 → 扩展诊断.
 *
 * Filled by [Catalogue.sources] (or [CatalogueDiagnostics.refreshDiagnostics]); immutable
 * snapshot, so a screen can render it without touching the host again.
 */
data class ExtensionDiagnostics(
    /** Sources the host reported as usable. */
    val availableSources: Int,
    /** One entry per extension that failed to load — the host's full reason/exception text. */
    val failures: List<String> = emptyList(),
    /** Full file names of duplicate extension versions the loader skipped. */
    val duplicates: List<String> = emptyList(),
    /** Sources whose filter tree could not be read (they degrade to "no filters"). */
    val filterFailures: List<String> = emptyList(),
    /** Directory the host reads extensions from, when known. */
    val extensionDirectory: String? = null,
    /** Install/location hint the desktop runtime passes to the catalogue (`扩展安装：…`). */
    val extensionStatus: String? = null,
    /** The single line the browse screen shows: "29 个源可用 · 1 个扩展不可用". */
    val summary: String = "",
) {
    val hasProblems: Boolean
        get() = failures.isNotEmpty() || duplicates.isNotEmpty() || filterFailures.isNotEmpty()
}

/**
 * Optional seam for catalogues backed by the extension host.
 *
 * Separate from [Catalogue] so demo/test catalogues do not have to implement it, and so
 * `ShioriApp` can pass any catalogue to the diagnostics page and state plainly that no
 * extension diagnostics exist for it.
 */
interface CatalogueDiagnostics {
    /** Snapshot of the last [Catalogue.sources] load; null before the first load. */
    val diagnostics: ExtensionDiagnostics? get() = null

    /**
     * Reloads the source list so the diagnostics page is fresh even when the user goes to
     * 设置 → 高级 → 扩展诊断 without visiting the browse tab first.
     */
    suspend fun refreshDiagnostics(): ExtensionDiagnostics? = diagnostics
}
