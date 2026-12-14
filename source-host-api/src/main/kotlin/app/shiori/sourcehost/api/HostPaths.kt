package app.shiori.sourcehost.api

import java.nio.file.Path

/**
 * Platform locations the extension host and the UI agree on.
 *
 * Kept in `:source-host-api` (zero dependencies) so the UI process can compute the default
 * extension directory without linking `:source-host-native` (T6R process isolation).
 */
object HostPaths {

    /**
     * Suwayomi's default extension directory, which is also where Tachidesk keeps the user's
     * installed extensions:
     *
     *  Windows  `%LOCALAPPDATA%\Tachidesk\extensions`
     *  macOS    `~/Library/Application Support/Tachidesk/extensions`
     *  Linux    `$XDG_DATA_HOME/Tachidesk/extensions` (or `~/.local/share/...`)
     */
    fun defaultExtensionsDir(): Path {
        val os = System.getProperty("os.name").orEmpty().lowercase()
        val home = Path.of(System.getProperty("user.home"))
        val base = when {
            os.contains("win") ->
                System.getenv("LOCALAPPDATA")?.takeIf { it.isNotBlank() }?.let { Path.of(it) }
                    ?: home.resolve("AppData").resolve("Local")

            os.contains("mac") || os.contains("darwin") ->
                home.resolve("Library").resolve("Application Support")

            else ->
                System.getenv("XDG_DATA_HOME")?.takeIf { it.isNotBlank() }?.let { Path.of(it) }
                    ?: home.resolve(".local").resolve("share")
        }
        return base.resolve("Tachidesk").resolve("extensions")
    }
}
