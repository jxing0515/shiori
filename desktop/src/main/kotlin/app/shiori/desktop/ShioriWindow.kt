package app.shiori.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import app.shiori.desktop.platform.DesktopHostCapabilities
import app.shiori.desktop.platform.WindowsAccent
import app.shiori.desktop.settings.DesktopSettingsStore
import app.shiori.ui.ShioriApp
import app.shiori.ui.platform.LocalShioriSystemAccent
import app.shiori.ui.reader.LocalShioriImageLoader
import app.shiori.ui.screens.settings.ScheduledUpdateSettingsController
import app.shiori.ui.screens.settings.ScheduledUpdateSettingsState
import app.shiori.ui.settings.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * T43 — the Compose window over a [ShioriEngine] (ex-`ShioriRuntime`'s `ShioriWindowContent`).
 *
 * This is the only place where the engine graph touches the UI: the `:ui-shiori` screen tree is
 * built here from the engine's seam implementations, and the two UI-only adapters live here too
 * (they implement `:ui-shiori` ports, so they cannot move into the Compose-free engine):
 *
 *  - [DesktopHostCapabilities] — `java.awt`/Swing host capabilities (`openUri`, file pickers, …);
 *  - [UiSettingsStore] — maps the engine's 定时更新 controller types onto the UI's.
 *
 * The engine itself is built by [Main] (or by an e2e entry) and only closed there; this composable
 * never owns or closes it.
 */
@Composable
fun ShioriWindowContent(
    engine: ShioriEngine,
    pickExtensionFile: () -> String? = { null },
) {
    // T37: the Windows accent is read once (registry query, cached in the object) and published for
    // the 动态 theme preset. A missing value keeps `null`, which `ShioriTheme` treats as "fall back
    // to the default palette" rather than inventing a colour.
    val systemAccent = remember { WindowsAccent.read() }
    // T43: the UI's 定时更新 controller reads a StateFlow; the engine owns the persisted schedule and
    // this scope exists exactly as long as the composition.
    val uiScope = rememberCoroutineScope()
    val settingsStore = remember(engine, uiScope) { UiSettingsStore(engine.settingsStore, uiScope) }
    val hostCapabilities = remember { DesktopHostCapabilities() }

    CompositionLocalProvider(
        LocalShioriImageLoader provides engine.imageLoader,
        LocalShioriSystemAccent provides systemAccent,
    ) {
        ShioriApp(
            catalogue = engine.catalogue,
            libraryStore = engine.libraryStore,
            buildInfo = engine.buildInfo,
            host = hostCapabilities,
            readerPages = engine.pageSource,
            readerProgress = engine.progressStore,
            historyStore = engine.historyStore,
            updatesStore = engine.updatesStore,
            updateRunner = engine.updateRunner,
            libraryUpdateErrors = engine.libraryUpdateErrorStore,
            statisticsStore = engine.statisticsStore,
            categoryStore = engine.categoryStore,
            sortTagStore = engine.sortTagStore,
            settingsStore = settingsStore,
            settingsActions = engine.settingsActions,
            downloads = engine.downloads,
            detailStore = engine.mangaDetailStore,
            extensions = engine.extensionManager,
            pickExtensionFile = pickExtensionFile,
            storageUsage = engine.storageUsage,
            backupStore = engine.backupStore,
        )
    }
}

/**
 * T43 — the `:desktop` half of the 定时更新 controls.
 *
 * `app.shiori.ui.screens.settings.ScheduledUpdateSettingsContent` looks for this capability on the
 * installed `SettingsStore` (`LocalShioriSettingsStore.current as? ScheduledUpdateSettingsController`).
 * The engine cannot implement that interface (it lives in `:ui-shiori`, which would drag Compose
 * into the engine), so the window wraps the engine store: every `SettingsStore` member is
 * delegated, and the three schedule fields are mapped 1:1 from the engine state. Values and
 * setters are identical to the pre-T43 behaviour; the section renders exactly as before.
 */
private class UiSettingsStore(
    private val engineStore: DesktopSettingsStore,
    scope: CoroutineScope,
) : SettingsStore by engineStore, ScheduledUpdateSettingsController {

    override val scheduledUpdateState: StateFlow<ScheduledUpdateSettingsState> =
        engineStore.scheduledUpdateState
            .map { state ->
                ScheduledUpdateSettingsState(
                    enabled = state.enabled,
                    intervalHours = state.intervalHours,
                    nextRunAt = state.nextRunAt,
                )
            }
            .stateIn(scope, SharingStarted.Eagerly, engineStore.scheduledUpdateState.value.toUiState())

    override val intervalHoursOptions: List<Int> get() = engineStore.intervalHoursOptions

    override fun setEnabled(enabled: Boolean) {
        engineStore.setEnabled(enabled)
    }

    override fun setIntervalHours(hours: Int) {
        engineStore.setIntervalHours(hours)
    }
}

private fun app.shiori.desktop.settings.ScheduledUpdateSettingsState.toUiState(): ScheduledUpdateSettingsState =
    ScheduledUpdateSettingsState(
        enabled = enabled,
        intervalHours = intervalHours,
        nextRunAt = nextRunAt,
    )
