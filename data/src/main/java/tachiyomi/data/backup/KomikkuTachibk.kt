package tachiyomi.data.backup

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoNumber
import tachiyomi.data.MemoColumnAdapter
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.SequenceInputStream
import java.util.zip.GZIPInputStream

/**
 * Read-only importer for the official Komikku/Tachiyomi `.tachibk` backup: **gzip(protobuf)**.
 *
 * ## Asymmetry (deliberate)
 *
 * Shiori can *read* official backups but never *writes* them; export stays the readable JSON zip
 * documented in `docs/design/BACKUP.md`. Reasons:
 *
 *  - the migration direction that matters is Android → desktop (PLAN §4.2): a phone backup must
 *    open here, while a desktop export only has to be restorable by Shiori itself;
 *  - the official format is an app-internal contract (field numbers, enum ordinals, no manifest):
 *    writing it would make Shiori's export break whenever upstream changes a message, and every
 *    export would lose the human-readable/checksummed properties of the JSON format;
 *  - `.tachibk` carries no Shiori `manifest`/`schemaVersion`, so the importer synthesises one
 *    (see [tachiyomi.data.backup.BackupManager]): counts are recomputed from the decoded content,
 *    `createdAt` falls back to the file's modification time, `appVersion` is the fixed label
 *    [APP_VERSION_LABEL]. Integrity therefore comes from gzip's CRC plus protobuf framing instead
 *    of the JSON manifest counts.
 *
 * ## Wire schema (evidence)
 *
 * Field numbers below are copied from Komikku's models (read-only reference checkout):
 *
 * | message | komikku file:line |
 * |---|---|
 * | container write: protobuf bytes → gzip | `app/src/main/java/eu/kanade/tachiyomi/data/backup/create/BackupCreator.kt:116-128` |
 * | container read: gzip magic `0x1f8b` → protobuf | `.../data/backup/BackupDecoder.kt:31-41` |
 * | top level `Backup`: `backupManga=1`, `backupCategories=2` | `.../data/backup/models/Backup.kt:7-21` |
 * | `BackupManga`: source=1 url=2 title=3 artist=4 author=5 description=6 genre=7 status=8 thumbnailUrl=9 dateAdded=13 viewer=14 chapters=16 categories=17 favorite=100 chapterFlags=101 viewer_flags=103 history=104 updateStrategy=105 excludedScanlators=108 notes=110 initialized=111 memo=112 | `.../models/BackupManga.kt:12-64` |
 * | `BackupChapter`: url=1 name=2 scanlator=3 read=4 bookmark=5 lastPageRead=6 dateFetch=7 dateUpload=8 chapterNumber=9 sourceOrder=10 | `.../models/BackupChapter.kt:11-29` |
 * | `BackupCategory`: name=1 order=2 id=3 flags=100 hidden=900 | `.../models/BackupCategory.kt:8-30` |
 * | `BackupHistory`: url(chapter)=1 lastRead=2 readDuration=3 | `.../models/BackupHistory.kt:9-14` |
 * | manga↔category membership stores category **order**, resolved by order on restore | `.../create/creators/MangaBackupCreator.kt:96`, `.../restore/restorers/MangaRestorer.kt:382-393` |
 * | history is nested per manga and addressed by **chapter url** | `.../create/creators/MangaBackupCreator.kt:107-118`, `.../restore/restorers/MangaRestorer.kt:405-415` |
 *
 * Komikku pins kotlinx-serialization 1.11.0 (`komikku/gradle/kotlinx.versions.toml:3`), the same
 * version this module uses, so the wire encoding (varints, enum-as-ordinal, repeated fields) is
 * identical; unknown fields are skipped by the decoder, which is why backups from Komikku builds
 * with extra fields (tracking, feeds, J2K custom metadata, …) still load.
 *
 * ## What is imported and what is not
 *
 * Imported: shelf mangas (with chapters/read progress/bookmarks), categories + membership,
 * reading history, manga/chapter user memos. Not imported (no faithful Shiori equivalent):
 * tracking rows, preferences (different app namespace), saved searches/feeds/extension stores,
 * merged-manga references, J2K custom metadata, `excludedScanlators` (official list vs Shiori's
 * raw column). Those fields are simply not modelled — the decoder skips them instead of failing.
 */
