package app.shiori.desktop.source

import app.shiori.sourcehost.api.ExtensionInstallResultDto
import app.shiori.sourcehost.api.ExtensionPreferenceDto
import app.shiori.sourcehost.api.ExtensionPreferenceScreenDto
import app.shiori.sourcehost.api.ExtensionPreferenceUpdateDto
import app.shiori.sourcehost.api.ExtensionUninstallResultDto
import app.shiori.sourcehost.api.InstalledExtensionDto
import app.shiori.sourcehost.api.SourceHostApi
import app.shiori.ui.data.ExtensionInstallUiResult
import app.shiori.ui.data.ExtensionManager
import app.shiori.ui.data.ExtensionPreferenceChoice
import app.shiori.ui.data.ExtensionPreferenceItem
import app.shiori.ui.data.ExtensionPreferenceKind
import app.shiori.ui.data.ExtensionSettingsUi
import app.shiori.ui.data.ExtensionSettingsUpdateUi
import app.shiori.ui.data.ExtensionUninstallUiResult
import app.shiori.ui.data.InstalledExtensionUi

/**
 * `ExtensionManager` over the out-of-process host (T22 install/uninstall, T23 settings).
 *
 * The UI process sends only a file path / source id / preference key and receives DTOs: parsing,
 * dex2jar conversion, atomic write, verification, the hot reload and the extension's
 * `PreferenceScreen` all live in the host JVM. No extension or `androidx.preference` type ever
 * reaches this process (ADR-0001 D5 / ADR-0005).
 */
class RemoteExtensionManager(
    private val host: SourceHostApi,
    override val directory: String,
) : ExtensionManager {

    override suspend fun installed(): List<InstalledExtensionUi> =
        host.installedExtensions().map { it.toUi() }

    override suspend fun install(filePath: String): ExtensionInstallUiResult =
        host.installExtension(filePath).toUi()

    override suspend fun uninstall(packageName: String): ExtensionUninstallUiResult =
        host.uninstallExtension(packageName).toUi()

    override suspend fun preferences(sourceId: String): ExtensionSettingsUi =
        host.extensionPreferences(sourceId).toUi()

    override suspend fun setPreference(
        sourceId: String,
        key: String,
        value: String?,
        values: List<String>?,
    ): ExtensionSettingsUpdateUi = host.setExtensionPreference(sourceId, key, value, values).toUi()

    private fun InstalledExtensionDto.toUi(): InstalledExtensionUi = InstalledExtensionUi(
        packageName = packageName,
        versionName = versionName,
        fileName = fileName,
        displayName = displayName,
        lang = lang,
        sourceNames = sourceNames,
        sourceIds = sourceIds,
        isConfigurable = isConfigurable,
        iconUrl = iconUrl,
        loaded = loaded,
        loadError = loadError,
    )

    private fun ExtensionInstallResultDto.toUi(): ExtensionInstallUiResult = ExtensionInstallUiResult(
        ok = ok,
        code = code.name,
        message = message,
        packageName = packageName,
        versionName = versionName,
        previousVersionName = previousVersionName,
        addedSources = addedSources,
    )

    private fun ExtensionUninstallResultDto.toUi(): ExtensionUninstallUiResult = ExtensionUninstallUiResult(
        ok = ok,
        code = code.name,
        message = message,
        packageName = packageName,
        removedSources = removedSources,
    )

    private fun ExtensionPreferenceScreenDto.toUi(): ExtensionSettingsUi = ExtensionSettingsUi(
        sourceId = sourceId,
        sourceName = sourceName,
        supported = supported,
        items = preferences.map { it.toUi() },
        diagnostics = diagnostics,
        readOnlyReason = readOnlyReason,
    )

    private fun ExtensionPreferenceUpdateDto.toUi(): ExtensionSettingsUpdateUi = ExtensionSettingsUpdateUi(
        ok = ok,
        code = code.name,
        message = message,
        screen = screen?.toUi(),
    )

    private fun ExtensionPreferenceDto.toUi(): ExtensionPreferenceItem = ExtensionPreferenceItem(
        key = key,
        kind = when (type) {
            app.shiori.sourcehost.api.ExtensionPreferenceType.BOOLEAN -> ExtensionPreferenceKind.BOOLEAN
            app.shiori.sourcehost.api.ExtensionPreferenceType.LIST -> ExtensionPreferenceKind.LIST
            app.shiori.sourcehost.api.ExtensionPreferenceType.TEXT -> ExtensionPreferenceKind.TEXT
            app.shiori.sourcehost.api.ExtensionPreferenceType.MULTI_SELECT -> ExtensionPreferenceKind.MULTI_SELECT
            app.shiori.sourcehost.api.ExtensionPreferenceType.GROUP -> ExtensionPreferenceKind.GROUP
            app.shiori.sourcehost.api.ExtensionPreferenceType.UNKNOWN -> ExtensionPreferenceKind.UNKNOWN
        },
        title = title,
        summary = summary,
        enabled = enabled,
        visible = visible,
        defaultValue = defaultValue,
        defaultValues = defaultValues,
        value = value,
        values = values,
        choices = entries.map { ExtensionPreferenceChoice(value = it.value, label = it.label) },
        children = children.map { it.toUi() },
    )
}


