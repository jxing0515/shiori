package app.shiori.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.shiori.ui.ShioriTestTags
import app.shiori.ui.data.BackupImpactView
import app.shiori.ui.data.BackupMode
import app.shiori.ui.platform.LocalShioriStrings
import tachiyomi.presentation.core.components.material.padding

/**
 * T38 — the file the user picked and the impact preview currently shown for it.
 *
 * `loading` is true while the second `preview(mode)` call runs: the mode buttons and the confirm
 * button stay disabled so the numbers on screen always belong to the mode you are about to apply.
 */
internal data class BackupPreviewState(
    val path: String,
    val fileName: String,
    val mode: BackupMode,
    val impact: BackupImpactView,
    val loading: Boolean = false,
)

/**
 * T38 — step 2 of the import: what this file would change, and in which mode.
 *
 * The numbers come from `BackupManager.preview(file, mode)` against the *current* library, so the
 * dialog is opened only after that call succeeded. Switching 合并/覆盖 recomputes them: MERGE never
 * overwrites, OVERWRITE reports how many existing rows it would discard. The confirm button for
 * OVERWRITE says 覆盖导入… because it leads to the second confirmation, not to the import itself.
 */
@Composable
internal fun BackupPreviewDialog(
    state: BackupPreviewState,
    onSelectMode: (BackupMode) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val strings = LocalShioriStrings.current
    val impact = state.impact

    AlertDialog(
        modifier = Modifier.testTag(ShioriTestTags.BACKUP_PREVIEW_DIALOG),
        onDismissRequest = onDismiss,
        title = { Text(strings.backupPreviewTitle(state.fileName)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = strings.backupPreviewSource(impact.backup),
                    modifier = Modifier.testTag(ShioriTestTags.BACKUP_PREVIEW_SOURCE),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = strings.backupPreviewMangas(impact.mangas),
                    modifier = Modifier.testTag(ShioriTestTags.BACKUP_PREVIEW_MANGAS),
                    style = MaterialTheme.typography.bodyLarge,
                )
                Text(
                    text = strings.backupPreviewChapters(impact.chapters),
                    modifier = Modifier.testTag(ShioriTestTags.BACKUP_PREVIEW_CHAPTERS),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = strings.backupPreviewCategories(impact.categories),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = strings.backupPreviewHistory(impact.history),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = strings.backupPreviewPreferences(impact.preferences),
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (impact.totalAdded == 0 && impact.totalOverwritten == 0) {
                    Text(
                        text = strings.backupPreviewNothingToWrite,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = strings.backupPreviewModeLabel,
                    style = MaterialTheme.typography.titleSmall,
                )
                BackupModeOption(
                    mode = BackupMode.MERGE,
                    selected = state.mode == BackupMode.MERGE,
                    enabled = !state.loading,
                    tag = ShioriTestTags.BACKUP_PREVIEW_MODE_MERGE,
                    onSelect = onSelectMode,
                )
                BackupModeOption(
                    mode = BackupMode.OVERWRITE,
                    selected = state.mode == BackupMode.OVERWRITE,
                    enabled = !state.loading,
                    tag = ShioriTestTags.BACKUP_PREVIEW_MODE_OVERWRITE,
                    onSelect = onSelectMode,
                )
                if (state.loading) {
                    Text(
                        text = strings.backupPreviewComputing,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                enabled = !state.loading,
                modifier = Modifier.testTag(ShioriTestTags.BACKUP_PREVIEW_CONFIRM),
            ) {
                Text(
                    if (state.mode == BackupMode.OVERWRITE) {
                        strings.backupPreviewConfirmOverwrite
                    } else {
                        strings.backupPreviewConfirmMerge
                    },
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag(ShioriTestTags.BACKUP_PREVIEW_CANCEL),
            ) {
                Text(strings.backupPreviewCancel)
            }
        },
    )
}

/** One 合并 / 覆盖 choice: the whole row is clickable so the target is not a 4 dp radio button. */
@Composable
private fun BackupModeOption(
    mode: BackupMode,
    selected: Boolean,
    enabled: Boolean,
    tag: String,
    onSelect: (BackupMode) -> Unit,
) {
    val strings = LocalShioriStrings.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(tag)
            .clickable(enabled = enabled) { onSelect(mode) }
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
    ) {
        RadioButton(
            selected = selected,
            onClick = { onSelect(mode) },
            enabled = enabled,
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(text = strings.backupModeLabel(mode), style = MaterialTheme.typography.bodyLarge)
            Text(
                text = when (mode) {
                    BackupMode.MERGE -> strings.backupModeMergeHint
                    BackupMode.OVERWRITE -> strings.backupModeOverwriteHint
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * T38 — step 3 for OVERWRITE only: an explicit second confirmation.
 *
 * It names the numbers that will be discarded ("现有 N 本漫画/章节/分类会被清空…") instead of a
 * generic "are you sure", and states that the operation cannot be undone. Nothing is written until
 * this dialog's 确认覆盖 is pressed.
 */
@Composable
internal fun BackupOverwriteConfirmDialog(
    impact: BackupImpactView,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val strings = LocalShioriStrings.current
    AlertDialog(
        modifier = Modifier.testTag(ShioriTestTags.BACKUP_OVERWRITE_CONFIRM_DIALOG),
        onDismissRequest = onDismiss,
        title = { Text(strings.backupOverwriteTitle) },
        text = {
            Text(
                text = strings.backupOverwriteBody(impact),
                modifier = Modifier.testTag(ShioriTestTags.BACKUP_OVERWRITE_CONFIRM_BODY),
                style = MaterialTheme.typography.bodyMedium,
            )
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                modifier = Modifier.testTag(ShioriTestTags.BACKUP_OVERWRITE_CONFIRM_ACTION),
            ) {
                Text(
                    text = strings.backupOverwriteConfirm,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag(ShioriTestTags.BACKUP_OVERWRITE_CONFIRM_CANCEL),
            ) {
                Text(strings.backupOverwriteCancel)
            }
        },
    )
}
