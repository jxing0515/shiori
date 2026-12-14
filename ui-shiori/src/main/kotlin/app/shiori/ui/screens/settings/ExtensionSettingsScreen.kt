package app.shiori.ui.screens.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import app.shiori.ui.ShioriTestTags
import app.shiori.ui.data.ExtensionManager
import app.shiori.ui.data.ExtensionPreferenceItem
import app.shiori.ui.data.ExtensionPreferenceKind
import app.shiori.ui.data.ExtensionSettingsUi
import app.shiori.ui.platform.LocalShioriStrings
import app.shiori.ui.platform.ShioriStrings
import kotlinx.coroutines.launch
import tachiyomi.presentation.core.components.material.padding

/**
 * 扩展设置 (T23): renders one extension's `PreferenceScreen` as plain Compose controls.
 *
 * The screen knows only the DTO seam ([ExtensionManager]): the host built the tree from
 * `androidx.preference` and reads/writes the extension's real `source_<id>` SharedPreferences.
 * Every change is written immediately and the returned snapshot replaces the tree, so dependent
 * items (visibility, summaries) update without leaving the screen. The extension itself picks the
 * value up on its next request — no host or app restart.
 */
@Composable
fun ExtensionSettingsScreen(
    manager: ExtensionManager,
    sourceId: String,
    sourceName: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalShioriStrings.current
    val scope = rememberCoroutineScope()
    var settings by remember(sourceId) { mutableStateOf<ExtensionSettingsUi?>(null) }
    var error by remember(sourceId) { mutableStateOf<String?>(null) }
    var busy by remember(sourceId) { mutableStateOf(false) }
    var message by remember(sourceId) { mutableStateOf<String?>(null) }
    var messageOk by remember(sourceId) { mutableStateOf(true) }
    var editing by remember(sourceId) { mutableStateOf<ExtensionPreferenceItem?>(null) }
    var editText by remember(sourceId) { mutableStateOf("") }

    suspend fun load() {
        try {
            settings = manager.preferences(sourceId)
            error = null
        } catch (t: Throwable) {
            error = t.message ?: t::class.simpleName ?: "unknown"
        }
    }

    LaunchedEffect(manager, sourceId) {
        settings = null
        load()
    }

    fun save(key: String, value: String?, values: List<String>?) {
        if (busy) return
        scope.launch {
            busy = true
            val outcome = runCatching { manager.setPreference(sourceId, key, value, values) }
            busy = false
            outcome.getOrNull()?.let { updated ->
                messageOk = updated.ok
                message = if (updated.ok) strings.extensionSettingsSaved else strings.extensionSettingsSaveFailed(updated.message)
                updated.screen?.let { settings = it }
            } ?: run {
                messageOk = false
                message = strings.extensionSettingsSaveFailed(
                    outcome.exceptionOrNull()?.message ?: "unknown",
                )
            }
        }
    }

    SettingsScaffold(
        title = sourceName.ifBlank { strings.extensionSettings },
        onBack = onBack,
        modifier = modifier,
        screenTag = ShioriTestTags.EXTENSION_SETTINGS_SCREEN,
    ) {
        message?.let { text ->
            Text(
                text = text,
                color = if (messageOk) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = MaterialTheme.padding.medium, vertical = MaterialTheme.padding.small)
                    .testTag(ShioriTestTags.EXTENSION_SETTINGS_RESULT),
            )
        }
        if (busy) {
            Text(
                text = strings.extensionSettingsLoading,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = MaterialTheme.padding.medium),
            )
        }

        val failure = error
        val current = settings
        when {
            failure != null -> SettingsNote(text = strings.loadFailed(failure))
            current == null -> SettingsNote(text = strings.extensionSettingsLoading)
            !current.supported || current.items.none { it.hasVisibleContent() } ->
                SettingsNote(text = current.readOnlyReason ?: strings.extensionSettingsEmpty)
            else -> Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(ShioriTestTags.EXTENSION_SETTINGS_LIST),
            ) {
                current.items.forEach { item ->
                    PreferenceItemBlock(
                        item = item,
                        depth = 0,
                        strings = strings,
                        interactive = !busy,
                        onBoolean = { key, value -> save(key, value.toString(), null) },
                        onList = { key, value -> save(key, value, null) },
                        onEdit = { toEdit ->
                            editing = toEdit
                            editText = toEdit.value ?: toEdit.defaultValue ?: ""
                        },
                        onMulti = { key, selected -> save(key, null, selected) },
                    )
                }
            }
        }

        current?.diagnostics?.takeIf { it.isNotEmpty() }?.let { diagnostics ->
            SettingsNote(text = strings.extensionSettingsDiagnostics(diagnostics.size))
            SettingsNote(text = diagnostics.joinToString("\n"))
        }
        SettingsNote(text = strings.extensionSettingsHint)
    }

    val item = editing
    if (item != null) {
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(item.title ?: item.key ?: strings.extensionSettings) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small)) {
                    item.summary?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    OutlinedTextField(
                        value = editText,
                        onValueChange = { editText = it },
                        singleLine = false,
                        label = { Text(strings.extensionSettingsTextHint) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag(ShioriTestTags.EXTENSION_SETTINGS_TEXT_FIELD),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    modifier = Modifier.testTag(ShioriTestTags.EXTENSION_SETTINGS_TEXT_SAVE),
                    onClick = {
                        val key = item.key
                        editing = null
                        if (key != null) {
                            save(key, editText, null)
                        }
                    },
                ) { Text(strings.extensionSettingsSave) }
            },
            dismissButton = {
                TextButton(
                    modifier = Modifier.testTag(ShioriTestTags.EXTENSION_SETTINGS_TEXT_CANCEL),
                    onClick = { editing = null },
                ) { Text(strings.extensionSettingsCancel) }
            },
        )
    }
}

