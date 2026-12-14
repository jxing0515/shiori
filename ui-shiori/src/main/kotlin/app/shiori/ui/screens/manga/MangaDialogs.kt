package app.shiori.ui.screens.manga

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bookmarks
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.shiori.ui.ShioriTestTags
import app.shiori.ui.model.LibraryRemoval
import app.shiori.ui.platform.LocalShioriStrings
import tachiyomi.presentation.core.components.LabeledCheckbox
import tachiyomi.presentation.core.components.material.padding

/**
 * T24 — 从书架移除 (upstream `ClearMangaDialog` + `MangaScreenModel.clearManga`).
 *
 * Upstream asks two independent checkboxes: delete the downloaded data, delete the chapter rows
 * from the database. Keeping both explicit is the point — "remove from shelf" alone must not
 * silently destroy the reading progress of a series the user may re-add later. Not a verbatim
 * port: upstream's dialog is driven by moko `StringResource` + `CheckboxState`, and the actual
 * teardown lives in `MangaScreenModel`. Here the same choice is returned to the caller as
 * [LibraryRemoval] and executed by the data layer.
 */
@Composable
fun MangaDeleteDialog(
    title: String,
    chapterCount: Int,
    downloadedCount: Int,
    onDismiss: () -> Unit,
    onConfirm: (LibraryRemoval) -> Unit,
) {
    val strings = LocalShioriStrings.current
    var deleteChapters by remember { mutableStateOf(false) }
    var deleteDownloads by remember { mutableStateOf(false) }

    AlertDialog(
        modifier = Modifier.testTag(ShioriTestTags.MANGA_DELETE_DIALOG),
        onDismissRequest = onDismiss,
        title = { Text(strings.deleteLibraryTitle) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(strings.deleteLibraryBody(title))
                LabeledCheckbox(
                    label = strings.deleteLibraryChapters(chapterCount),
                    checked = deleteChapters,
                    onCheckedChange = { deleteChapters = it },
                    modifier = Modifier.testTag(ShioriTestTags.MANGA_DELETE_CHAPTERS),
                )
                LabeledCheckbox(
                    label = if (downloadedCount > 0) {
                        strings.deleteLibraryDownloads(downloadedCount)
                    } else {
                        strings.deleteLibraryNoDownloads
                    },
                    checked = deleteDownloads,
                    onCheckedChange = { deleteDownloads = it },
                    enabled = downloadedCount > 0,
                    modifier = Modifier.testTag(ShioriTestTags.MANGA_DELETE_DOWNLOADS),
                )
                Text(
                    text = strings.deleteLibraryNote,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = MaterialTheme.padding.small),
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag(ShioriTestTags.MANGA_DELETE_CANCEL),
            ) {
                Text(strings.cancel)
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onConfirm(
                        LibraryRemoval(
                            deleteChapters = deleteChapters,
                            deleteDownloads = deleteDownloads,
                        ),
                    )
                },
                modifier = Modifier.testTag(ShioriTestTags.MANGA_DELETE_CONFIRM),
            ) {
                Text(strings.deleteLibraryConfirm, color = MaterialTheme.colorScheme.error)
            }
        },
    )
}

/**
 * T24 — the tracking entry.
 *
 * Tracking services are deliberately **not** integrated in this version, so the row states that
 * and never fakes a login screen. It is also not a dead link: tapping it explains exactly what is
 * missing and where the read state actually lives.
 */
@Composable
fun MangaTrackingRow(
    onSetUp: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalShioriStrings.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .testTag(ShioriTestTags.MANGA_TRACKING_ENTRY)
            .clickable(onClick = onSetUp)
            .padding(horizontal = MaterialTheme.padding.medium, vertical = MaterialTheme.padding.small),
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Outlined.Bookmarks,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(text = strings.tracking, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = strings.trackingNotConnected,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        TextButton(
            onClick = onSetUp,
            modifier = Modifier.testTag(ShioriTestTags.MANGA_TRACKING_SETTINGS),
        ) {
            Text(strings.trackingSetUp)
        }
    }
}

/** Explains why the tracking entry does nothing yet (upstream: `TrackInfoDialog`, not ported). */
@Composable
fun TrackingNotConnectedDialog(onDismiss: () -> Unit) {
    val strings = LocalShioriStrings.current
    AlertDialog(
        modifier = Modifier.testTag(ShioriTestTags.MANGA_TRACKING_DIALOG),
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Outlined.Info, contentDescription = null) },
        title = { Text(strings.trackingDialogTitle) },
        text = { Text(strings.trackingDialogBody) },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.testTag(ShioriTestTags.MANGA_TRACKING_DIALOG_OK),
            ) {
                Text(strings.trackingDialogOk)
            }
        },
    )
}
