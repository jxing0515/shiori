package app.shiori.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import app.shiori.ui.ShioriTestTags
import app.shiori.ui.platform.LocalShioriStrings
import app.shiori.ui.screens.settings.SettingsNote
import app.shiori.ui.screens.settings.SettingsRow
import app.shiori.ui.screens.settings.SettingsScaffold
import app.shiori.ui.screens.settings.SettingsSection
import tachiyomi.presentation.core.components.material.padding

/**
 * 批量导入 — upstream `exh.ui.batchadd.BatchAddScreen` (SY feature: paste a batch of manga URLs
 * and add all of them to the library).
 *
 * This version does not implement that pipeline: the extension host exposes browsing, search and
 * chapter reading, and nothing hands the shelf a URL list. So the page is honest about it — no
 * input field, no import button — and tells the user how to add manga one by one today.
 */
@Composable
fun BatchImportScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalShioriStrings.current

    SettingsScaffold(
        title = strings.batchImportTitle,
        onBack = onBack,
        modifier = modifier,
        screenTag = ShioriTestTags.BATCH_IMPORT_SCREEN,
    ) {
        SettingsSection(title = strings.batchImportHeading)
        SettingsRow(
            title = strings.batchImportStatus,
            summary = strings.batchImportSummaryLine,
        )
        SettingsNote(text = strings.batchImportExplanation)

        SettingsSection(title = strings.batchImportManualTitle)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = MaterialTheme.padding.medium),
            verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.extraSmall),
        ) {
            strings.batchImportManualSteps.forEachIndexed { index, step ->
                Text(
                    text = "${index + 1}. $step",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        SettingsNote(text = strings.batchImportNotFake)
    }
}
