package app.shiori.sourcehost.api

/**
 * One extension package installed in the extension directory (T22).
 *
 * An extension package is one jar file. A package may expose several catalogue sources; the
 * host lists them in [sourceIds]/[sourceNames] so the UI can explain what an uninstall removes.
 *
 * [packageName] is the Android package (`eu.kanade.tachiyomi.extension.zh.picacomic`); [fileName]
 * is the jar in the extension directory. [versionCode] is `0` for jars that only carry a version
 * name.
 */
data class InstalledExtensionDto(
    val packageName: String,
    val versionName: String,
    val versionCode: Long,
    val fileName: String,
    val path: String,
    /** Language segment of the package (`zh`), when the package follows the Tachiyomi layout. */
    val lang: String?,
    /** Human name (manifest label, e.g. `Tachiyomi: Picacomic`), when known. */
    val displayName: String?,
    val sourceIds: List<String>,
    val sourceNames: List<String>,
    /** T23: at least one source implements `ConfigurableSource` (it has a settings screen). */
    val isConfigurable: Boolean = false,
    /** T29: extension icon as a `file:` URI extracted by the host (null when unavailable). */
    val iconUrl: String? = null,
    /** False when the jar is present but its sources could not be loaded/instantiated. */
    val loaded: Boolean,
    /** Why [loaded] is false; null when the extension is fine. */
    val loadError: String? = null,
)

/**
 * Distinguishable install outcomes (T22 acceptance: a failure must say *what* failed, never a
 * generic "install failed").
 *
 * Every value maps to a user-facing action:
 *  - [INSTALLED] / [UPGRADED] — new file is active, source list was reloaded in place;
 *  - [ALREADY_INSTALLED] — same version already on disk, nothing was written;
 *  - [DOWNGRADE_REJECTED] / [VERSION_CONFLICT] — a newer/equal version is installed;
 *  - [FILE_CORRUPT] / [UNSUPPORTED_FORMAT] — the picked file is not a readable APK/JAR;
 *  - [MANIFEST_MISSING] / [MANIFEST_INVALID] — no usable extension metadata;
 *  - [DEX_CONVERSION_FAILED] / [DEX_TOOLS_MISSING] — APK to JVM jar conversion failed;
 *  - [CLASS_LOAD_FAILED] — jar converted/found but no catalogue source can be instantiated
 *    (obfuscated or ABI-incompatible extension);
 *  - [IO_ERROR] / [INTERNAL_ERROR] — host-side failure; nothing half-written is left behind.
 */
enum class ExtensionInstallCode {
    INSTALLED,
    UPGRADED,
    ALREADY_INSTALLED,
    DOWNGRADE_REJECTED,
    VERSION_CONFLICT,
    FILE_CORRUPT,
    UNSUPPORTED_FORMAT,
    MANIFEST_MISSING,
    MANIFEST_INVALID,
    DEX_CONVERSION_FAILED,
    DEX_TOOLS_MISSING,
    CLASS_LOAD_FAILED,
    IO_ERROR,
    INTERNAL_ERROR,
}

/**
 * Result of installing one `.apk`/`.jar` file.
 *
 * [ok] is true only for [ExtensionInstallCode.INSTALLED] and
 * [ExtensionInstallCode.UPGRADED]. [addedSources] lists the source names that this host process
 * exposes after the hot reload (so "the UI saw the new source" is evidenced by data, not hope).
 */
data class ExtensionInstallResultDto(
    val ok: Boolean,
    val code: ExtensionInstallCode,
    val message: String,
    val packageName: String? = null,
    val versionName: String? = null,
    val versionCode: Long = 0,
    val fileName: String? = null,
    val previousVersionName: String? = null,
    val addedSources: List<String> = emptyList(),
    /** Non-fatal problems (e.g. an old version file could not be deleted). */
    val warnings: List<String> = emptyList(),
)

enum class ExtensionUninstallCode {
    UNINSTALLED,
    NOT_FOUND,
    IO_ERROR,
    INTERNAL_ERROR,
}

/** Result of removing one extension package by its Android package name. */
data class ExtensionUninstallResultDto(
    val ok: Boolean,
    val code: ExtensionUninstallCode,
    val message: String,
    val packageName: String,
    val removedFiles: List<String> = emptyList(),
    /** Source names that existed before the uninstall and are gone afterwards. */
    val removedSources: List<String> = emptyList(),
)


