package app.shiori.ui.platform

import androidx.compose.runtime.staticCompositionLocalOf

/**
 * ADR-0001 D6 — `LocalContext` replacement #1.
 *
 * The UI process has no `android.content.Context`. Everything the app used to borrow from it
 * (open a link, reveal a folder, clipboard) is an explicit capability here, implemented by the
 * desktop host in `Main.kt` with `java.awt.Desktop` / `java.awt.Toolkit`.
 *
 * No Android types may appear in this interface.
 */
interface HostCapabilities {
    fun openUri(uri: String)

    fun openDirectory(path: String)

    fun copyToClipboard(text: String)

    /**
     * Native directory picker. Returns the chosen absolute path, or null when the user cancelled
     * or the platform has no picker (headless tests use the NoOp default).
     */
    fun chooseDirectory(initialPath: String? = null): String? = null

    /**
     * T38 — native open-file dialog, restricted to [extension] when it is not null (e.g. `zip`).
     *
     * Returns the chosen absolute path, or null when the user cancelled (or there is no picker).
     * The dialog does no IO: whoever asked opens the file through its own store on an IO thread.
     */
    fun chooseFileToOpen(
        title: String,
        extension: String? = null,
        initialPath: String? = null,
    ): String? = null

    /**
     * T38 — native save-file dialog with a pre-filled [suggestedName].
     *
     * Returns the absolute path the user chose (already carrying the extension), or null on
     * cancel. The file itself is written by the backup store, not here.
     */
    fun chooseFileToSave(
        title: String,
        suggestedName: String,
        extension: String? = null,
        initialPath: String? = null,
    ): String? = null

    companion object {
        /** Used by previews/tests that do not exercise host integration. */
        val NoOp: HostCapabilities = object : HostCapabilities {
            override fun openUri(uri: String) = Unit
            override fun openDirectory(path: String) = Unit
            override fun copyToClipboard(text: String) = Unit
            override fun chooseDirectory(initialPath: String?): String? = null
        }
    }
}

val LocalShioriHost = staticCompositionLocalOf<HostCapabilities> { HostCapabilities.NoOp }

/**
 * T37 — the OS accent colour for the 动态 theme preset, as ARGB, or `null` when the platform does
 * not expose one.
 *
 * The desktop host reads Windows' DWM `ColorizationColor` once at startup and provides it here;
 * previews, UI tests and non-Windows hosts leave the default `null`, and the 动态 preset then falls
 * back to the DEFAULT palette instead of inventing a colour (the settings page says so).
 */
val LocalShioriSystemAccent = staticCompositionLocalOf<Long?> { null }
