package tachiyomi.data.backup

import eu.kanade.tachiyomi.source.model.UpdateStrategy
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import tachiyomi.core.common.preference.JvmPreferenceStore
import tachiyomi.data.Database
import tachiyomi.data.DatabaseHandler
import tachiyomi.data.manga.CustomMangaRepositoryImpl
import tachiyomi.domain.manga.model.CustomMangaInfo
import java.io.File
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Identity of a manga in a backup: the source id plus the source-owned URL. Local `_id` values are
 * never part of the format, which is what makes a backup importable into a different data directory.
 */
private data class MangaKey(val source: Long, val url: String)

private data class ChapterKey(val mangaId: Long, val url: String)

private val BackupManga.key: MangaKey get() = MangaKey(source, url)

/**
 * T25 — export and restore the user's data as a single, readable zip.
 *
 * Scope (see `docs/design/BACKUP.md`):
 *
 * - shelf mangas (favorites) **plus** any manga referenced by reading progress or history, so
 *   history entries keep working after a restore;
 * - chapters (including read / bookmark / `lastPageRead` progress);
 * - categories and manga↔category membership;
 * - history rows;
 * - user metadata overrides (`custom/edits.json`);
 * - preferences (`config/preferences.json`).
 *
 * Explicitly excluded: extension jars, downloaded images, logs, derived search metadata,
 * tracking rows and the download queue. Those are either large, re-creatable or machine-local.
 *
 * ## Two input formats, one output format (deliberate asymmetry)
 *
 * **Import** accepts either the Shiori JSON zip described above (**export** always writes that
 * one) or an official Komikku `.tachibk` — a gzip-wrapped protobuf message decoded by
 * [KomikkuTachibk]. Reading official backups is one-way on purpose: the migration that matters is
 * Android → desktop (PLAN §4.2), and the official format is an app-internal contract without a
 * manifest, so writing it would couple the export to another app's schema. Both inputs run
 * through the same preview/plan/apply pipeline, so MERGE/OVERWRITE behave identically; the single
 * documented exception is that an official file does not reset Shiori preferences (it carries no
 * such block — see [LoadedBackup.resetsPreferences]).
 *
 * Two import modes:
 * - [ImportMode.MERGE]: keep everything that already exists, add only what is missing;
 * - [ImportMode.OVERWRITE]: empty the covered tables/files and insert the backup as-is.
 *
 * Atomicity: the zip is fully read and validated *before* anything is written; the database part
 * runs in a single SQLDelight transaction; the two JSON file stores are written inside that
 * transaction and restored from an in-memory snapshot if anything throws, so an in-process failure
 * never leaves half-imported data.
 *
 * Callers own the threading: every method here is `suspend` and performs blocking SQLite/file work on
 * the [DatabaseHandler]'s single-writer dispatcher (ADR-0001 R5). From UI code call it inside
 * `Dispatchers.IO`/a background scope.
 */
