package app.shiori.ui.screens.settings

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import app.shiori.ui.ShioriTestTags
import app.shiori.ui.platform.LocalShioriStrings
import app.shiori.ui.settings.LocalShioriSettingsStore

/**
 * 隐私 (T36) — upstream's app-lock category.
 *
 * **应用锁 is deliberately not implemented.** A desktop process runs under the user's own account,
 * and the database sits in that account's data directory: any program running as the same user can
 * read it. A password box that only gates the startup window would not protect the data, but would
 * make it *look* protected — so the page explains that instead of drawing a fake lock.
 *
 * What is real here: 无痕模式. The switch writes the same `incognito_mode` preference
 * `ReaderDataBridge.saveProgress` checks before every write (T35), so turning it on stops chapter
 * read flags, last-page positions and history rows from being written — no restart, no fake state.
 */
@Composable
fun PrivacySettingsScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalShioriStrings.current
    SettingsScaffold(
        title = strings.settingsPrivacy,
        onBack = onBack,
        modifier = modifier,
        screenTag = ShioriTestTags.SETTINGS_PRIVACY_SCREEN,
    ) {
        PrivacySettingsContent()
    }
}

/** T36: the page body, embeddable in the two-pane right pane. */
@Composable
fun ColumnScope.PrivacySettingsContent() {
    val strings = LocalShioriStrings.current
    val store = LocalShioriSettingsStore.current
    val settings by store.settings.collectAsState()

    SettingsSection(title = strings.privacySecuritySection)
    // Deliberately not a switch and not a clickable row: there is nothing to turn on.
    SettingsRow(
        title = strings.privacyAppLockTitle,
        summary = strings.privacyAppLockSummary,
        modifier = Modifier.testTag(ShioriTestTags.SETTINGS_PRIVACY_APP_LOCK),
    )
    SettingsNote(text = strings.privacyAppLockBody)

    SettingsSection(title = strings.privacyRecordsSection)
    SettingsSwitchRow(
        title = strings.moreIncognitoMode,
        summary = strings.moreIncognitoModeSummary,
        checked = settings.incognitoMode,
        onCheckedChange = store::setIncognitoMode,
        switchTag = ShioriTestTags.SETTINGS_PRIVACY_INCOGNITO_SWITCH,
    )
    SettingsNote(text = strings.privacyIncognitoBody)
    SettingsNote(text = strings.privacyIncognitoNoHistoryNote)
}
