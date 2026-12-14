package tachiyomi.data.manga

import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import tachiyomi.domain.manga.model.CustomMangaInfo
import tachiyomi.domain.manga.repository.CustomMangaRepository
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Desktop adaptation: upstream took an Android `Context` and wrote
 * `context.getExternalFilesDir(null)/edits.json`. The JVM port takes the app's data
 * directory instead (ADR-0001 D4: "Context -> explicit parameter"). Same JSON shape,
 * same repository interface.
 *
 * T25 additions: [snapshot] / [replaceAll] / [addMissing] let the backup engine read and rewrite
 * the whole override set, and the file is now written atomically (`.tmp` + `ATOMIC_MOVE`) so an
 * interrupted restore cannot truncate it.
 */
class CustomMangaRepositoryImpl(
    filesDir: File,
) : CustomMangaRepository {
    private val editJson = File(filesDir, "edits.json")

    private val lock = Any()

    private val customMangaMap = fetchCustomData()

    override fun get(mangaId: Long): CustomMangaInfo? = synchronized(lock) { customMangaMap[mangaId] }

    private fun fetchCustomData(): MutableMap<Long, CustomMangaInfo> {
        if (!editJson.exists() || !editJson.isFile) return mutableMapOf()

        val json = try {
            Json.decodeFromString<MangaList>(
                editJson.bufferedReader().use { it.readText() },
            )
        } catch (e: Exception) {
            null
        } ?: return mutableMapOf()

        val mangasJson = json.mangas ?: return mutableMapOf()
        return mangasJson
            .mapNotNull { mangaJson ->
                val id = mangaJson.id ?: return@mapNotNull null
                id to mangaJson.toManga()
            }
            .toMap()
            .toMutableMap()
    }

    override fun set(mangaInfo: CustomMangaInfo) {
        synchronized(lock) {
            if (
                mangaInfo.title == null &&
                mangaInfo.author == null &&
                mangaInfo.artist == null &&
                mangaInfo.thumbnailUrl == null &&
                mangaInfo.description == null &&
                mangaInfo.genre == null &&
                mangaInfo.status == null
            ) {
                customMangaMap.remove(mangaInfo.id)
            } else {
                customMangaMap[mangaInfo.id] = mangaInfo
            }
            saveCustomInfoLocked()
        }
    }

    /** All user edits keyed by the manga row id they belong to (T25 backup export). */
    fun snapshot(): Map<Long, CustomMangaInfo> = synchronized(lock) { customMangaMap.toMap() }

    /** Replaces the whole override set (T25 overwrite import) and rewrites `edits.json` atomically. */
    fun replaceAll(entries: Map<Long, CustomMangaInfo>) {
        synchronized(lock) {
            customMangaMap.clear()
            customMangaMap.putAll(entries)
            saveCustomInfoLocked()
        }
    }

    /**
     * Adds entries whose manga has no override yet, leaving existing overrides untouched
     * (T25 merge import). Writes only when something was actually added.
     */
    fun addMissing(entries: Map<Long, CustomMangaInfo>) {
        synchronized(lock) {
            var changed = false
            entries.forEach { (id, info) ->
                if (id !in customMangaMap) {
                    customMangaMap[id] = info
                    changed = true
                }
            }
            if (changed) saveCustomInfoLocked()
        }
    }

    /** T25: whether `edits.json` exists (used to restore a pristine pre-import state). */
    fun editsFileExists(): Boolean = editJson.isFile

    /**
     * T25: restores an in-memory snapshot after a failed import, deleting `edits.json` again when
     * it did not exist before the import started.
     */
    fun restoreSnapshot(entries: Map<Long, CustomMangaInfo>, fileExisted: Boolean) {
        synchronized(lock) {
            customMangaMap.clear()
            customMangaMap.putAll(entries)
            if (!fileExisted && entries.isEmpty()) {
                editJson.delete()
            } else {
                saveCustomInfoLocked()
            }
        }
    }

    private fun saveCustomInfoLocked() {
        // T24: the directory is created on demand. Upstream got it from
        // `context.getExternalFilesDir(null)`, which always exists; on the JVM the data directory
        // starts empty, and without this the first edit fails with FileNotFoundException.
        editJson.parentFile?.mkdirs()
        // Always write, even when the map became empty: writing nothing would leave the previous
        // file in place, so a "restore source values" would come back after a restart.
        val jsonElements = customMangaMap.values.map { it.toJson() }
        val text = Json.encodeToString(MangaList(jsonElements))
        val tmp = File(editJson.parentFile, "${editJson.name}.tmp")
        tmp.writeText(text, Charsets.UTF_8)
        try {
            Files.move(
                tmp.toPath(),
                editJson.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(tmp.toPath(), editJson.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    @Serializable
    data class MangaList(
        val mangas: List<MangaJson>? = null,
    )

    @Serializable
    data class MangaJson(
        var id: Long? = null,
        val title: String? = null,
        val author: String? = null,
        val artist: String? = null,
        val thumbnailUrl: String? = null,
        val description: String? = null,
        val genre: List<String>? = null,
        val status: Long? = null,
    ) {

        fun toManga() = CustomMangaInfo(
            id = this@MangaJson.id!!,
            title = this@MangaJson.title?.takeUnless { it.isBlank() },
            author = this@MangaJson.author,
            artist = this@MangaJson.artist,
            thumbnailUrl = this@MangaJson.thumbnailUrl,
            description = this@MangaJson.description,
            genre = this@MangaJson.genre,
            status = this@MangaJson.status?.takeUnless { it == 0L },
        )
    }

    fun CustomMangaInfo.toJson(): MangaJson {
        return MangaJson(
            id,
            title,
            author,
            artist,
            thumbnailUrl,
            description,
            genre,
            status,
        )
    }
}
