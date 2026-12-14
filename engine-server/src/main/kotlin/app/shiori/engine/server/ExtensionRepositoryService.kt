package app.shiori.engine.server

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.nio.file.Path

/**
 * One repository request outcome. [snapshot] is null when the store failed or was skipped; the
 * [stored] row is always present so the UI can render the row (and its error) without a second
 * lookup.
 */
internal data class RepositoryFetch(
    val stored: StoredRepository,
    val snapshot: RepositorySnapshot? = null,
    val errorCode: String? = null,
    val error: String? = null,
    val skipped: Boolean = false,
)

/**
 * T87: repository management on top of [ExtensionRepository] + [ExtensionRepositoryStore].
 *
 * The split keeps the routing layer thin and makes the behavior the UI promises testable without
 * HTTP: add resolves and stores metadata, a refresh re-resolves each saved `sourceUrl` (so a moved
 * catalogue keeps working), a changed signing key is reported instead of silently accepted, and a
 * failing store never hides the others' extensions.
 */
internal class ExtensionRepositoryService(
    private val store: ExtensionRepositoryStore,
    private val cacheDir: Path,
) {
    private val client = ExtensionRepository(cacheDir)

    fun list(): List<StoredRepository> = store.list().sortedBy { it.name.lowercase() }

    fun add(rawUrl: String): StoredRepository {
        val url = rawUrl.trim()
        if (url.isBlank()) {
            throw HttpError(400, "missing_parameter", "缺少 url（仓库索引地址，例如 …/index.min.json 或 …/index.pb）")
        }
        val snapshot = client.fetch(url)
        val clone = store.list().firstOrNull {
            sameUrl(it.indexUrl, snapshot.indexUrl) || sameUrl(it.sourceUrl, url)
        }
        if (clone != null) {
            throw HttpError(
                409,
                "repository_exists",
                "这个仓库已经添加过：${clone.name.ifBlank { clone.indexUrl }}（${clone.indexUrl}）",
            )
        }
        return store.upsert(
            StoredRepository(
                indexUrl = snapshot.indexUrl,
                sourceUrl = url,
                name = snapshot.name,
                badgeLabel = snapshot.badgeLabel,
                signingKey = snapshot.signingKey,
                contactWebsite = snapshot.contactWebsite,
                contactDiscord = snapshot.contactDiscord,
                isLegacy = snapshot.isLegacy,
                enabled = true,
                extensionCount = snapshot.extensions.size,
            ),
        )
    }

    fun setEnabled(url: String, enabled: Boolean): StoredRepository =
        store.setEnabled(url, enabled)
            ?: throw HttpError(404, "repository_not_found", "没有这个仓库：$url")

    fun remove(url: String): StoredRepository =
        store.remove(url) ?: throw HttpError(404, "repository_not_found", "没有这个仓库：$url")

    /** `GET /api/extensions/repository?url=` — read one index without saving it (T76 behavior). */
    fun oneOff(url: String?, installed: Map<String, String>): RepositoryFetch {
        val requested = url?.trim()?.takeIf { it.isNotBlank() } ?: ExtensionRepository.DEFAULT_INDEX_URL
        val snapshot = client.fetch(requested)
        val stored = StoredRepository(
            indexUrl = snapshot.indexUrl,
            sourceUrl = requested,
            name = snapshot.name,
            badgeLabel = snapshot.badgeLabel,
            signingKey = snapshot.signingKey,
            contactWebsite = snapshot.contactWebsite,
            contactDiscord = snapshot.contactDiscord,
            isLegacy = snapshot.isLegacy,
            extensionCount = snapshot.extensions.size,
        )
        return RepositoryFetch(stored = stored, snapshot = withInstalled(snapshot, installed))
    }

    /**
     * Every saved repository. Enabled ones are fetched in parallel (one slow store must not delay
     * the rest); disabled ones are returned as [RepositoryFetch.skipped] without touching the
     * network, so the list still shows them.
     */
    suspend fun aggregate(installed: Map<String, String>): List<RepositoryFetch> {
        val rows = list()
        val enabled = rows.filter { it.enabled }
        val results: Map<String, Result<RepositorySnapshot>> = coroutineScope {
            enabled
                .map { stored ->
                    async(Dispatchers.IO) {
                        stored.indexUrl to runCatching { client.fetch(refreshUrl(stored)) }
                    }
                }
                .awaitAll()
                .toMap()
        }
        return rows.map { stored ->
            if (!stored.enabled) {
                RepositoryFetch(stored = stored, skipped = true)
            } else {
                val result = results[stored.indexUrl]
                when {
                    result == null -> RepositoryFetch(stored, errorCode = "repository_skipped", error = "没有发起读取")
                    result.isSuccess -> refreshOutcome(stored, result.getOrThrow(), installed)
                    else -> failure(stored, result.exceptionOrNull() ?: IllegalStateException("读取失败"))
                }
            }
        }
    }

    private fun refreshOutcome(
        stored: StoredRepository,
        snapshot: RepositorySnapshot,
        installed: Map<String, String>,
    ): RepositoryFetch {
        // A repository is identified by its signing key (upstream `canBeRefreshedTo`). A store that
        // now serves another key is a different store: report it, keep the saved row untouched.
        if (stored.signingKey.isNotBlank() && snapshot.signingKey.isNotBlank() &&
            !stored.signingKey.equals(snapshot.signingKey, ignoreCase = true)
        ) {
            return RepositoryFetch(
                stored = stored,
                errorCode = "repository_changed",
                error = "仓库签名已变化（保存的 ${stored.signingKey.take(12)}… 与服务器 ${snapshot.signingKey.take(12)}… 不一致）；" +
                    "如果这是有意更换维护者，请删除后重新添加。",
            )
        }
        val updated = store.upsert(
            stored.copy(
                name = snapshot.name.ifBlank { stored.name },
                badgeLabel = snapshot.badgeLabel,
                signingKey = snapshot.signingKey.ifBlank { stored.signingKey },
                contactWebsite = snapshot.contactWebsite,
                contactDiscord = snapshot.contactDiscord,
                isLegacy = snapshot.isLegacy,
                extensionCount = snapshot.extensions.size,
            ),
        )
        return RepositoryFetch(stored = updated, snapshot = withInstalled(snapshot, installed))
    }

    private fun failure(stored: StoredRepository, cause: Throwable): RepositoryFetch = when (cause) {
        is HttpError -> RepositoryFetch(stored = stored, errorCode = cause.code, error = cause.message)
        else -> RepositoryFetch(
            stored = stored,
            errorCode = "repository_error",
            error = cause.message ?: cause::class.java.simpleName,
        )
    }

    private fun refreshUrl(stored: StoredRepository): String =
        stored.sourceUrl.ifBlank { stored.indexUrl }

    private fun withInstalled(
        snapshot: RepositorySnapshot,
        installed: Map<String, String>,
    ): RepositorySnapshot = snapshot.copy(
        extensions = snapshot.extensions.map { entry ->
            entry.copy(installedVersion = installed[entry.packageName.lowercase()])
        },
    )

    private fun sameUrl(a: String, b: String): Boolean =
        a.isNotBlank() && b.isNotBlank() && a.trim().trimEnd('/').equals(b.trim().trimEnd('/'), ignoreCase = true)
}