internal object KomikkuTachibk {

    /** Label used for the synthesised manifest's `appVersion` (the official file has none). */
    const val APP_VERSION_LABEL: String = "Komikku"

    const val EXTENSION: String = "tachibk"

    /** Shiori's own format marker for "decoded from an official `.tachibk`" (see BackupFormat). */
    private const val GZIP_MAGIC_0 = 0x1f
    private const val GZIP_MAGIC_1 = 0x8b

    /** An official backup of a real library is a few MB; refuse anything absurd before reading. */
    private const val MAX_FILE_BYTES: Long = 128L * 1024 * 1024

    /** Budget for the decompressed protobuf, also the decompression-bomb guard. */
    private const val MAX_PAYLOAD_BYTES: Long = 256L * 1024 * 1024

    private val EMPTY_JSON_OBJECT_BYTES = byteArrayOf(0x7B, 0x7D) // "{}", same default as upstream

    /**
     * True when [file] should go through [decode] instead of the Shiori JSON zip reader.
     *
     * gzip magic is the authoritative signal (a zip starts with `PK`, JSON with `{`); the
     * `.tachibk` extension also routes here so a corrupted/renamed official backup produces the
     * official-format error messages instead of "not a zip".
     */
    fun looksLikeOfficialBackup(file: File): Boolean {
        if (!file.isFile || file.length() == 0L) return false
        if (file.extension.equals(EXTENSION, ignoreCase = true)) return true
        return runCatching { isGzip(file) }.getOrDefault(false)
    }

    /** Decoded and mapped content, ready for [tachiyomi.data.backup.BackupManager]'s import plan. */
    fun decode(file: File): KomikkuBackup {
        if (!file.isFile) throw BackupFormatException("官方 .tachibk 备份不存在：${file.absolutePath}")
        if (file.length() == 0L) throw BackupFormatException("官方 .tachibk 备份为空：${file.name}")
        if (file.length() > MAX_FILE_BYTES) {
            throw BackupFormatException(
                "官方 .tachibk 备份体积超过上限（${MAX_FILE_BYTES} 字节），拒绝导入。",
            )
        }

        val payload = readPayload(file)
        val proto = try {
            ProtoBuf.decodeFromByteArray(ProtoBackup.serializer(), payload)
        } catch (e: SerializationException) {
            throw BackupFormatException(
                "官方 .tachibk 备份的 protobuf 内容无法解析（文件可能已损坏或被截断）：${e.message}",
                e,
            )
        }
        return mapBackup(proto)
    }

    // --- container ----------------------------------------------------------------------------

    private fun isGzip(file: File): Boolean {
        val head = readHead(file) ?: return false
        return isGzipHead(head)
    }

    /** gzip magic `0x1f 0x8b`; a Shiori zip starts with `PK` and a JSON file with `{`. */
    private fun isGzipHead(head: ByteArray): Boolean =
        head.size >= 2 &&
            (head[0].toInt() and 0xFF) == GZIP_MAGIC_0 &&
            (head[1].toInt() and 0xFF) == GZIP_MAGIC_1

    private fun readHead(file: File): ByteArray? = file.inputStream().use { input ->
        val head = ByteArray(2)
        var read = 0
        while (read < head.size) {
            val count = input.read(head, read, head.size - read)
            if (count < 0) break
            read += count
        }
        if (read == 0) null else head.copyOf(read)
    }

    /**
     * Decompresses (or reads, for the uncompressed variant Komikku's decoder also accepts) the
     * protobuf payload into memory, refusing foreign formats with a readable message.
     */
    private fun readPayload(file: File): ByteArray {
        try {
            file.inputStream().buffered().use { input ->
                val head = ByteArray(2)
                var read = 0
                while (read < head.size) {
                    val count = input.read(head, read, head.size - read)
                    if (count < 0) break
                    read += count
                }
                val source = SequenceInputStream(ByteArrayInputStream(head, 0, read), input)

                if (isGzipHead(head.copyOf(read))) {
                    return GZIPInputStream(source).use { it.readBounded() }
                }
                when {
                    read >= 2 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte() ->
                        throw BackupFormatException(
                            "这是 zip 文件（Shiori 的 JSON 备份），不是官方 .tachibk 备份。" +
                                "请在“备份与恢复”里直接选择该 zip；官方 .tachibk 是 gzip 包裹的 protobuf。",
                        )

                    read >= 1 && head[0] == '{'.code.toByte() ->
                        throw BackupFormatException(
                            "这是 JSON 文本，不是官方 .tachibk 备份（官方备份是 gzip 包裹的 protobuf）。",
                        )
                }
                // Komikku's own decoder also accepts a plain, ungzipped protobuf payload.
                return source.use { it.readBounded() }
            }
        } catch (e: BackupFormatException) {
            throw e
        } catch (e: IOException) {
            throw BackupFormatException(
                "无法读取官方 .tachibk 备份：gzip 数据损坏或不完整（${e.message}）。",
                e,
            )
        }
    }

