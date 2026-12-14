package app.shiori.ui.settings

import androidx.compose.runtime.staticCompositionLocalOf

/**
 * T42 — the Compose `CompositionLocal`s for the settings seams.
 *
 * The seams themselves ([SettingsStore] / [SettingsActions] / [SettingsKeys] / [ShioriSettings])
 * moved to `:engine-api` so an engine process can read the same settings contract without loading
 * Compose. These three values stay here because `staticCompositionLocalOf` is a Compose type:
 * nothing outside the Compose UI (and its tests) can use them anyway.
 *
 * Split out of `settings/SettingsStore.kt`; same package, so every call site is unchanged.
 */
val LocalShioriSettings = staticCompositionLocalOf { ShioriSettings() }

val LocalShioriSettingsStore = staticCompositionLocalOf<SettingsStore> {
    InMemorySettingsStore()
}

val LocalShioriSettingsActions = staticCompositionLocalOf<SettingsActions> { NoOpSettingsActions }
