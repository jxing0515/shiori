package app.shiori.engine.server

import kotlinx.serialization.Serializable

/** T76: one entry of an extension repository index (Keiyoushi `index.min.json` shape). */
@Serializable
internal data class WireRepositoryExtension(
    val name: String,
    val packageName: String,
    val versionName: String,
    val versionCode: Long,
    val lang: String,
    val apkUrl: String,
    /** Installed version of the same package, null when not installed. */
    val installedVersion: String? = null,
)

/**
 * Result of `GET /api/extensions/repository?url=`.
 *
 * [url] is the canonical URL that actually served the catalogue (after `index.min.json` →
 * `repo.json` → `index_v2` resolution); [requestedUrl] is what the caller passed. [format] is
 * `json`, `protobuf` or `legacy-json`, so a stub legacy index is distinguishable from a real list.
 */
@Serializable
internal data class WireRepositoryResponse(
    val url: String,
    val requestedUrl: String = "",
    val repositoryName: String,
    val format: String = "",
    val total: Int,
    val extensions: List<WireRepositoryExtension>,
)

/** Body of `POST /api/extensions/repository/install`. */
@Serializable
internal data class WireRepositoryInstallRequest(val url: String = "")

/** T87: one saved repository (`GET /api/extensions/repositories`). */
@Serializable
internal data class WireRepositoryStore(
    /** Canonical index URL; the identity of the store. */
    val indexUrl: String,
    /** URL the user pasted; a refresh re-resolves it. */
    val sourceUrl: String = "",
    val name: String = "",
    val badgeLabel: String = "",
    val signingKey: String = "",
    val contactWebsite: String = "",
    val contactDiscord: String? = null,
    val isLegacy: Boolean = false,
    val enabled: Boolean = true,
    val addedAt: Long = 0,
    /** Catalogue size seen on the last successful refresh (0 = not refreshed yet). */
    val extensionCount: Int = 0,
)

@Serializable
internal data class WireRepositoriesResponse(
    val total: Int,
    val repositories: List<WireRepositoryStore>,
)

/** Body of `POST /api/extensions/repositories`. */
@Serializable
internal data class WireRepositoryAddRequest(val url: String = "")

/** Body of `PUT /api/extensions/repositories` (enable/disable a saved store). */
@Serializable
internal data class WireRepositoryToggleRequest(
    val url: String = "",
    val enabled: Boolean = true,
)

/** Result of an add/enable/delete; [total] is the repository count after the write. */
@Serializable
internal data class WireRepositoryMutationResponse(
    val ok: Boolean = true,
    val message: String = "",
    val repository: WireRepositoryStore? = null,
    val total: Int = 0,
)

/**
 * One store of `GET /api/extensions/repositories/extensions` — the aggregated catalogue.
 *
 * A failing store reports [ok]=false with its [errorCode]/[error] and an empty list; it never
 * removes the other stores' entries. [skipped] marks a disabled store (no network request made).
 */
@Serializable
internal data class WireRepositoryStoreExtensions(
    val indexUrl: String,
    val sourceUrl: String = "",
    val name: String = "",
    val badgeLabel: String = "",
    val signingKey: String = "",
    val enabled: Boolean = true,
    val skipped: Boolean = false,
    val ok: Boolean = true,
    val format: String? = null,
    val errorCode: String? = null,
    val error: String? = null,
    val extensions: List<WireRepositoryExtension> = emptyList(),
)

@Serializable
internal data class WireRepositoriesExtensionsResponse(
    /** Extensions in this response, across the stores that answered. */
    val total: Int,
    /** Stores that were asked (enabled); disabled ones are still listed below. */
    val storeCount: Int,
    /** Stores that failed: `failures > 0` means the list is partial, not empty. */
    val failures: Int,
    val stores: List<WireRepositoryStoreExtensions>,
)