    private fun InputStream.readBounded(): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val count = read(buffer)
            if (count < 0) break
            total += count
            if (total > MAX_PAYLOAD_BYTES) {
                throw BackupFormatException(
                    "官方 .tachibk 备份解压后体积超过上限（${MAX_PAYLOAD_BYTES} 字节），拒绝导入。",
                )
            }
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }

    // --- mapping ------------------------------------------------------------------------------

    private fun mapBackup(proto: ProtoBackup): KomikkuBackup {
        val categories = proto.backupCategories.map { it.toBackupCategory() }

        // Membership in the official format is category order, not id (MangaBackupCreator.kt:96);
        // a duplicate order resolves to the last category, matching Komikku's associateBy.
        val nameByOrder = HashMap<Long, String>(categories.size)
        categories.forEach { category -> nameByOrder[category.order] = category.name }

        val mangas = proto.backupManga.map { manga ->
            BackupManga(
                source = manga.source,
                url = manga.url,
                title = manga.title,
                artist = manga.artist,
                author = manga.author,
                description = manga.description,
                genre = manga.genre,
                status = manga.status.toLong(),
                thumbnailUrl = manga.thumbnailUrl,
                favorite = manga.favorite,
                // Not part of the current official message (only legacy 1.x fields).
                lastUpdate = null,
                nextUpdate = null,
                initialized = manga.initialized,
                viewer = (manga.viewerFlags ?: manga.viewer).toLong(),
                chapterFlags = manga.chapterFlags.toLong(),
                coverLastModified = 0,
                dateAdded = manga.dateAdded,
                updateStrategy = updateStrategyName(manga.updateStrategy),
                calculateInterval = 0,
                // Official `excludedScanlators` is a list; Shiori keeps one raw string column that
                // this importer cannot reconstruct faithfully, so it is left empty.
                filteredScanlators = null,
                notes = manga.notes,
                memo = decodeMemo(manga.memo),
                categories = manga.categories.mapNotNull { order -> nameByOrder[order] }.distinct(),
                chapters = manga.chapters.map { it.toBackupChapter() },
                // Official custom metadata (J2K fields) is not Shiori's edits.json semantics.
                edit = null,
            )
        }

        val history = proto.backupManga.flatMap { manga ->
            manga.history.mapNotNull { row ->
                // A cleared history row (readAt == null upstream) is written as 0; Shiori's own
                // exporter skips those too, and its importer validates lastRead > 0.
                if (row.lastRead <= 0L) return@mapNotNull null
                BackupHistory(
                    mangaSource = manga.source,
                    mangaUrl = manga.url,
                    chapterUrl = row.url,
                    lastRead = row.lastRead,
                    timeRead = row.readDuration,
                )
            }
        }

        return KomikkuBackup(mangas = mangas, categories = categories, history = history)
    }

    private fun ProtoCategory.toBackupCategory() = BackupCategory(
        name = name,
        order = order,
        flags = flags,
        hidden = if (hidden) 1L else 0L,
    )

    private fun ProtoChapter.toBackupChapter() = BackupChapter(
        url = url,
        name = name,
        scanlator = scanlator,
        read = read,
        bookmark = bookmark,
        lastPageRead = lastPageRead,
        chapterNumber = chapterNumber.toDouble(),
        sourceOrder = sourceOrder,
        dateFetch = dateFetch,
        dateUpload = dateUpload,
        memo = decodeMemo(memo),
    )

    /**
     * Official enum values are ordinals (`ALWAYS_UPDATE = 0`, `ONLY_FETCH_ONCE = 1`); anything a
     * newer Komikku build adds falls back to the safe default instead of failing the import.
     */
    private fun updateStrategyName(value: Int): String = when (value) {
        OFFICIAL_ONLY_FETCH_ONCE -> "ONLY_FETCH_ONCE"
        else -> "ALWAYS_UPDATE"
    }

    /** `memo` is the same JSON-text bytes both apps store in their `memo` column. */
    private fun decodeMemo(bytes: ByteArray): JsonObject =
        runCatching { MemoColumnAdapter.decode(bytes) }.getOrElse { JsonObject(emptyMap()) }

    private const val OFFICIAL_ONLY_FETCH_ONCE = 1

    // --- wire models --------------------------------------------------------------------------
    // Only the fields this importer maps are modelled; every other field is skipped by the
    // protobuf decoder (field numbers above). Defaults mirror the official model's defaults.

    @Serializable
    private data class ProtoBackup(
        @ProtoNumber(1) val backupManga: List<ProtoManga> = emptyList(),
        @ProtoNumber(2) val backupCategories: List<ProtoCategory> = emptyList(),
    )

    @Serializable
    private data class ProtoManga(
        @ProtoNumber(1) val source: Long = 0,
        @ProtoNumber(2) val url: String = "",
        @ProtoNumber(3) val title: String = "",
        @ProtoNumber(4) val artist: String? = null,
        @ProtoNumber(5) val author: String? = null,
        @ProtoNumber(6) val description: String? = null,
        @ProtoNumber(7) val genre: List<String> = emptyList(),
        @ProtoNumber(8) val status: Int = 0,
        @ProtoNumber(9) val thumbnailUrl: String? = null,
        @ProtoNumber(13) val dateAdded: Long = 0,
        @ProtoNumber(14) val viewer: Int = 0,
        @ProtoNumber(16) val chapters: List<ProtoChapter> = emptyList(),
        @ProtoNumber(17) val categories: List<Long> = emptyList(),
        @ProtoNumber(100) val favorite: Boolean = true,
        @ProtoNumber(101) val chapterFlags: Int = 0,
        @ProtoNumber(103) val viewerFlags: Int? = null,
        @ProtoNumber(104) val history: List<ProtoHistory> = emptyList(),
        @ProtoNumber(105) val updateStrategy: Int = 0,
        @ProtoNumber(110) val notes: String = "",
        @ProtoNumber(111) val initialized: Boolean = false,
        @ProtoNumber(112) val memo: ByteArray = EMPTY_JSON_OBJECT_BYTES,
    )

    @Serializable
    private data class ProtoChapter(
        @ProtoNumber(1) val url: String = "",
        @ProtoNumber(2) val name: String = "",
        @ProtoNumber(3) val scanlator: String? = null,
        @ProtoNumber(4) val read: Boolean = false,
        @ProtoNumber(5) val bookmark: Boolean = false,
        @ProtoNumber(6) val lastPageRead: Long = 0,
        @ProtoNumber(7) val dateFetch: Long = 0,
        @ProtoNumber(8) val dateUpload: Long = 0,
        @ProtoNumber(9) val chapterNumber: Float = 0F,
        @ProtoNumber(10) val sourceOrder: Long = 0,
        @ProtoNumber(13) val memo: ByteArray = EMPTY_JSON_OBJECT_BYTES,
    )

    @Serializable
    private data class ProtoCategory(
        @ProtoNumber(1) val name: String = "",
        @ProtoNumber(2) val order: Long = 0,
        @ProtoNumber(100) val flags: Long = 0,
        @ProtoNumber(900) val hidden: Boolean = false,
    )

    @Serializable
    private data class ProtoHistory(
        @ProtoNumber(1) val url: String = "",
        @ProtoNumber(2) val lastRead: Long = 0,
        @ProtoNumber(3) val readDuration: Long = 0,
    )
}

/** Decoded official backup mapped onto Shiori's import models (before manifest synthesis). */
internal data class KomikkuBackup(
    val mangas: List<BackupManga>,
    val categories: List<BackupCategory>,
    val history: List<BackupHistory>,
)
