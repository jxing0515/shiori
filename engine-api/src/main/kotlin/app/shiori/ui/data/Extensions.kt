package app.shiori.ui.data

/**
 * UI-side extension management seam (T22).
 *
 * The UI never reads or writes extension files and never loads extension bytecode: it asks the
 * out-of-process host to install/uninstall and to list what is installed. `:desktop` implements
 * this over `SourceHostApi`; previews/tests use [Unavailable] or their own fake.
 *
 * The `code` strings mirror the host's `ExtensionInstallCode`/`ExtensionUninstallCode` names
 * verbatim, so the UI can explain *why* an install failed (corrupt file / missing manifest /
 * dex conversion / class load / version conflict) without depending on `:source-host-api`.
 */
data class InstalledExtensionUi(
    val packageName: String,
    val versionName: String,
    val fileName: String,
    val displayName: String?,
    val lang: String?,
    val sourceNames: List<String>,
    /** T22: stable host source ids (T23 uses the first one for the settings screen). */
    val sourceIds: List<String> = emptyList(),
    /** T23: the extension exposes a settings screen (at least one configurable source). */
    val isConfigurable: Boolean = false,
    /** T29: `file:` URI of the extension icon extracted by the host (null -> text tile). */
    val iconUrl: String? = null,
    val loaded: Boolean,
    val loadError: String?,
)

data class ExtensionInstallUiResult(
    val ok: Boolean,
    val code: String,
    val message: String,
    val packageName: String? = null,
    val versionName: String? = null,
    val previousVersionName: String? = null,
    val addedSources: List<String> = emptyList(),
)

data class ExtensionUninstallUiResult(
    val ok: Boolean,
    val code: String,
    val message: String,
    val packageName: String = "",
    val removedSources: List<String> = emptyList(),
)

// --- T23: extension-specific settings ---------------------------------------------------

enum class ExtensionPreferenceKind {
    BOOLEAN,
    LIST,
    TEXT,
    MULTI_SELECT,
    GROUP,
    UNKNOWN,
}

data class ExtensionPreferenceChoice(val value: String, val label: String)

data class ExtensionPreferenceItem(
    val key: String?,
    val kind: ExtensionPreferenceKind,
    val title: String?,
    val summary: String?,
    val enabled: Boolean,
    val visible: Boolean,
    val defaultValue: String?,
    val defaultValues: List<String>,
    val value: String?,
    val values: List<String>,
    val choices: List<ExtensionPreferenceChoice>,
    val children: List<ExtensionPreferenceItem>,
)

data class ExtensionSettingsUi(
    val sourceId: String,
    val sourceName: String,
    val supported: Boolean,
    val items: List<ExtensionPreferenceItem> = emptyList(),
    val diagnostics: List<String> = emptyList(),
    val readOnlyReason: String? = null,
)

data class ExtensionSettingsUpdateUi(
    val ok: Boolean,
    val code: String,
    val message: String,
    val screen: ExtensionSettingsUi? = null,
)

interface ExtensionManager {
    /** Extension directory the host reads/writes (empty when unavailable). */
    val directory: String

    suspend fun installed(): List<InstalledExtensionUi>

    /** [filePath] is an absolute path picked by the user; the host reads it and writes its own copy. */
    suspend fun install(filePath: String): ExtensionInstallUiResult

    suspend fun uninstall(packageName: String): ExtensionUninstallUiResult

    /** T23: the extension's settings screen (empty + supported=false when it has none). */
    suspend fun preferences(sourceId: String): ExtensionSettingsUi = ExtensionSettingsUi(
        sourceId = sourceId,
        sourceName = "",
        supported = false,
        readOnlyReason = "扩展设置不可用",
    )

    /**
     * Writes one setting. [value] for BOOLEAN/LIST/TEXT, [values] for MULTI_SELECT. The returned
     * screen is the refreshed snapshot, so dependent items re-render immediately.
     */
    suspend fun setPreference(
        sourceId: String,
        key: String,
        value: String?,
        values: List<String>? = null,
    ): ExtensionSettingsUpdateUi = ExtensionSettingsUpdateUi(
        ok = false,
        code = "UNSUPPORTED",
        message = "扩展设置不可用",
    )

    companion object {
        /** Used by previews/tests and by builds where the host seam is not wired. */
        val Unavailable: ExtensionManager = object : ExtensionManager {
            override val directory: String = ""

            override suspend fun installed(): List<InstalledExtensionUi> = emptyList()

            override suspend fun install(filePath: String): ExtensionInstallUiResult =
                ExtensionInstallUiResult(
                    ok = false,
                    code = "UNSUPPORTED",
                    message = "扩展安装不可用：宿主未接线",
                )

            override suspend fun uninstall(packageName: String): ExtensionUninstallUiResult =
                ExtensionUninstallUiResult(
                    ok = false,
                    code = "UNSUPPORTED",
                    message = "扩展卸载不可用：宿主未接线",
                    packageName = packageName,
                )

            override suspend fun preferences(sourceId: String): ExtensionSettingsUi =
                ExtensionSettingsUi(
                    sourceId = sourceId,
                    sourceName = "",
                    supported = false,
                    readOnlyReason = "扩展设置不可用：宿主未接线",
                )

            override suspend fun setPreference(
                sourceId: String,
                key: String,
                value: String?,
                values: List<String>?,
            ): ExtensionSettingsUpdateUi = ExtensionSettingsUpdateUi(
                ok = false,
                code = "UNSUPPORTED",
                message = "扩展设置不可用：宿主未接线",
            )
        }
    }
}


