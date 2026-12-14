package app.shiori.ui.screens

import app.shiori.ui.platform.HostCapabilities

/**
 * Optional [HostCapabilities] companion capability: a native open-file dialog that can restrict
 * the picker to **several** extensions at once.
 *
 * The base [HostCapabilities.chooseFileToOpen] keeps its historical single-extension signature so
 * every existing host, fake and preview keeps working unchanged; hosts whose picker can filter on
 * more than one type (the desktop Swing chooser) additionally implement this interface. The backup
 * import is the only place that needs it today: a Shiori JSON backup is `.zip`, an official Komikku
 * backup is `.tachibk`, and the user must be able to pick either from the same dialog.
 *
 * Lives next to the only screen that needs it; the base seam stays untouched.
 */
interface MultiExtensionFilePicker {
    /**
     * Returns the chosen absolute path, or `null` when the user cancelled (or there is no picker).
     * [extensions] are bare lower-case extensions without the dot, e.g. `["zip", "tachibk"]`.
     */
    fun chooseFileToOpen(
        title: String,
        extensions: List<String>,
        initialPath: String?,
    ): String?
}

/**
 * Canonical parser for the `extension` argument of the file dialogs.
 *
 * The historical contract is a single extension (`"zip"`). To keep that call site behaviour
 * identical while allowing multi-type dialogs, implementations accept a comma- or pipe-separated
 * list (`"zip,tachibk"`) as well. Entries are trimmed, a leading `.` is ignored, case is folded,
 * blanks are dropped and duplicates collapse; `null`/blank yields an empty list ("all files").
 *
 * Used by `DesktopHostCapabilities` to build the Swing `FileNameExtensionFilter`, and by the backup
 * screen's tests to assert the filter request contains both extensions.
 */
fun parseFilePickerExtensions(extension: String?): List<String> =
    extension.orEmpty()
        .split(',', '|')
        .map { it.trim().trimStart('.').lowercase() }
        .filter { it.isNotEmpty() }
        .distinct()