@Composable
private fun PreferenceItemBlock(
    item: ExtensionPreferenceItem,
    depth: Int,
    strings: ShioriStrings,
    interactive: Boolean,
    onBoolean: (String, Boolean) -> Unit,
    onList: (String, String) -> Unit,
    onEdit: (ExtensionPreferenceItem) -> Unit,
    onMulti: (String, List<String>) -> Unit,
) {
    if (!item.visible) return
    val key = item.key
    when (item.kind) {
        ExtensionPreferenceKind.GROUP -> {
            item.title?.let { title ->
                if (depth == 0) {
                    SettingsSection(title = title)
                } else {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(
                            start = MaterialTheme.padding.medium,
                            top = MaterialTheme.padding.small,
                        ),
                    )
                }
            }
            item.children.forEach { child ->
                PreferenceItemBlock(
                    item = child,
                    depth = depth + 1,
                    strings = strings,
                    interactive = interactive,
                    onBoolean = onBoolean,
                    onList = onList,
                    onEdit = onEdit,
                    onMulti = onMulti,
                )
            }
            return
        }
        ExtensionPreferenceKind.BOOLEAN -> {
            if (key == null) return
            PreferenceRow(
                title = item.title ?: key,
                summary = item.summary,
                enabled = interactive && item.enabled,
                rowTag = ShioriTestTags.extensionPreferenceRow(key),
                trailing = {
                    Switch(
                        checked = item.value?.toBooleanStrictOrNull() ?: false,
                        onCheckedChange = { onBoolean(key, it) },
                        enabled = interactive && item.enabled,
                        modifier = Modifier.testTag(ShioriTestTags.extensionPreferenceToggle(key)),
                    )
                },
            )
        }
        ExtensionPreferenceKind.LIST -> {
            if (key == null) return
            var expanded by remember(key, item.value) { mutableStateOf(false) }
            val currentLabel = item.choices.firstOrNull { it.value == item.value }?.label ?: item.value
            PreferenceRow(
                title = item.title ?: key,
                summary = item.summary ?: currentLabel,
                enabled = interactive && item.enabled,
                rowTag = ShioriTestTags.extensionPreferenceRow(key),
                onClick = { if (interactive && item.enabled) expanded = !expanded },
            )
            if (expanded) {
                item.choices.forEach { choice ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag(ShioriTestTags.extensionPreferenceOption(key, choice.value))
                            .clickable(enabled = interactive && item.enabled) {
                                expanded = false
                                if (choice.value != item.value) onList(key, choice.value)
                            }
                            .padding(
                                start = MaterialTheme.padding.large,
                                end = MaterialTheme.padding.medium,
                                top = MaterialTheme.padding.extraSmall,
                                bottom = MaterialTheme.padding.extraSmall,
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
                    ) {
                        RadioButton(
                            selected = choice.value == item.value,
                            onClick = {
                                expanded = false
                                if (choice.value != item.value) onList(key, choice.value)
                            },
                            enabled = interactive && item.enabled,
                        )
                        Text(text = choice.label, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
        ExtensionPreferenceKind.TEXT -> {
            if (key == null) return
            PreferenceRow(
                title = item.title ?: key,
                summary = item.summary ?: item.value?.takeIf { it.isNotBlank() } ?: item.defaultValue,
                enabled = interactive && item.enabled,
                rowTag = ShioriTestTags.extensionPreferenceRow(key),
                trailing = {
                    TextButton(
                        onClick = { onEdit(item) },
                        enabled = interactive && item.enabled,
                        modifier = Modifier.testTag(ShioriTestTags.extensionPreferenceEdit(key)),
                    ) { Text(strings.extensionSettingsEdit) }
                },
            )
        }
        ExtensionPreferenceKind.MULTI_SELECT -> {
            if (key == null) return
            var expanded by remember(key, item.values) { mutableStateOf(false) }
            PreferenceRow(
                title = item.title ?: key,
                summary = item.summary ?: item.values
                    .mapNotNull { value -> item.choices.firstOrNull { it.value == value }?.label ?: value }
                    .joinToString(", "),
                enabled = interactive && item.enabled,
                rowTag = ShioriTestTags.extensionPreferenceRow(key),
                onClick = { if (interactive && item.enabled) expanded = !expanded },
            )
            if (expanded) {
                item.choices.forEach { choice ->
                    val checked = choice.value in item.values
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag(ShioriTestTags.extensionPreferenceMultiOption(key, choice.value))
                            .clickable(enabled = interactive && item.enabled) {
                                val next = if (checked) {
                                    item.values - choice.value
                                } else {
                                    item.values + choice.value
                                }
                                onMulti(key, next)
                            }
                            .padding(
                                start = MaterialTheme.padding.large,
                                end = MaterialTheme.padding.medium,
                                top = MaterialTheme.padding.extraSmall,
                                bottom = MaterialTheme.padding.extraSmall,
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
                    ) {
                        Checkbox(
                            checked = checked,
                            onCheckedChange = {
                                val next = if (checked) {
                                    item.values - choice.value
                                } else {
                                    item.values + choice.value
                                }
                                onMulti(key, next)
                            },
                            enabled = interactive && item.enabled,
                        )
                        Text(text = choice.label, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
        ExtensionPreferenceKind.UNKNOWN -> Unit
    }
}

@Composable
private fun PreferenceRow(
    title: String,
    summary: String?,
    enabled: Boolean,
    rowTag: String,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(rowTag)
            .then(if (onClick != null) Modifier.clickable(enabled = enabled, onClick = onClick) else Modifier)
            .padding(horizontal = MaterialTheme.padding.medium, vertical = MaterialTheme.padding.small),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            if (summary != null) {
                Text(
                    text = summary,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        trailing?.invoke()
    }
}

private fun ExtensionPreferenceItem.hasVisibleContent(): Boolean = when (kind) {
    ExtensionPreferenceKind.GROUP,
    ExtensionPreferenceKind.UNKNOWN,
    -> children.any { it.visible && it.hasVisibleContent() }
    else -> true
}