class BackupManager(
    private val database: Database,
    private val handler: DatabaseHandler,
    private val preferences: JvmPreferenceStore,
    private val customManga: CustomMangaRepositoryImpl,
    private val appVersion: String,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    private val busy = AtomicBoolean(false)

    /** Default file name for the save dialog, e.g. `shiori-backup-2026-11-25-133455.zip`. */
    fun suggestedFileName(): String {
        val timestamp = LocalDateTime.ofInstant(Instant.ofEpochMilli(clock()), ZoneId.systemDefault())
        return "shiori-backup-${FILE_NAME_FORMAT.format(timestamp)}.zip"
    }

    /** Writes the backup zip atomically (`.tmp` + `ATOMIC_MOVE`) and returns what was written. */
    suspend fun export(destination: File): BackupManifest = exclusive {
        handler.await(inTransaction = true) { buildAndWriteBackup(destination) }
    }

    /** Reads and validates a backup without touching the database. */
    suspend fun inspect(file: File): BackupInfo = exclusive {
        handler.await { readBackup(file).info }
    }

    /**
     * Computes what [import] would change, without writing anything. This is what a confirmation
     * dialog should display ("将新增 N 本、覆盖 M 条…").
     */
    suspend fun preview(file: File, mode: ImportMode): BackupImportPreview = exclusive {
        val loaded = handler.await { readBackup(file) }
        handler.await(inTransaction = true) {
            computePreview(loaded, mode, readImportState())
        }
    }

    /**
     * Applies a backup. On failure the database transaction is rolled back and the file stores are
     * restored, then [BackupApplyException] is thrown with the original cause.
     */
    suspend fun import(file: File, mode: ImportMode): BackupImportResult =
        import(file, mode, checkpoint = null)

    /**
     * Test seam: [checkpoint] is invoked at the very end of the database transaction (after all rows
     * and both JSON stores were written, before the commit). A throwing checkpoint proves that a
     * mid-import failure leaves the pre-import state intact.
     */
    internal suspend fun import(
        file: File,
        mode: ImportMode,
        checkpoint: BackupImportCheckpoint?,
    ): BackupImportResult = exclusive {
        val startedAt = System.nanoTime()
        val loaded = handler.await { readBackup(file) }
        val originalEdits = customManga.snapshot()
        val editsFileExisted = customManga.editsFileExists()
        val originalPreferences = preferences.snapshot()
        val preferencesFileExisted = preferences.dataFileExists()

        val preview = try {
            handler.await(inTransaction = true) {
                val state = readImportState()
                val plan = computePreview(loaded, mode, state)
                applyImport(loaded, mode, state, plan, checkpoint)
                plan
            }
        } catch (t: Throwable) {
            // SQLDelight already rolled the transaction back; bring the two file-backed stores
            // back to their pre-import content as well.
            runCatching { customManga.restoreSnapshot(originalEdits, editsFileExisted) }
            runCatching { preferences.restoreValues(originalPreferences, preferencesFileExisted) }
            if (t is kotlinx.coroutines.CancellationException) throw t
            if (t is BackupException) throw t
            throw BackupApplyException(
                "导入失败，数据已回滚到导入前状态：${t.message ?: t.javaClass.simpleName}",
                t,
            )
        }

        BackupImportResult(
            mode = mode,
            backup = preview.backup,
            impact = preview,
            durationMillis = (System.nanoTime() - startedAt) / 1_000_000,
        )
    }

    // ---------------------------------------------------------------------------------------
    // Export
    // ---------------------------------------------------------------------------------------

    private fun Database.buildAndWriteBackup(destination: File): BackupManifest {
        // Normalize rows that could not be re-imported (empty identities, legacy duplicates) so an
        // export always produces a file the importer accepts.
        val mangas = mangasQueries.getMangasForBackup().executeAsList()
            .filter { it.url.isNotBlank() }
            .distinctBy { MangaKey(it.source, it.url) }
        val mangaIds = mangas.mapTo(HashSet()) { it._id }
        val allChapters = chaptersQueries.getAllChapters().executeAsList()
        val exportedChapters = allChapters
            .filter { it.manga_id in mangaIds && it.url.isNotBlank() }
            .distinctBy { ChapterKey(it.manga_id, it.url) }
        val chaptersByManga = exportedChapters.groupBy { it.manga_id }
        val chapterById = exportedChapters.associateBy { it._id }
        val categories = categoriesQueries.getCategoriesForBackup().executeAsList()
            .filter { it.name.isNotBlank() }
            .distinctBy { it.name }
        val categoryById = categories.associateBy { it._id }
        val categoryOrder = categories.mapIndexed { index, category -> category._id to index }.toMap()
        val linksByManga = mangas_categoriesQueries.getAllMangasCategories().executeAsList()
            .filter { it.manga_id in mangaIds && it.category_id in categoryById }
            .groupBy { it.manga_id }
        val history = historyQueries.getAllHistory().executeAsList()
        val edits = customManga.snapshot()
        val preferenceValues = preferences.snapshot()

        val backupMangas = mangas.map { manga ->
            val chapters = chaptersByManga[manga._id].orEmpty()
                .sortedWith(compareBy({ it.source_order }, { it._id }))
            val categoryNames = linksByManga[manga._id].orEmpty()
                .sortedBy { categoryOrder[it.category_id] ?: Int.MAX_VALUE }
                .mapNotNull { categoryById[it.category_id]?.name }
            BackupManga(
                source = manga.source,
                url = manga.url,
                title = manga.title,
                artist = manga.artist,
                author = manga.author,
                description = manga.description,
                genre = manga.genre.orEmpty(),
                status = manga.status,
                thumbnailUrl = manga.thumbnail_url,
                favorite = manga.favorite,
                lastUpdate = manga.last_update,
                nextUpdate = manga.next_update,
                initialized = manga.initialized,
                viewer = manga.viewer,
                chapterFlags = manga.chapter_flags,
                coverLastModified = manga.cover_last_modified,
                dateAdded = manga.date_added,
                updateStrategy = manga.update_strategy.name,
                calculateInterval = manga.calculate_interval,
                filteredScanlators = manga.filtered_scanlators,
                notes = manga.notes,
                memo = manga.memo,
                categories = categoryNames,
                chapters = chapters.map { chapter ->
                    BackupChapter(
                        url = chapter.url,
                        name = chapter.name,
                        scanlator = chapter.scanlator,
                        read = chapter.read,
                        bookmark = chapter.bookmark,
                        lastPageRead = chapter.last_page_read,
                        chapterNumber = chapter.chapter_number,
                        sourceOrder = chapter.source_order,
                        dateFetch = chapter.date_fetch,
                        dateUpload = chapter.date_upload,
                        memo = chapter.memo,
                    )
                },
                edit = edits[manga._id]?.toBackupEdit(),
            )
        }

        val mangaById = mangas.associateBy { it._id }
        val backupHistory = history.mapNotNull { row ->
            val chapter = chapterById[row.chapter_id] ?: return@mapNotNull null
            val manga = mangaById[chapter.manga_id] ?: return@mapNotNull null
            val lastRead = row.last_read?.time ?: return@mapNotNull null
            if (lastRead <= 0) return@mapNotNull null // a cleared ("reset") history row is not user data
            BackupHistory(
                mangaSource = manga.source,
                mangaUrl = manga.url,
                chapterUrl = chapter.url,
                lastRead = lastRead,
                timeRead = row.time_read,
            )
        }

        val backupCategories = categories.map {
            BackupCategory(name = it.name, order = it.sort, flags = it.flags, hidden = it.hidden)
        }

        val counts = BackupCounts(
            mangas = backupMangas.size,
            chapters = backupMangas.sumOf { it.chapters.size },
            categories = backupCategories.size,
            categoryLinks = backupMangas.sumOf { it.categories.size },
            history = backupHistory.size,
            metadataEdits = backupMangas.count { it.edit != null },
            preferences = preferenceValues.size,
        )

        val now = clock()
        val manifest = BackupManifest(
            format = BackupFormat.FORMAT,
            schemaVersion = BackupFormat.SCHEMA_VERSION,
            appVersion = appVersion,
            databaseSchemaVersion = Database.Schema.version,
            createdAt = now,
            createdAtIso = Instant.ofEpochMilli(now).toString(),
            counts = counts,
        )

        val entries = linkedMapOf(
            BackupFormat.ENTRY_MANIFEST to BackupJson.encodeToString(manifest),
            BackupFormat.ENTRY_LIBRARY to BackupJson.encodeToString(BackupLibrary(backupMangas)),
            BackupFormat.ENTRY_CATEGORIES to BackupJson.encodeToString(backupCategories),
            BackupFormat.ENTRY_HISTORY to BackupJson.encodeToString(backupHistory),
            BackupFormat.ENTRY_PREFERENCES to BackupJson.encodeToString(BackupPreferences(preferenceValues)),
            BackupFormat.ENTRY_README to README,
        ).mapValues { (_, text) -> text.toByteArray(Charsets.UTF_8) }

        BackupZip.write(destination, entries)
        return manifest
    }

    private fun CustomMangaInfo.toBackupEdit() = BackupMetadataEdit(
        title = title,
        author = author,
        artist = artist,
        thumbnailUrl = thumbnailUrl,
        description = description,
        genre = genre,
        status = status,
    )

    // ---------------------------------------------------------------------------------------
    // Reading + validation
    // ---------------------------------------------------------------------------------------

    private data class LoadedBackup(
        val manifest: BackupManifest,
        val info: BackupInfo,
        val mangas: List<BackupManga>,
        val categories: List<BackupCategory>,
        val history: List<BackupHistory>,
        val preferences: BackupPreferences,
        /**
         * False for an official `.tachibk`: it carries no Shiori preferences, so neither import
         * mode may reset the local ones (an official file cannot mean "my settings are empty").
         * The Shiori JSON zip always carries them, so it keeps replacing them on overwrite.
         */
        val resetsPreferences: Boolean = true,
    )

    /**
     * Which file the shared validation messages should name: the JSON entry (`library.json`, …)
     * for a Shiori zip, one human label for an official `.tachibk`.
     */
    private data class ValidationLabels(
        val library: String = BackupFormat.ENTRY_LIBRARY,
        val categories: String = BackupFormat.ENTRY_CATEGORIES,
        val history: String = BackupFormat.ENTRY_HISTORY,
        val preferences: String = BackupFormat.ENTRY_PREFERENCES,
        val manifest: String = BackupFormat.ENTRY_MANIFEST,
    ) {
        companion object {
            fun officialTachibk(): ValidationLabels = ValidationLabels(
                library = "官方 .tachibk 备份",
                categories = "官方 .tachibk 备份",
                history = "官方 .tachibk 备份",
                preferences = "官方 .tachibk 备份",
                manifest = "官方 .tachibk 备份",
            )
        }
    }

    private fun readBackup(file: File): LoadedBackup {
        // The official Komikku `.tachibk` is gzip+protobuf, not a zip of JSON entries; route it to
        // the decoder before the zip reader can reject it. Everything after this point (preview,
        // merge/overwrite plan, atomic apply) is the same pipeline.
        if (KomikkuTachibk.looksLikeOfficialBackup(file)) {
            return readOfficialBackup(file)
        }

        val entries = BackupZip.read(file)
        val manifest: BackupManifest = decodeEntry(entries, BackupFormat.ENTRY_MANIFEST)

        if (manifest.format != BackupFormat.FORMAT) {
            throw BackupFormatException(
                "这不是 Shiori 备份文件：format=${manifest.format}（期望 ${BackupFormat.FORMAT}）。",
            )
        }
        if (manifest.schemaVersion != BackupFormat.SCHEMA_VERSION) {
            throw BackupSchemaVersionException(manifest.schemaVersion)
        }

        val library: BackupLibrary = decodeEntry(entries, BackupFormat.ENTRY_LIBRARY)
        val categories: List<BackupCategory> = decodeEntry(entries, BackupFormat.ENTRY_CATEGORIES)
        val history: List<BackupHistory> = decodeEntry(entries, BackupFormat.ENTRY_HISTORY)
        val preferences: BackupPreferences = decodeEntry(entries, BackupFormat.ENTRY_PREFERENCES)

        validateEntries(manifest, library, categories, history, preferences)

        return LoadedBackup(manifest, manifest.toInfo(), library.mangas, categories, history, preferences)
    }

    /**
     * Official Komikku `.tachibk` (gzip + protobuf → [KomikkuTachibk]).
     *
     * The official message has no manifest, so one is synthesized for the existing preview/apply
     * pipeline: counts are recomputed from the decoded content (integrity comes from gzip's CRC
     * and protobuf framing instead of the zip manifest counts), `createdAt` is the file's
     * modification time (the official format stores no timestamp), and
     * [KomikkuTachibk.APP_VERSION_LABEL] labels the producer because the file carries no app
     * version. Anything that fails to decode is reported before a single row is written.
     */
    private fun readOfficialBackup(file: File): LoadedBackup {
        val decoded = KomikkuTachibk.decode(file)
        val counts = BackupCounts(
            mangas = decoded.mangas.size,
            chapters = decoded.mangas.sumOf { it.chapters.size },
            categories = decoded.categories.size,
            categoryLinks = decoded.mangas.sumOf { it.categories.size },
            history = decoded.history.size,
            metadataEdits = 0,
            preferences = 0,
        )
        val createdAt = file.lastModified().takeIf { it > 0L } ?: clock()
        val manifest = BackupManifest(
            format = BackupFormat.FORMAT_KOMIKKU_TACHIBK,
            schemaVersion = BackupFormat.SCHEMA_VERSION,
            appVersion = KomikkuTachibk.APP_VERSION_LABEL,
            databaseSchemaVersion = 0,
            createdAt = createdAt,
            createdAtIso = Instant.ofEpochMilli(createdAt).toString(),
            counts = counts,
        )
        val preferences = BackupPreferences()
        validateEntries(
            manifest = manifest,
            library = BackupLibrary(decoded.mangas),
            categories = decoded.categories,
            history = decoded.history,
            preferences = preferences,
            labels = ValidationLabels.officialTachibk(),
        )
        return LoadedBackup(
            manifest = manifest,
            info = manifest.toInfo(),
            mangas = decoded.mangas,
            categories = decoded.categories,
            history = decoded.history,
            preferences = preferences,
            resetsPreferences = false,
        )
    }

    private fun BackupManifest.toInfo(): BackupInfo = BackupInfo(
        format = format,
        schemaVersion = schemaVersion,
        appVersion = appVersion,
        databaseSchemaVersion = databaseSchemaVersion,
        createdAt = createdAt,
        createdAtIso = createdAtIso,
        counts = counts,
    )

    private inline fun <reified T> decodeEntry(entries: Map<String, ByteArray>, entry: String): T {
        val text = entries.getValue(entry).toString(Charsets.UTF_8)
        return try {
            BackupJson.decodeFromString<T>(text)
        } catch (e: Exception) {
            throw BackupFormatException("$entry 不是有效的 JSON 或缺少必需字段：${e.message}", e)
        }
    }

    private fun validateEntries(
        manifest: BackupManifest,
        library: BackupLibrary,
        categories: List<BackupCategory>,
        history: List<BackupHistory>,
        preferences: BackupPreferences,
        labels: ValidationLabels = ValidationLabels(),
    ) {
        val categoryNames = HashSet<String>()
        categories.forEach { category ->
            if (category.name.isBlank()) {
                throw BackupFormatException("${labels.categories} 中存在空名称的分类，拒绝导入。")
            }
            if (!categoryNames.add(category.name)) {
                throw BackupFormatException("${labels.categories} 中分类 '${category.name}' 重复，拒绝导入。")
            }
        }

        val mangaKeys = HashSet<MangaKey>()
        val mangaByKey = HashMap<MangaKey, BackupManga>()
        library.mangas.forEach { manga ->
            if (manga.url.isBlank()) {
                throw BackupFormatException(
                    "${labels.library} 中有一本漫画的 url 为空（source=${manga.source}），拒绝导入。",
                )
            }
            if (!mangaKeys.add(manga.key)) {
                throw BackupFormatException(
                    "${labels.library} 中漫画 (source=${manga.source}, url=${manga.url}) 重复，拒绝导入。",
                )
            }
            mangaByKey[manga.key] = manga
            runCatching { UpdateStrategy.valueOf(manga.updateStrategy) }.onFailure {
                throw BackupFormatException(
                    "漫画 '${manga.title}' 的 updateStrategy='${manga.updateStrategy}' 无法识别，拒绝导入。",
                )
            }
            if (manga.categories.size != manga.categories.distinct().size) {
                throw BackupFormatException("漫画 '${manga.title}' 的分类列表重复，拒绝导入。")
            }
            manga.categories.forEach { name ->
                if (name !in categoryNames) {
                    throw BackupFormatException(
                        "漫画 '${manga.title}' 引用了不存在的分类 '$name'，备份文件不完整，拒绝导入。",
                    )
                }
            }
            val chapterUrls = HashSet<String>()
            manga.chapters.forEach { chapter ->
                if (chapter.url.isBlank()) {
                    throw BackupFormatException("漫画 '${manga.title}' 存在 url 为空的章节，拒绝导入。")
                }
                if (!chapterUrls.add(chapter.url)) {
                    throw BackupFormatException(
                        "漫画 '${manga.title}' 的章节 url '${chapter.url}' 重复，拒绝导入。",
                    )
                }
                if (chapter.lastPageRead < 0) {
                    throw BackupFormatException("漫画 '${manga.title}' 的章节阅读进度为负数，拒绝导入。")
                }
            }
        }

        history.forEach { row ->
            val manga = mangaByKey[MangaKey(row.mangaSource, row.mangaUrl)]
                ?: throw BackupFormatException(
                    "${labels.history} 引用了备份中不存在的漫画 (source=${row.mangaSource}, url=${row.mangaUrl})，拒绝导入。",
                )
            if (manga.chapters.none { it.url == row.chapterUrl }) {
                throw BackupFormatException(
                    "${labels.history} 引用了漫画 '${manga.title}' 中不存在的章节 '${row.chapterUrl}'，拒绝导入。",
                )
            }
            if (row.lastRead <= 0) {
                throw BackupFormatException("${labels.history} 中存在 lastRead<=0 的条目，拒绝导入。")
            }
            if (row.timeRead < 0) {
                throw BackupFormatException("${labels.history} 中存在 timeRead<0 的条目，拒绝导入。")
            }
        }

        preferences.preferences.keys.forEach { key ->
            if (key.isBlank()) {
                throw BackupFormatException("${labels.preferences} 中存在空 key，拒绝导入。")
            }
        }

        val actual = BackupCounts(
            mangas = library.mangas.size,
            chapters = library.mangas.sumOf { it.chapters.size },
            categories = categories.size,
            categoryLinks = library.mangas.sumOf { it.categories.size },
            history = history.size,
            metadataEdits = library.mangas.count { it.edit != null },
            preferences = preferences.preferences.size,
        )
        if (actual != manifest.counts) {
            throw BackupFormatException(
                "${labels.manifest} 的条目计数与实际内容不一致（manifest=${manifest.counts}，实际=${actual}）。" +
                    "文件可能被手工修改或已损坏，拒绝导入。",
            )
        }
    }

    // ---------------------------------------------------------------------------------------
    // Preview / plan
    // ---------------------------------------------------------------------------------------

    /** Snapshot of the data that matters for merge/overwrite decisions. */
    private data class ImportState(
        val mangaIdsByKey: Map<MangaKey, Long>,
        val chapterIdsByKey: Map<ChapterKey, Long>,
        val categoryIdsByName: Map<String, Long>,
        val links: Set<Pair<Long, Long>>,
        val historyChapterIds: Set<Long>,
        val editIds: Set<Long>,
        val preferenceKeys: Set<String>,
        val mangaCount: Int,
        val chapterCount: Int,
        val categoryCount: Int,
        val linkCount: Int,
        val historyCount: Int,
        val editCount: Int,
        val preferenceCount: Int,
    )

    private fun Database.readImportState(): ImportState {
        val mangas = mangasQueries.getAllManga().executeAsList()
        val chapters = chaptersQueries.getAllChapters().executeAsList()
        val categories = categoriesQueries.getCategoriesForBackup().executeAsList()
        val links = mangas_categoriesQueries.getAllMangasCategories().executeAsList()
        val history = historyQueries.getAllHistory().executeAsList()
        val edits = customManga.snapshot()
        val preferenceValues = preferences.snapshot()

        return ImportState(
            mangaIdsByKey = mangas.associate { MangaKey(it.source, it.url) to it._id },
            chapterIdsByKey = chapters.associate { ChapterKey(it.manga_id, it.url) to it._id },
            categoryIdsByName = categories.associate { it.name to it._id },
            links = links.mapTo(HashSet()) { it.manga_id to it.category_id },
            historyChapterIds = history.mapTo(HashSet()) { it.chapter_id },
            editIds = edits.keys.toSet(),
            preferenceKeys = preferenceValues.keys.toSet(),
            mangaCount = mangas.size,
            chapterCount = chapters.size,
            categoryCount = categories.size,
            linkCount = links.size,
            historyCount = history.size,
            editCount = edits.size,
            preferenceCount = preferenceValues.size,
        )
    }

    private fun computePreview(
        loaded: LoadedBackup,
        mode: ImportMode,
        state: ImportState,
    ): BackupImportPreview {
        val info = loaded.info
        val counts = loaded.manifest.counts

        if (mode == ImportMode.OVERWRITE) {
            // Everything currently stored in the covered tables/files is discarded and replaced by
            // the backup, so "added" is what the backup contains and "overwritten" what exists now.
            return BackupImportPreview(
                mode = mode,
                backup = info,
                mangas = EntityImpact(added = counts.mangas, overwritten = state.mangaCount),
                chapters = EntityImpact(added = counts.chapters, overwritten = state.chapterCount),
                categories = EntityImpact(added = counts.categories, overwritten = state.categoryCount),
                categoryLinks = EntityImpact(added = counts.categoryLinks, overwritten = state.linkCount),
                history = EntityImpact(added = counts.history, overwritten = state.historyCount),
                metadataEdits = EntityImpact(added = counts.metadataEdits, overwritten = state.editCount),
                preferences = if (loaded.resetsPreferences) {
                    EntityImpact(added = counts.preferences, overwritten = state.preferenceCount)
                } else {
                    EntityImpact()
                },
            )
        }

        var mangasAdded = 0
        var mangasKept = 0
        var chaptersAdded = 0
        var chaptersKept = 0
        loaded.mangas.forEach { manga ->
            val existingMangaId = state.mangaIdsByKey[manga.key]
            if (existingMangaId == null) mangasAdded++ else mangasKept++
            manga.chapters.forEach { chapter ->
                val existingChapterId = existingMangaId?.let { state.chapterIdsByKey[ChapterKey(it, chapter.url)] }
                if (existingChapterId == null) chaptersAdded++ else chaptersKept++
            }
        }

        var categoriesAdded = 0
        var categoriesKept = 0
        loaded.categories.forEach { category ->
            if (category.name in state.categoryIdsByName) categoriesKept++ else categoriesAdded++
        }

        var linksAdded = 0
        var linksKept = 0
        loaded.mangas.forEach { manga ->
            val existingMangaId = state.mangaIdsByKey[manga.key]
            manga.categories.forEach { name ->
                val existingCategoryId = state.categoryIdsByName[name]
                val existingPair = if (existingMangaId != null && existingCategoryId != null) {
                    existingMangaId to existingCategoryId
                } else {
                    null
                }
                if (existingPair != null && existingPair in state.links) linksKept++ else linksAdded++
            }
        }

        var historyAdded = 0
        var historyKept = 0
        loaded.history.forEach { row ->
            val existingMangaId = state.mangaIdsByKey[MangaKey(row.mangaSource, row.mangaUrl)]
            val existingChapterId = existingMangaId?.let { state.chapterIdsByKey[ChapterKey(it, row.chapterUrl)] }
            if (existingChapterId != null && existingChapterId in state.historyChapterIds) {
                historyKept++
            } else {
                historyAdded++
            }
        }

        var editsAdded = 0
        var editsKept = 0
        loaded.mangas.forEach { manga ->
            if (manga.edit == null) return@forEach
            val existingMangaId = state.mangaIdsByKey[manga.key]
            if (existingMangaId != null && existingMangaId in state.editIds) editsKept++ else editsAdded++
        }

        var preferencesAdded = 0
        var preferencesKept = 0
        loaded.preferences.preferences.keys.forEach { key ->
            if (key in state.preferenceKeys) preferencesKept++ else preferencesAdded++
        }

        return BackupImportPreview(
            mode = mode,
            backup = info,
            mangas = EntityImpact(added = mangasAdded, kept = mangasKept),
            chapters = EntityImpact(added = chaptersAdded, kept = chaptersKept),
            categories = EntityImpact(added = categoriesAdded, kept = categoriesKept),
            categoryLinks = EntityImpact(added = linksAdded, kept = linksKept),
            history = EntityImpact(added = historyAdded, kept = historyKept),
            metadataEdits = EntityImpact(added = editsAdded, kept = editsKept),
            preferences = EntityImpact(added = preferencesAdded, kept = preferencesKept),
        )
    }

    // ---------------------------------------------------------------------------------------
    // Apply
    // ---------------------------------------------------------------------------------------

    private fun Database.applyImport(
        loaded: LoadedBackup,
        mode: ImportMode,
        state: ImportState,
        plan: BackupImportPreview,
        checkpoint: BackupImportCheckpoint?,
    ) {
        val merge = mode == ImportMode.MERGE

        if (!merge) {
            // Delete in dependency order instead of trusting ON DELETE CASCADE: the PRAGMA is set
            // at open time, but relying on it here once left chapters behind when the connection
            // did not have foreign-key enforcement active. Explicit deletes are predictable.
            //
            // Tables keyed by manga/chapter ids that are NOT part of the backup are cleared too:
            // SQLite reuses row ids after "delete everything", so a stale download row or excluded
            // scanlator could otherwise attach itself to an unrelated restored manga.
            historyQueries.deleteAllHistory()
            downloadQueries.deleteAllDownloads()
            mangas_categoriesQueries.deleteAllMangaCategories()
            // Upstream's `deleteAll` in search_tags.sq deletes search_titles by mistake, so this
            // table needs its own dedicated statement.
            search_tagsQueries.deleteAllSearchTags()
            search_titlesQueries.deleteAll()
            search_metadataQueries.deleteAll()
            manga_syncQueries.deleteAllMangaSync()
            excluded_scanlatorsQueries.deleteAllExcludedScanlators()
            mergedQueries.deleteAll()
            libraryUpdateErrorQueries.deleteAllErrors()
            libraryUpdateErrorMessageQueries.deleteAllErrorMessages()
            chaptersQueries.deleteAllChapters()
            mangasQueries.deleteAllMangas()
            // The built-in system category (_id = 0) cannot be deleted (trigger), and is structural
            // rather than user data, so only user categories are removed.
            categoriesQueries.deleteNonSystemCategories()
        }

        val mangaIds = if (merge) state.mangaIdsByKey.toMutableMap() else mutableMapOf()
        val categoryIds = if (merge) state.categoryIdsByName.toMutableMap() else mutableMapOf()
        val chapterIds = if (merge) state.chapterIdsByKey.toMutableMap() else mutableMapOf()
        val links = if (merge) state.links.toMutableSet() else mutableSetOf()
        val historyChapterIds = if (merge) state.historyChapterIds.toMutableSet() else mutableSetOf()

        var addedCategories = 0
        loaded.categories.forEach { category ->
            if (categoryIds.containsKey(category.name)) return@forEach
            categoriesQueries.insert(category.name, category.order, category.flags, category.hidden)
            categoryIds[category.name] = categoriesQueries.selectLastInsertedRowId().executeAsOne()
            addedCategories++
        }

        var addedMangas = 0
        val resolvedMangaIds = HashMap<MangaKey, Long>()
        loaded.mangas.forEach { manga ->
            val existing = mangaIds[manga.key]
            if (existing != null) {
                resolvedMangaIds[manga.key] = existing
                return@forEach
            }
            val updateStrategy = runCatching { UpdateStrategy.valueOf(manga.updateStrategy) }
                .getOrDefault(UpdateStrategy.ALWAYS_UPDATE)
            mangasQueries.insert(
                source = manga.source,
                url = manga.url,
                artist = manga.artist,
                author = manga.author,
                description = manga.description,
                genre = manga.genre,
                title = manga.title,
                status = manga.status,
                thumbnailUrl = manga.thumbnailUrl,
                favorite = manga.favorite,
                lastUpdate = manga.lastUpdate,
                nextUpdate = manga.nextUpdate,
                initialized = manga.initialized,
                viewerFlags = manga.viewer,
                chapterFlags = manga.chapterFlags,
                coverLastModified = manga.coverLastModified,
                dateAdded = manga.dateAdded,
                updateStrategy = updateStrategy,
                calculateInterval = manga.calculateInterval,
                version = 0,
                notes = manga.notes,
                memo = manga.memo,
            )
            val newId = mangasQueries.selectLastInsertedRowId().executeAsOne()
            if (!manga.filteredScanlators.isNullOrEmpty()) {
                mangasQueries.updateFilteredScanlators(manga.filteredScanlators, newId)
            }
            mangaIds[manga.key] = newId
            resolvedMangaIds[manga.key] = newId
            addedMangas++
        }

        var addedChapters = 0
        val chapterIdByMangaAndUrl = HashMap<Pair<MangaKey, String>, Long>()
        loaded.mangas.forEach { manga ->
            val mangaId = resolvedMangaIds.getValue(manga.key)
            manga.chapters.forEach { chapter ->
                val key = ChapterKey(mangaId, chapter.url)
                val existing = chapterIds[key]
                val chapterId = if (existing != null) {
                    existing
                } else {
                    chaptersQueries.insert(
                        mangaId = mangaId,
                        url = chapter.url,
                        name = chapter.name,
                        scanlator = chapter.scanlator,
                        read = chapter.read,
                        bookmark = chapter.bookmark,
                        lastPageRead = chapter.lastPageRead,
                        chapterNumber = chapter.chapterNumber,
                        sourceOrder = chapter.sourceOrder,
                        dateFetch = chapter.dateFetch,
                        dateUpload = chapter.dateUpload,
                        version = 0,
                        memo = chapter.memo,
                    )
                    addedChapters++
                    chaptersQueries.selectLastInsertedRowId().executeAsOne().also { chapterIds[key] = it }
                }
                chapterIdByMangaAndUrl[manga.key to chapter.url] = chapterId
            }
        }

        var addedLinks = 0
        loaded.mangas.forEach { manga ->
            val mangaId = resolvedMangaIds.getValue(manga.key)
            manga.categories.forEach category@ { categoryName ->
                val categoryId = categoryIds[categoryName] ?: return@category
                if (links.add(mangaId to categoryId)) {
                    mangas_categoriesQueries.insert(mangaId, categoryId)
                    addedLinks++
                }
            }
        }

        var addedHistory = 0
        loaded.history.forEach { row ->
            val chapterId = chapterIdByMangaAndUrl[MangaKey(row.mangaSource, row.mangaUrl) to row.chapterUrl]
                ?: return@forEach
            if (!historyChapterIds.add(chapterId)) return@forEach
            historyQueries.upsert(chapterId, Date(row.lastRead), row.timeRead)
            addedHistory++
        }

        val edits = LinkedHashMap<Long, CustomMangaInfo>()
        loaded.mangas.forEach { manga ->
            val edit = manga.edit ?: return@forEach
            val mangaId = resolvedMangaIds.getValue(manga.key)
            edits[mangaId] = CustomMangaInfo(
                id = mangaId,
                title = edit.title,
                author = edit.author,
                artist = edit.artist,
                thumbnailUrl = edit.thumbnailUrl,
                description = edit.description,
                genre = edit.genre,
                status = edit.status,
            )
        }
        val addedEdits = if (merge) edits.keys.count { it !in state.editIds } else edits.size
        when (mode) {
            ImportMode.MERGE -> customManga.addMissing(edits)
            ImportMode.OVERWRITE -> customManga.replaceAll(edits)
        }

        // An official `.tachibk` has no Shiori preference block: leave the local values alone
        // instead of treating "not in the file" as "empty" and wiping them on overwrite.
        val addedPreferences = if (loaded.resetsPreferences) {
            val added = if (merge) {
                loaded.preferences.preferences.keys.count { it !in state.preferenceKeys }
            } else {
                loaded.preferences.preferences.size
            }
            preferences.importValues(loaded.preferences.preferences, overwrite = !merge)
            added
        } else {
            0
        }

        // Integrity check: the plan shown to the user must match what was actually inserted.
        // Any mismatch means the data changed under us or the logic is wrong — roll everything back.
        val mismatches = buildList {
            if (addedMangas != plan.mangas.added) add("漫画 $addedMangas != ${plan.mangas.added}")
            if (addedChapters != plan.chapters.added) add("章节 $addedChapters != ${plan.chapters.added}")
            if (addedCategories != plan.categories.added) add("分类 $addedCategories != ${plan.categories.added}")
            if (addedLinks != plan.categoryLinks.added) add("分类归属 $addedLinks != ${plan.categoryLinks.added}")
            if (addedHistory != plan.history.added) add("历史 $addedHistory != ${plan.history.added}")
            if (addedEdits != plan.metadataEdits.added) add("元数据编辑 $addedEdits != ${plan.metadataEdits.added}")
            if (addedPreferences != plan.preferences.added) add("偏好 $addedPreferences != ${plan.preferences.added}")
        }
        if (mismatches.isNotEmpty()) {
            throw BackupApplyException("导入过程中数据不一致，已回滚：${mismatches.joinToString("；")}")
        }

        // Test seam: throwing here happens after every DB/file write but before the commit.
        checkpoint?.beforeCommit?.invoke()
    }

    // ---------------------------------------------------------------------------------------

    private suspend fun <T> exclusive(block: suspend () -> T): T {
        if (!busy.compareAndSet(false, true)) {
            throw BackupException("已有备份或恢复任务正在进行中，请等待它结束后再试。")
        }
        try {
            return block()
        } finally {
            busy.set(false)
        }
    }

    private companion object {
        val FILE_NAME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmmss")

        val README: String = """
            Shiori 本地备份
            ================

            本 zip 由 Shiori 生成，内部全部是明文 JSON，可以直接解压查看。

            manifest.json      备份格式版本 schemaVersion、应用版本 appVersion、导出时间与条目数
            library.json       书架漫画（含章节、阅读进度、分类归属、用户编辑的元数据）
            categories.json    用户分类（不含内置系统分类）
            history.json       阅读历史
            preferences.json   偏好设置（config/preferences.json 的值）

            不包含：扩展 jar、已下载的图片、日志、搜索元数据、跟踪数据、下载队列。
            这些内容体积大、可重建或与当前机器绑定，不适合放进可迁移的备份。

            导入请在 Shiori 的「设置 → 备份与恢复」中进行。
            schemaVersion 不匹配的备份会被明确拒绝，不做任何猜测性转换。
        """.trimIndent()
    }
}

/**
 * Test-only checkpoint for [BackupManager.import]. Production callers use the public two-argument
 * overload; the data-layer tests throw from [beforeCommit] to prove rollback.
 */
internal class BackupImportCheckpoint(
    val beforeCommit: () -> Unit = {},
)
