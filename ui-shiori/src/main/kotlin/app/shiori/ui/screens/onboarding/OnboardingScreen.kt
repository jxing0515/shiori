package app.shiori.ui.screens.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.RocketLaunch
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.shiori.ui.ShioriTestTags
import app.shiori.ui.components.ContentColumnWidth
import app.shiori.ui.platform.LocalShioriHost
import app.shiori.ui.platform.LocalShioriStrings
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.screens.InfoScreen

/**
 * T26 — 首次启动引导 (upstream `presentation/more/onboarding/OnboardingScreen` + its steps).
 *
 * What is the same as upstream: the `InfoScreen` shell (ported verbatim), a single "开始使用"
 * accept button and a "跳过" reject button, and one screen that explains where data lives and how
 * sources get installed. What is deliberately different:
 *
 *  - upstream has a **Theme** step, a **Storage picker** step (SAF, Android-only), a **Permission**
 *    step (Android storage permission) and a **Guides/Restore backup** step. On the desktop the
 *    theme is in Settings, storage is a fixed data directory with an "open folder" action, and
 *    there are no runtime permissions — so the steps collapse into explanatory sections instead of
 *    fake controls;
 *  - the language row is a **stated limitation**, not a picker: i18n is not wired (ADR-0001 R1),
 *    so the UI is Chinese-only and a selector that does nothing would be dishonest;
 *  - backup restore is not implemented in this milestone, so the section says so instead of
 *    offering a button that cannot work.
 *
 * Completion/skip is persisted by the caller (`SettingsStore.setOnboardingDone(true)`), which is
 * what makes the screen appear exactly once.
 */
@Composable
fun OnboardingScreen(
    dataDirectory: String,
    onOpenDataDirectory: () -> Unit,
    onComplete: () -> Unit,
    onSkip: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalShioriStrings.current
    val host = LocalShioriHost.current

    InfoScreen(
        icon = Icons.Outlined.RocketLaunch,
        headingText = strings.onboardingHeading,
        subtitleText = strings.onboardingSubtitle,
        acceptText = strings.onboardingStart,
        onAcceptClick = onComplete,
        rejectText = strings.onboardingSkip,
        onRejectClick = onSkip,
        // T41: the guide used to stretch its body and its two buttons across the whole window
        // (2510px on a 2560px window). It is not part of a content-column provider — the onboarding
        // replaces the shell, so there is no screen root to publish a spec from; the ported
        // `InfoScreen` takes the width directly instead (§2.4 of the design).
        contentMaxWidth = ContentColumnWidth.Lists,
    ) {
        Column(
            modifier = modifier
                .fillMaxWidth()
                .testTag(ShioriTestTags.ONBOARDING_SCREEN),
            verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.medium),
        ) {
            // Language: honest limitation, no fake picker.
            Section(
                title = strings.onboardingLanguageTitle,
                tag = ShioriTestTags.ONBOARDING_LANGUAGE,
            ) {
                Text(
                    text = strings.onboardingLanguageValue,
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = strings.onboardingLanguageNote,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            // Data directory: the real path this process uses, with a real "open" action.
            Section(
                title = strings.onboardingDataTitle,
                tag = ShioriTestTags.ONBOARDING_DATA_DIR,
            ) {
                Text(
                    text = dataDirectory,
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = strings.onboardingDataNote,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
                Button(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(ShioriTestTags.ONBOARDING_OPEN_DATA_DIR),
                    onClick = {
                        if (dataDirectory.isNotBlank()) host.openDirectory(dataDirectory)
                    },
                ) {
                    Text(strings.onboardingOpenDataDir)
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            Section(title = strings.onboardingExtensionsTitle) {
                Text(
                    text = strings.onboardingExtensionsNote,
                    style = MaterialTheme.typography.bodySmall,
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            // Backup restore: not implemented — say it, do not pretend.
            Section(
                title = strings.onboardingBackupTitle,
                tag = ShioriTestTags.ONBOARDING_BACKUP,
            ) {
                Text(
                    text = strings.onboardingBackupNote,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }

            Text(
                text = strings.onboardingFootnote,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
}

@Composable
private fun Section(
    title: String,
    tag: String? = null,
    content: @Composable () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (tag == null) Modifier else Modifier.testTag(tag)),
        verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.extraSmall),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
        )
        content()
    }
}
