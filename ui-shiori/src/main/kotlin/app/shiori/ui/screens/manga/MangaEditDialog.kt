package app.shiori.ui.screens.manga

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.shiori.ui.ShioriTestTags
import app.shiori.ui.model.MangaEdit
import app.shiori.ui.model.MangaStatus
import app.shiori.ui.model.MangaSummary
import app.shiori.ui.platform.LocalShioriStrings
import app.shiori.ui.components.statusLabel

/**
 * T24 — 编辑漫画信息 (upstream `EditMangaDialog`).
 *
 * Not a verbatim port: the upstream dialog is an `AndroidView` over a ViewBinding XML layout with
 * `TextInputLayout`s, a `SpinnerAdapter` and a `ChipGroup` (Material Components views). The
 * *semantics* are kept one-to-one:
 *
 *  - every field shows the **source value as a hint**, exactly like upstream's
 *    `SYMR.strings.*_hint` supporting texts, so the user can tell what they override;
 *  - "恢复源数据" is upstream's `resetInfo` (clear to the source values);
 *  - saving writes only the fields that differ from the source (upstream `SetCustomMangaInfo`),
 *    which is what keeps `og_*` untouched.
 */
@Composable
fun MangaEditDialog(
    effective: MangaSummary,
    source: MangaSummary,
    current: MangaEdit,
    onDismiss: () -> Unit,
    onSave: (MangaEdit) -> Unit,
) {
    val strings = LocalShioriStrings.current
    var title by remember(effective.url) { mutableStateOf(effective.title) }
    var author by remember(effective.url) { mutableStateOf(effective.author.orEmpty()) }
    var artist by remember(effective.url) { mutableStateOf(effective.artist.orEmpty()) }
    var cover by remember(effective.url) { mutableStateOf(effective.thumbnailUrl.orEmpty()) }
    var description by remember(effective.url) { mutableStateOf(effective.description.orEmpty()) }
    var genres by remember(effective.url) { mutableStateOf(current.genres?.joinToString("，") ?: effective.genres.joinToString("，")) }
    var status by remember(effective.url) { mutableStateOf(effective.status) }
    var statusExpanded by remember { mutableStateOf(false) }

    fun edit(): MangaEdit {
        fun override(value: String, original: String?): String? =
            value.trim().takeIf { it.isNotEmpty() && it != original }

        val tags = genres.split(',', '，')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        return MangaEdit(
            title = override(title, source.title),
            author = override(author, source.author),
            artist = override(artist, source.artist),
            thumbnailUrl = override(cover, source.thumbnailUrl),
            description = override(description, source.description),
            genres = tags.takeIf { it.isNotEmpty() && it != source.genres },
            status = status.takeIf { it != source.status },
        )
    }

    fun resetToSource() {
        title = source.title
        author = source.author.orEmpty()
        artist = source.artist.orEmpty()
        cover = source.thumbnailUrl.orEmpty()
        description = source.description.orEmpty()
        genres = source.genres.joinToString("，")
        status = source.status
    }

    AlertDialog(
        modifier = Modifier.testTag(ShioriTestTags.MANGA_EDIT_DIALOG),
        onDismissRequest = onDismiss,
        title = { Text(strings.editMangaTitle) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = strings.editSourceHint(source.title),
                    modifier = Modifier.testTag(ShioriTestTags.MANGA_EDIT_SOURCE_HINT),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                EditField(
                    tag = ShioriTestTags.MANGA_EDIT_TITLE,
                    label = strings.editTitleField,
                    value = title,
                    source = source.title,
                    onChange = { title = it },
                )
                EditField(
                    tag = ShioriTestTags.MANGA_EDIT_AUTHOR,
                    label = strings.editAuthorField,
                    value = author,
                    source = source.author,
                    onChange = { author = it },
                )
                EditField(
                    tag = ShioriTestTags.MANGA_EDIT_ARTIST,
                    label = strings.editArtistField,
                    value = artist,
                    source = source.artist,
                    onChange = { artist = it },
                )
                EditField(
                    tag = ShioriTestTags.MANGA_EDIT_COVER,
                    label = strings.editCoverField,
                    value = cover,
                    source = source.thumbnailUrl,
                    onChange = { cover = it },
                )
                EditField(
                    tag = ShioriTestTags.MANGA_EDIT_DESCRIPTION,
                    label = strings.editDescriptionField,
                    value = description,
                    source = source.description,
                    singleLine = false,
                    onChange = { description = it },
                )
                EditField(
                    tag = ShioriTestTags.MANGA_EDIT_GENRES,
                    label = strings.editGenresField,
                    value = genres,
                    source = source.genres.joinToString("，").takeIfBlank(fallback = strings.editSourceHintEmpty),
                    onChange = { genres = it },
                )

                // Status: upstream's spinner, rebuilt as a dropdown (M3 has no Spinner on desktop).
                Box {
                    OutlinedButton(
                        onClick = { statusExpanded = true },
                        modifier = Modifier.testTag(ShioriTestTags.MANGA_EDIT_STATUS),
                    ) {
                        Text("${strings.editStatusField}：${statusLabel(status)}")
                    }
                    DropdownMenu(expanded = statusExpanded, onDismissRequest = { statusExpanded = false }) {
                        MangaStatus.entries.forEach { option ->
                            DropdownMenuItem(
                                text = { Text(statusLabel(option)) },
                                onClick = {
                                    status = option
                                    statusExpanded = false
                                },
                            )
                        }
                    }
                }

                Text(
                    text = strings.editOverrideNote,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        dismissButton = {
            androidx.compose.foundation.layout.Row {
                TextButton(
                    onClick = ::resetToSource,
                    modifier = Modifier.testTag(ShioriTestTags.MANGA_EDIT_RESET),
                ) {
                    Text(strings.editResetSource)
                }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag(ShioriTestTags.MANGA_EDIT_CANCEL),
                ) {
                    Text(strings.editCancel)
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(edit()) },
                modifier = Modifier.testTag(ShioriTestTags.MANGA_EDIT_SAVE),
            ) {
                Text(strings.editSave)
            }
        },
    )
}

@Composable
private fun EditField(
    tag: String,
    label: String,
    value: String,
    source: String?,
    singleLine: Boolean = true,
    onChange: (String) -> Unit,
) {
    val strings = LocalShioriStrings.current
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = singleLine,
        minLines = if (singleLine) 1 else 2,
        supportingText = {
            Text(
                text = if (source.isNullOrBlank()) strings.editSourceHintEmpty else strings.editSourceHint(source),
                maxLines = if (singleLine) 1 else 2,
            )
        },
        modifier = Modifier
            .fillMaxWidth()
            .testTag(tag),
    )
}

private fun String.takeIfBlank(fallback: String): String? = takeIf { it.isNotBlank() } ?: fallback
