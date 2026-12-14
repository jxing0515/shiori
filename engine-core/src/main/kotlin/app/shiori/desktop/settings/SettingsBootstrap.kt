package app.shiori.desktop.settings

import app.shiori.ui.settings.SettingsKeys
import tachiyomi.core.common.preference.JvmPreferenceStore
import java.io.File

/**
 * Reads the two download settings that must be known *before* the download engine is constructed
 * (T15). Kept in one place so "the settings page writes it" and "the composition root reads it"
 * cannot drift, and so it can be tested without starting the whole runtime.
 */
object SettingsBootstrap {

    /** `downloads_directory` when set, otherwise `<dataDir>/downloads` (the historical default). */
    fun downloadsDir(preferences: JvmPreferenceStore, defaultDir: File): File =
        preferences.getString(SettingsKeys.DOWNLOAD_DIRECTORY, "")
            .get()
            .takeIf { it.isNotBlank() }
            ?.let(::File)
            ?: defaultDir

    fun downloadConcurrency(preferences: JvmPreferenceStore): Int =
        preferences.getInt(SettingsKeys.DOWNLOAD_CONCURRENCY, SettingsKeys.DEFAULT_CONCURRENCY)
            .get()
            .coerceIn(SettingsKeys.MIN_CONCURRENCY, SettingsKeys.MAX_CONCURRENCY)
}
