package app.shiori.desktop.platform

import app.shiori.ui.platform.HostCapabilities
import app.shiori.ui.screens.MultiExtensionFilePicker
import app.shiori.ui.screens.parseFilePickerExtensions
import java.awt.Desktop
import java.awt.GraphicsEnvironment
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.io.File
import java.net.URI
import javax.swing.JFileChooser
import javax.swing.SwingUtilities
import javax.swing.filechooser.FileNameExtensionFilter

/**
 * Desktop implementation of [HostCapabilities] — the ADR-0001 D6 replacement for what the
 * Android app used to read from `LocalContext`.
 *
 * Uses `java.awt`/Swing only. No `android.*`, no stub, no reflection into Android APIs.
 * Failures are swallowed deliberately: opening a link is a best-effort side effect and must
 * never crash the UI (the caller already surfaces a snackbar where it matters).
 *
 * Also implements [MultiExtensionFilePicker] so the backup import dialog can offer both formats
 * (`.zip` + `.tachibk`) through the same picker.
 */
class DesktopHostCapabilities : HostCapabilities, MultiExtensionFilePicker {

    override fun openUri(uri: String) {
        runCatching {
            require(uri.isNotBlank()) { "empty uri" }
            val desktop = Desktop.getDesktop()
            if (desktop.isSupported(Desktop.Action.BROWSE)) {
                desktop.browse(URI(uri))
            }
        }
    }

    override fun openDirectory(path: String) {
        runCatching {
            val dir = File(path)
            if (!dir.exists()) dir.mkdirs()
            val desktop = Desktop.getDesktop()
            if (desktop.isSupported(Desktop.Action.OPEN)) {
                desktop.open(dir)
            }
        }
    }

    override fun copyToClipboard(text: String) {
        runCatching {
            val clipboard = Toolkit.getDefaultToolkit().systemClipboard
            clipboard.setContents(StringSelection(text), null)
        }
    }

    /**
     * Directory picker via Swing `JFileChooser` (AWT has no directory dialog).
     * Returns null when headless (tests/smoke) or when the user cancels.
     */
    override fun chooseDirectory(initialPath: String?): String? {
        if (GraphicsEnvironment.isHeadless()) return null
        var result: String? = null
        runCatching {
            val choose: () -> String? = {
                val chooser = JFileChooser().apply {
                    fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
                    dialogTitle = "Shiori - 选择下载目录"
                    initialPath?.takeIf { it.isNotBlank() }?.let { currentDirectory = File(it) }
                }
                if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
                    chooser.selectedFile?.absolutePath
                } else {
                    null
                }
            }
            result = if (SwingUtilities.isEventDispatchThread()) {
                choose()
            } else {
                var value: String? = null
                SwingUtilities.invokeAndWait { value = choose() }
                value
            }
        }
        return result
    }

    /**
     * T38/T9 — file-open dialog for 导入备份.
     *
     * [extension] keeps the historical single-extension contract (`"zip"` → the same filter as
     * before), and additionally accepts a comma/pipe-separated list (`"zip,tachibk"`) so one
     * dialog can offer a Shiori JSON backup and an official Komikku `.tachibk`. The backup import
     * uses [chooseFileToOpen]'s typed overload instead, but both routes build the same Swing
     * filter, so either spelling brings up the same picker.
     *
     * The dialog only *chooses*: no file is opened here. Reading happens in
     * [app.shiori.desktop.data.DesktopBackupStore] on an IO dispatcher, which is what keeps file
     * IO off the UI thread.
     */
    override fun chooseFileToOpen(
        title: String,
        extension: String?,
        initialPath: String?,
    ): String? = runDialog(title, extension, initialPath) { chooser ->
        chooser.showOpenDialog(null)
    }?.takeIf { chosen ->
        // JFileChooser returns the picked path even for a directory when a filter is set.
        File(chosen).isFile
    }

    /**
     * [MultiExtensionFilePicker] — the backup import asks for `.zip` + `.tachibk` at once.
     *
     * Delegates to the string overload with the list joined, so one code path builds the filter
     * (and any future fix to it applies to both).
     */
    override fun chooseFileToOpen(
        title: String,
        extensions: List<String>,
        initialPath: String?,
    ): String? = chooseFileToOpen(title, extension = extensions.joinToString(","), initialPath)

    /**
     * T38 — file-save dialog for 导出备份, pre-filled with the timestamped name and appending
     * `.zip` when the user typed a name without it. Existing files are confirmed by the chooser
     * itself; the store still writes through `.tmp` + atomic move.
     *
     * Unchanged by T9: export is still `.zip`-only.
     */
    override fun chooseFileToSave(
        title: String,
        suggestedName: String,
        extension: String?,
        initialPath: String?,
    ): String? {
        val chosen = runDialog(title, extension, initialPath) { chooser ->
            chooser.selectedFile = File(chooser.currentDirectory, suggestedName)
            chooser.showSaveDialog(null)
        } ?: return null
        val file = File(chosen)
        return if (extension != null && !file.name.endsWith(".$extension", ignoreCase = true)) {
            File(file.parentFile, "${file.name}.$extension").absolutePath
        } else {
            file.absolutePath
        }
    }

    /**
     * Shared dialog plumbing: headless (tests / smoke) returns null, a non-EDT caller is marshalled
     * onto the AWT thread, and every failure is swallowed (a picker that cannot open must not crash
     * the app; the caller simply sees "cancelled").
     *
     * The extension filter is built once here from [parseFilePickerExtensions] and installed before
     * [show] runs.
     */
    private fun runDialog(
        title: String,
        extension: String?,
        initialPath: String?,
        show: (JFileChooser) -> Int,
    ): String? {
        if (GraphicsEnvironment.isHeadless()) return null
        val requestedExtensions = parseFilePickerExtensions(extension)
        val filter = fileFilterFor(extension, requestedExtensions)
        var result: String? = null
        runCatching {
            val choose: () -> String? = {
                val chooser = JFileChooser().apply {
                    dialogTitle = "Shiori - $title"
                    fileSelectionMode = JFileChooser.FILES_ONLY
                    isMultiSelectionEnabled = false
                    isAcceptAllFileFilterUsed = requestedExtensions.isEmpty()
                    if (requestedExtensions.isNotEmpty()) fileFilter = filter
                    initialPath?.takeIf { it.isNotBlank() }?.let {
                        val dir = File(it)
                        if (dir.isDirectory) currentDirectory = dir
                    }
                }
                if (show(chooser) == JFileChooser.APPROVE_OPTION) {
                    chooser.selectedFile?.absolutePath
                } else {
                    null
                }
            }
            result = if (SwingUtilities.isEventDispatchThread()) {
                choose()
            } else {
                var value: String? = null
                SwingUtilities.invokeAndWait { value = choose() }
                value
            }
        }
        return result
    }

    /**
     * Swing filter for [extension].
     *
     * One extension keeps the exact historical label (`"zip 文件 (*.zip)"`) and pattern; a list
     * gets a combined label and every pattern, e.g. `文件 (*.zip, *.tachibk)`.
     */
    private fun fileFilterFor(
        extension: String?,
        requested: List<String>,
    ): FileNameExtensionFilter = when {
        requested.isEmpty() -> FileNameExtensionFilter("所有文件", "*")
        requested.size == 1 -> FileNameExtensionFilter(
            "$extension 文件 (*.$extension)",
            requested.single(),
        )
        else -> FileNameExtensionFilter(
            "文件 (${requested.joinToString(", ") { "*.$it" }})",
            *requested.toTypedArray(),
        )
    }
}
