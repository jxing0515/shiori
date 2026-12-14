package app.shiori.ui.screens.settings

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import app.shiori.ui.ShioriTestTags
import app.shiori.ui.platform.LocalShioriHost
import app.shiori.ui.platform.LocalShioriStrings
import app.shiori.ui.settings.LocalShioriSettingsActions
import app.shiori.ui.settings.LocalShioriSettingsStore
import app.shiori.ui.settings.SettingsKeys

/**
 * 下载 — concurrency (immediate) and the download directory (next start).
 *
 * Consumers:
 *  - concurrency: `SettingsStore.setDownloadConcurrency` -> `DownloadEngine.setConcurrency` in the
 *    desktop implementation (the engine's `snapshot.concurrency` changes);
 *  - directory: persisted preference read by `ShioriRuntime` when it builds the download engine,
 *    so it applies on the next start (stated on the page — an in-flight migration of partial
 *    downloads would be dishonest to promise).
 *
 * The "Wi-Fi only" upstream toggle has no desktop meaning and there is no automatic download
 * trigger, so it is explained instead of shown as a dead switch.
 */
@Composable
fun DownloadSettingsScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalShioriStrings.current
    SettingsScaffold(
        title = strings.settingsDownloads,
        onBack = onBack,
        modifier = modifier,
        screenTag = ShioriTestTags.SETTINGS_DOWNLOADS_SCREEN,
    ) {
        DownloadSettingsContent()
    }
}

/** T36: the page body, embeddable in the two-pane right pane. */
@Composable
fun ColumnScope.DownloadSettingsContent() {
    val strings = LocalShioriStrings.current
    val store = LocalShioriSettingsStore.current
    val actions = LocalShioriSettingsActions.current
    val host = LocalShioriHost.current
    val settings by store.settings.collectAsState()

    val currentDirectory = settings.downloadDirectory?.takeIf { it.isNotBlank() }
        ?: actions.downloadDirectory

    SettingsSection(title = strings.settingsDownloads)
    SettingsChoiceRow(
        title = strings.downloadConcurrency,
        summary = strings.downloadConcurrencySummary,
        options = listOf(1, 2, 3, 4, 6, 8).map { it to "$it" },
        selected = settings.downloadConcurrency,
        onSelect = store::setDownloadConcurrency,
        testPrefix = "download-concurrency",
    )

    SettingsRow(
        title = strings.downloadDirectory,
        value = currentDirectory,
    )
    SettingsRow(
        title = strings.changeDownloadDirectory,
        onClick = {
            host.chooseDirectory(currentDirectory)?.let(store::setDownloadDirectory)
        },
        modifier = Modifier.testTag(ShioriTestTags.SETTINGS_CHANGE_DOWNLOAD_DIR),
    )
    SettingsRow(
        title = strings.openDownloadDirectory,
        onClick = { host.openDirectory(currentDirectory) },
        modifier = Modifier.testTag(ShioriTestTags.SETTINGS_OPEN_DOWNLOAD_DIR),
    )
    SettingsNote(text = strings.downloadDirectoryRestartNote)
    SettingsNote(text = strings.downloadNetworkNote)
    SettingsNote(
        text = "并发上限 ${SettingsKeys.MIN_CONCURRENCY}–${SettingsKeys.MAX_CONCURRENCY}",
    )
}
