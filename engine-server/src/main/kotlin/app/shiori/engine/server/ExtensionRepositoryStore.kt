package app.shiori.engine.server

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * T87: one repository the user added. Mirrors upstream's `extension_store` row plus the two fields
 * Shiori needs and upstream does not keep separately:
 *
 *  - [sourceUrl] is the URL the user pasted (`index.min.json`, `repo.json`, `index.pb`, …). A
 *    refresh re-resolves it, so a repository that moves its catalogue to a new `index.pb` (as
 *    Keiyoushi did) keeps working instead of being pinned to the URL of the day;
 *  - [enabled] replaces upstream's separate `disabled_repos` preference set — one list, no way for
 *    the two to disagree.
 *
 * [indexUrl] is the canonical URL that served the catalogue last time; it is the dedupe key, so
 * adding `index.min.json` and `repo.json` of the same store cannot create two entries.
 */
@Serializable
internal data class StoredRepository(
    val indexUrl: String,
    val sourceUrl: String = "",
    val name: String = "",
    val badgeLabel: String = "",
    val signingKey: String = "",
    val contactWebsite: String = "",
    val contactDiscord: String? = null,
    val isLegacy: Boolean = false,
    val enabled: Boolean = true,
    val addedAt: Long = 0L,
    /** Last catalogue size seen while refreshing; 0 = never refreshed in this profile. */
    val extensionCount: Int = 0,
)

@Serializable
private data class RepositoryFile(
    val version: Int = 1,
    val repositories: List<StoredRepository> = emptyList(),
)

/**
 * Persists the repository list as one small JSON file under `<data>/config/`, next to
 * `preferences.json` (ADR-0001 D4). Writes are atomic (temp file + `ATOMIC_MOVE`) so a crash cannot
 * truncate the list; a corrupt file loads as "no repositories" instead of preventing the app from
 * starting, and the next mutation rewrites it.
 */
internal class ExtensionRepositoryStore(private val file: Path) {
    private val json = Json {
        prettyPrint = true
        encodeDefaults = true
        ignoreUnknownKeys = true
    }
    private val lock = Any()

    fun list(): List<StoredRepository> = synchronized(lock) { load() }

    fun find(url: String): StoredRepository? {
        val key = normalizeKey(url)
        return list().firstOrNull { normalizeKey(it.indexUrl) == key || normalizeKey(it.sourceUrl) == key }
    }

    /** Inserts or replaces by canonical [StoredRepository.indexUrl]. Returns the stored row. */
    fun upsert(repository: StoredRepository): StoredRepository = synchronized(lock) {
        val rows = load().toMutableList()
        val key = normalizeKey(repository.indexUrl)
        val existing = rows.indexOfFirst { normalizeKey(it.indexUrl) == key }
        val stored = if (existing >= 0) {
            val previous = rows[existing]
            repository.copy(
                addedAt = if (previous.addedAt > 0) previous.addedAt else repository.addedAt,
                sourceUrl = repository.sourceUrl.ifBlank { previous.sourceUrl },
                enabled = repository.enabled && previous.enabled,
            ).also { rows[existing] = it }
        } else {
            repository.copy(addedAt = repository.addedAt.takeIf { it > 0 } ?: System.currentTimeMillis())
                .also { rows += it }
        }
        save(rows)
        stored
    }

    fun remove(url: String): StoredRepository? = synchronized(lock) {
        val rows = load().toMutableList()
        val key = normalizeKey(url)
        val index = rows.indexOfFirst { normalizeKey(it.indexUrl) == key || normalizeKey(it.sourceUrl) == key }
        if (index < 0) return null
        val removed = rows.removeAt(index)
        save(rows)
        removed
    }

    fun setEnabled(url: String, enabled: Boolean): StoredRepository? = synchronized(lock) {
        val rows = load().toMutableList()
        val key = normalizeKey(url)
        val index = rows.indexOfFirst { normalizeKey(it.indexUrl) == key || normalizeKey(it.sourceUrl) == key }
        if (index < 0) return null
        val updated = rows[index].copy(enabled = enabled)
        rows[index] = updated
        save(rows)
        updated
    }

    private fun load(): List<StoredRepository> {
        if (!Files.isRegularFile(file)) return emptyList()
        return runCatching {
            val text = String(Files.readAllBytes(file), UTF_8)
            if (text.isBlank()) emptyList() else json.decodeFromString(RepositoryFile.serializer(), text).repositories
        }.getOrElse { cause ->
            System.err.println("shiori-engine: 扩展仓库列表无法解析（${cause.message ?: "未知错误"}），按空列表处理：$file")
            emptyList()
        }
    }

    private fun save(rows: List<StoredRepository>) {
        val parent = file.toAbsolutePath().parent
        Files.createDirectories(parent)
        val temp = Files.createTempFile(parent, "extension-repositories-", ".json.tmp")
        try {
            Files.write(temp, json.encodeToString(RepositoryFile(repositories = rows)).toByteArray(UTF_8))
            runCatching {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            }.getOrElse {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            runCatching { Files.deleteIfExists(temp) }
        }
    }

    /** Trim + drop a trailing slash; compare case-insensitively (URLs are case-insensitive here). */
    private fun normalizeKey(url: String): String = url.trim().trimEnd('/').lowercase()
}
