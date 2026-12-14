package app.shiori.ui.screens.settings

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import app.shiori.ui.ShioriTestTags
import app.shiori.ui.platform.LocalShioriStrings

/**
 * 进度记录 (T36) — upstream's tracking / progress-sync category.
 *
 * Upstream this category logs into an account and uploads each chapter's page position to a
 * server, so another device can resume. The desktop build has no account service, and
 * "upload / download to a local backup file" is not sync (same machine, manual copy, no conflict
 * rule). Rather than a dead "sync now" button, the page states why and names what does exist.
 *
 * No interactive control here on purpose — every row is a paragraph.
 */
@Composable
fun ProgressSettingsScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalShioriStrings.current
    SettingsScaffold(
        title = strings.settingsProgress,
        onBack = onBack,
        modifier = modifier,
        screenTag = ShioriTestTags.SETTINGS_PROGRESS_SCREEN,
    ) {
        ProgressSettingsContent()
    }
}

/** T36: the page body, embeddable in the two-pane right pane. */
@Composable
fun ColumnScope.ProgressSettingsContent() {
    val strings = LocalShioriStrings.current

    SettingsSection(title = strings.progressUpstreamTitle)
    SettingsNote(text = strings.progressUpstreamBody)

    SettingsSection(title = strings.progressDesktopTitle)
    SettingsNote(text = strings.progressDesktopBody)

    SettingsSection(title = strings.progressExistingTitle)
    SettingsNote(text = strings.progressExistingBody)

    SettingsNote(text = strings.progressNoSwitchNote)
}
