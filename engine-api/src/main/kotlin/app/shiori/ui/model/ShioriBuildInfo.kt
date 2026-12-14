package app.shiori.ui.model

/**
 * Build identity shown on the About screen. Supplied by the desktop host so the UI layer has
 * no dependency on the application shell (and the version/base commit stay single-sourced).
 */
data class ShioriBuildInfo(
    val appName: String = "Shiori",
    val version: String,
    val upstreamBaseCommit: String,
    val dataDirectory: String,
    /** Files/components ported from Komikku, for provenance display. */
    val portedFiles: List<String> = emptyList(),
    val adaptedFiles: List<String> = emptyList(),
)
