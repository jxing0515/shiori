package app.shiori.desktop.source

import java.awt.FileDialog
import java.awt.Frame
import java.awt.GraphicsEnvironment
import java.io.File

/**
 * Native file picker for extension packages (T22).
 *
 * Kept in `:desktop` on purpose: `:ui-shiori` gets a `() -> String?` lambda, so the Compose UI
 * has no AWT dialog dependency and UI tests can inject a path. Returns `null` when the user
 * cancels or when there is no display (headless test runs).
 */
object ExtensionFilePicker {

    private val accepted = setOf("apk", "jar")

    fun pick(parent: Frame? = null): String? {
        if (GraphicsEnvironment.isHeadless()) return null
        val dialog = FileDialog(parent, "选择扩展（.apk / .jar）", FileDialog.LOAD)
        dialog.setFilenameFilter { _, name ->
            name.substringAfterLast('.', "").lowercase() in accepted
        }
        dialog.isVisible = true
        val chosen = dialog.file ?: return null
        val directory = dialog.directory ?: return null
        return File(directory, chosen).absolutePath
    }
}
