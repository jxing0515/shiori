package app.shiori.desktop.data

import app.shiori.ui.data.BackupExportOutcome
import app.shiori.ui.data.BackupFailure
import app.shiori.ui.data.BackupImpactView
import app.shiori.ui.data.BackupImportOutcome
import app.shiori.ui.data.BackupMode
import app.shiori.ui.data.BackupResult
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.data.ShioriDataLayer
import tachiyomi.data.manga.CustomMangaRepositoryImpl
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.manga.model.CustomMangaInfo
import tachiyomi.domain.manga.interactor.GetCustomMangaInfo
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import java.io.File
import java.util.Date
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingletonFactory

/**
 * T38 acceptance, desktop/data half: the [DesktopBackupStore] seam over the real T25 engine and a
 * real SQLDelight database.
 *
 * These tests are the reason the UI test may use fakes: they prove that what the screen asks for
 * actually works —
 *  - export writes a zip whose entries and manifest match `docs/design/BACKUP.md`;
 *  - the preview numbers equal the impact the import really applied;
 *  - MERGE and OVERWRITE behave differently (target-only rows survive merge, disappear on overwrite);
 *  - a `schemaVersion` mismatch is refused with both versions and changes nothing;
 *  - a corrupt file is refused as a format problem;
 *  - clicking 取消 after the preview (i.e. never calling `import`) leaves the library byte-identical.
 */
class T38BackupDesktopTest {

    private val appVersion = "1.0.0-test"

    /**
     * Empty directory backing the process-wide `GetCustomMangaInfo` registration.
     *
     * The edit repository Injekt resolves is global: whatever directory is registered first would
     * otherwise lend its `custom/edits.json` to every other test's manga rows (they share ids).
     * This class writes edits on purpose, so it registers an **empty** repository instead of its own
     * and asserts through the layer's repository directly ([ShioriDataLayer.customMangaEdits]).
     */
    private val emptyEditsDir: File by lazy {
        java.nio.file.Files.createTempDirectory("t38-injekt-edits").toFile()
    }

    private fun ensureInjekt() {
        runCatching {
            Injekt.addSingletonFactory {
                GetCustomMangaInfo(CustomMangaRepositoryImpl(emptyEditsDir))
            }
        }
    }

    private suspend fun open(dir: File): ShioriDataLayer {
        ensureInjekt()
        return ShioriDataLayer.open(dir)
    }

    /** Opens a data directory for the duration of [block] and always closes it. */
    private inline fun <T> ShioriDataLayer.useLayer(block: (ShioriDataLayer) -> T): T =
        try {
            block(this)
        } finally {
            close()
        }

    private fun storeOf(layer: ShioriDataLayer) = DesktopBackupStore(layer.backupManager(appVersion))

    // --- fixtures ---------------------------------------------------------------------

    private val sourceA = "https://t38.test/manga/source-a"
    private val sourceB = "https://t38.test/manga/source-b"
    private val targetOwn = "https://t38.test/manga/target-only"

    private fun manga(url: String, title: String, favorite: Boolean = true, notes: String = "") = Manga(
        id = -1,
        source = 77L,
        favorite = favorite,
        lastUpdate = 1_700_000_000_000,
        nextUpdate = 1_700_100_000_000,
        fetchInterval = 0,
        dateAdded = 1_690_000_000_000,
        viewerFlags = 0,
        chapterFlags = 0,
        coverLastModified = 0,
        url = url,
        ogTitle = title,
        ogArtist = null,
        ogAuthor = "T38 作者",
        ogThumbnailUrl = null,
        ogDescription = null,
        ogGenre = listOf("冒险"),
        ogStatus = 1,
        updateStrategy = UpdateStrategy.ALWAYS_UPDATE,
        initialized = true,
        lastModifiedAt = 0,
        favoriteModifiedAt = null,
        version = 0,
        notes = notes,
        memo = JsonObject(emptyMap()),
    )

    private fun chapter(mangaId: Long, url: String, name: String, read: Boolean = false, page: Long = 0) =
        Chapter(
            id = -1,
            mangaId = mangaId,
            read = read,
            bookmark = false,
            lastPageRead = page,
            dateFetch = 1_700_000_000_000,
            sourceOrder = 1,
            url = url,
            name = name,
            dateUpload = 1_690_000_000_000,
            chapterNumber = 1.0,
            scanlator = "T38 汉化组",
            lastModifiedAt = 0,
            version = 0,
            memo = JsonObject(emptyMap()),
        )

    /** Library being backed up: two shelf manga, one chapter with progress, a category, history, an edit, two prefs. */
    private suspend fun seedSource(layer: ShioriDataLayer) {
        val inserted = layer.mangaRepository.insertNetworkManga(
            listOf(manga(sourceA, "源库 A"), manga(sourceB, "源库 B")),
        )
        val a = inserted.first { it.url == sourceA }
        val b = inserted.first { it.url == sourceB }
        val chapterA = layer.chapterRepository
            .addAll(listOf(chapter(a.id, "$sourceA/chapter/1", "第 1 话", read = true, page = 5)))
            .first()
        layer.chapterRepository.addAll(
            listOf(chapter(b.id, "$sourceB/chapter/1", "第 1 话", read = true, page = 2)),
        )
        layer.historyRepository.upsertHistory(
            HistoryUpdate(chapterA.id, Date(1_700_000_500_000), sessionReadDuration = 30),
        )
        val categoryId = layer.categoryRepository.insert(
            Category(id = 0, name = "在追", order = 1, flags = 0, hidden = false),
        )
        layer.mangaRepository.setMangaCategories(a.id, listOf(categoryId))
        layer.customMangaEdits.set(CustomMangaInfo(id = a.id, title = "源库 A（自定义）"))
        layer.preferences.getString("t38.test.label", "").set("from-source")
        layer.preferences.getLong("t38.test.only-source", 0L).set(7L)
    }

    /** Target library before an import: one manga the backup also has (local title differs), one it never had. */
    private suspend fun seedTarget(layer: ShioriDataLayer) {
        val inserted = layer.mangaRepository.insertNetworkManga(
            listOf(
                manga(sourceA, "目标库改过的标题", notes = "本地备注"),
                manga(targetOwn, "只在目标库"),
            ),
        )
        val a = inserted.first { it.url == sourceA }
        layer.mangaRepository.update(MangaUpdate(id = a.id, notes = "本地备注"))
        // A local user edit for the manga the backup also has: merge keeps it, overwrite replaces it.
        layer.customMangaEdits.set(CustomMangaInfo(id = a.id, title = "目标库自定义"))
        layer.chapterRepository.addAll(
            listOf(chapter(a.id, "$sourceA/chapter/1", "第 1 话（本地）", read = false)),
        )
        val categoryId = layer.categoryRepository.insert(
            Category(id = 0, name = "在追", order = 5, flags = 0, hidden = false),
        )
        layer.mangaRepository.setMangaCategories(a.id, listOf(categoryId))
        layer.preferences.getString("t38.test.label", "").set("from-target")
        layer.preferences.getLong("t38.test.only-target", 0L).set(9L)
    }

    // --- 1. export --------------------------------------------------------------------

    @Test
    fun exportWritesAZipWithTheDocumentedEntriesAndCounts(@TempDir dir: File) = runBlocking {
        val layer = open(dir)
        try {
            seedSource(layer)
            val store = storeOf(layer)
            // A subdirectory that does not exist yet: the store creates it, the engine writes
            // through `.tmp` + atomic move.
            val target = File(dir, "backups/shiori-backup-2026-11-26-013000.zip")

            val outcome = ok(store.export(target.absolutePath))
            assertTrue(target.isFile, "the export must produce a real zip")
            assertEquals(target.length(), outcome.bytes, "the reported size is the file on disk")
            assertEquals(target.name, outcome.fileName)
            assertFalse(
                File(dir, "backups/${target.name}.tmp").exists(),
                "the atomic write must not leave a .tmp behind",
            )

            val entries = readZip(target)
            assertEquals(
                setOf(
                    "README.txt",
                    "manifest.json",
                    "library.json",
                    "categories.json",
                    "history.json",
                    "preferences.json",
                ),
                entries.keys,
                "docs/design/BACKUP.md §2 fixes the entry names",
            )

            val manifest = entries.getValue("manifest.json")
            assertTrue(manifest.contains("\"format\": \"shiori-backup\""), manifest)
            assertEquals(1, jsonInt(manifest, "schemaVersion"))
            assertEquals(2, jsonInt(manifest, "mangas"))
            assertEquals(2, jsonInt(manifest, "chapters"))
            assertEquals(1, jsonInt(manifest, "categories"))
            assertEquals(1, jsonInt(manifest, "history"))
            assertEquals(1, jsonInt(manifest, "metadataEdits"))
            assertEquals(2, jsonInt(manifest, "preferences"))
            assertEquals(2, outcome.counts.mangas, "the reported counts come from the manifest")
            assertEquals(2, outcome.counts.chapters)

            // Entries are readable JSON and carry no machine-local absolute path.
            val library = entries.getValue("library.json")
            assertEquals(2, "favorite".toRegex().findAll(library).count(), library)
            assertTrue(library.contains("\"title\": \"源库 A\""), library)
            assertTrue(entries.getValue("history.json").contains(sourceA), "history is addressed by url")
            assertFalse(
                entries.values.any { it.contains(dir.absolutePath) || it.contains(dir.path.replace("\\", "\\\\")) },
                "a backup must not contain absolute paths",
            )
        } finally {
            layer.close()
        }
    }

    // --- 2. preview == what the import applies (MERGE) --------------------------------

    @Test
    fun mergePreviewCountsMatchTheAppliedImport(@TempDir dir: File) = runBlocking {
        val sourceDir = File(dir, "source")
        val targetDir = File(dir, "target")
        val zip = File(dir, "merge.zip")
        // The two data directories are opened one after the other: the log file handler is
        // process-global, exactly like two app installs are never open at the same time.
        open(sourceDir).useLayer { source ->
            seedSource(source)
            ok(storeOf(source).export(zip.absolutePath))
        }
        val target = open(targetDir)
        try {
            seedTarget(target)
            val store = storeOf(target)

            val preview = ok(store.preview(zip.absolutePath, BackupMode.MERGE))
            assertEquals(BackupMode.MERGE, preview.mode)
            assertEquals(1, preview.mangas.added, "only source-b is missing on the target")
            assertEquals(1, preview.mangas.kept)
            assertEquals(0, preview.mangas.overwritten, "merge never overwrites")
            assertEquals(1, preview.chapters.added, "source-b's chapter is new")
            assertEquals(1, preview.chapters.kept)
            assertEquals(0, preview.categories.added)
            assertEquals(1, preview.categories.kept)
            assertEquals(1, preview.history.added)
            assertEquals(0, preview.metadataEdits.added)
            assertEquals(1, preview.metadataEdits.kept)
            assertEquals(1, preview.preferences.added)
            assertEquals(1, preview.preferences.kept)

            val result = ok(store.import(zip.absolutePath, BackupMode.MERGE))
            assertEquals(preview, result.impact, "the preview shown to the user is what got applied")

            // What the numbers meant, read back from the database.
            assertNotNull(
                target.mangaRepository.getMangaByUrlAndSourceId(sourceB, 77L),
                "the missing manga was added",
            )
            val merged = target.mangaRepository.getMangaByUrlAndSourceId(sourceA, 77L)!!
            assertEquals(
                "本地备注",
                merged.notes,
                "merge keeps the existing manga row untouched (notes/status/favorite are not rewritten)",
            )
            assertEquals(
                "目标库自定义",
                target.customMangaEdits.snapshot().getValue(merged.id).title,
                "merge keeps the existing user metadata edit too",
            )
            val chapterA = target.database.chaptersQueries.getAllChapters().executeAsList()
                .first { it.url == "$sourceA/chapter/1" }
            assertFalse(chapterA.read, "merge does not overwrite existing chapter state")
            assertNotNull(
                target.mangaRepository.getMangaByUrlAndSourceId(targetOwn, 77L),
                "merge must not delete rows the backup does not know",
            )
            assertEquals("from-target", target.preferences.getString("t38.test.label", "").get())
            assertEquals(7L, target.preferences.getLong("t38.test.only-source", 0L).get())
            assertEquals(9L, target.preferences.getLong("t38.test.only-target", 0L).get())

            // Merge is idempotent: a second preview reports nothing left to add.
            val again = ok(store.preview(zip.absolutePath, BackupMode.MERGE))
            assertEquals(0, again.totalAdded)
        } finally {
            target.close()
        }
    }

    // --- 3. MERGE and OVERWRITE differ ------------------------------------------------

    @Test
    fun overwritePreviewAndImportReplaceInsteadOfMerging(@TempDir dir: File) = runBlocking {
        val sourceDir = File(dir, "source")
        val targetDir = File(dir, "target")
        val zip = File(dir, "overwrite.zip")
        open(sourceDir).useLayer { source ->
            seedSource(source)
            ok(storeOf(source).export(zip.absolutePath))
        }
        val target = open(targetDir)
        try {
            seedTarget(target)
            val store = storeOf(target)

            val preview = ok(store.preview(zip.absolutePath, BackupMode.OVERWRITE))
            assertEquals(BackupMode.OVERWRITE, preview.mode)
            assertEquals(2, preview.mangas.added, "overwrite inserts everything in the backup")
            assertEquals(2, preview.mangas.overwritten, "and discards every existing manga row")
            assertEquals(1, preview.chapters.overwritten)
            assertEquals(0, preview.mangas.kept)
            assertEquals(0, preview.totalKept)

            val result = ok(store.import(zip.absolutePath, BackupMode.OVERWRITE))
            assertEquals(preview, result.impact, "what the confirmation dialog said is what happened")

            assertNull(
                target.mangaRepository.getMangaByUrlAndSourceId(targetOwn, 77L),
                "overwrite removes rows that are not in the backup",
            )
            val restored = target.mangaRepository.getMangaByUrlAndSourceId(sourceA, 77L)!!
            assertEquals(
                "源库 A（自定义）",
                target.customMangaEdits.snapshot().getValue(restored.id).title,
                "the backup's user edit replaced the local one",
            )
            assertEquals(
                "",
                restored.notes,
                "overwrite replaced the local row wholesale (local notes are gone)",
            )
            assertEquals(1, target.database.historyQueries.getAllHistory().executeAsList().size)
            assertEquals("from-source", target.preferences.getString("t38.test.label", "").get())
            assertEquals(-1L, target.preferences.getLong("t38.test.only-target", -1L).get())
            assertEquals(7L, target.preferences.getLong("t38.test.only-source", 0L).get())
        } finally {
            target.close()
        }
    }

    // --- 4. refusals ------------------------------------------------------------------

    @Test
    fun schemaMismatchIsRefusedWithBothVersionsAndChangesNothing(@TempDir dir: File) = runBlocking {
        val layer = open(dir)
        try {
            seedSource(layer)
            val zip = File(dir, "good.zip")
            ok(storeOf(layer).export(zip.absolutePath))
            // A backup from a future format version: same content, schemaVersion 99.
            val future = File(dir, "future.zip")
            rewriteEntry(zip, future, "manifest.json") {
                it.replace("\"schemaVersion\": 1", "\"schemaVersion\": 99")
            }
            val before = snapshot(layer)
            val store = storeOf(layer)

            val previewFailure = failureOf(store.preview(future.absolutePath, BackupMode.MERGE))
            assertTrue(previewFailure is BackupFailure.SchemaVersion, "must be a version refusal")
            previewFailure as BackupFailure.SchemaVersion
            assertEquals(99, previewFailure.found)
            assertEquals(1, previewFailure.supported)

            val importFailure = failureOf(store.import(future.absolutePath, BackupMode.MERGE))
            assertTrue(importFailure is BackupFailure.SchemaVersion)
            assertEquals(before, snapshot(layer), "a refused import must not touch the library")
        } finally {
            layer.close()
        }
    }

    @Test
    fun corruptFileIsRefusedAsAFormatProblem(@TempDir dir: File) = runBlocking {
        val layer = open(dir)
        try {
            seedSource(layer)
            val broken = File(dir, "broken.zip").apply { writeText("this is not a zip") }
            val before = snapshot(layer)
            val store = storeOf(layer)

            assertTrue(
                failureOf(store.preview(broken.absolutePath, BackupMode.MERGE)) is BackupFailure.Corrupt,
            )
            assertTrue(
                failureOf(store.import(broken.absolutePath, BackupMode.MERGE)) is BackupFailure.Corrupt,
            )
            assertEquals(before, snapshot(layer))

            // A missing file is reported instead of crashing.
            assertTrue(
                failureOf(store.preview(File(dir, "nope.zip").absolutePath, BackupMode.MERGE))
                    is BackupFailure.Corrupt,
            )
        } finally {
            layer.close()
        }
    }

    // --- 5. cancel ----------------------------------------------------------------

    @Test
    fun cancellingAfterThePreviewLeavesTheLibraryUnchanged(@TempDir dir: File) = runBlocking {
        val sourceDir = File(dir, "source")
        val targetDir = File(dir, "target")
        val zip = File(dir, "cancel.zip")
        open(sourceDir).useLayer { source ->
            seedSource(source)
            ok(storeOf(source).export(zip.absolutePath))
        }
        val target = open(targetDir)
        try {
            seedTarget(target)
            val store = storeOf(target)
            val before = snapshot(target)

            // Exactly what the screen does when the user closes the preview dialog: preview only.
            ok(store.preview(zip.absolutePath, BackupMode.MERGE))
            ok(store.preview(zip.absolutePath, BackupMode.OVERWRITE))
            assertEquals(
                before,
                snapshot(target),
                "preview (the only thing that ran before 取消) must not write anything",
            )
        } finally {
            target.close()
        }
    }

    // --- helpers ----------------------------------------------------------------------

    private fun ok(result: BackupResult<BackupExportOutcome>): BackupExportOutcome = when (result) {
        is BackupResult.Ok -> result.value
        is BackupResult.Failed -> throw AssertionError("export failed: ${result.failure}")
    }

    private fun ok(result: BackupResult<BackupImpactView>): BackupImpactView = when (result) {
        is BackupResult.Ok -> result.value
        is BackupResult.Failed -> throw AssertionError("preview failed: ${result.failure}")
    }

    private fun ok(result: BackupResult<BackupImportOutcome>): BackupImportOutcome = when (result) {
        is BackupResult.Ok -> result.value
        is BackupResult.Failed -> throw AssertionError("import failed: ${result.failure}")
    }

    private fun failureOf(result: BackupResult<*>): BackupFailure = when (result) {
        is BackupResult.Failed -> result.failure
        is BackupResult.Ok -> throw AssertionError("expected a failure, got ${result.value}")
    }

    private fun readZip(file: File): Map<String, String> = buildMap {
        ZipFile(file).use { zip ->
            zip.entries().asSequence().forEach { entry ->
                put(entry.name, zip.getInputStream(entry).use { it.readBytes() }.toString(Charsets.UTF_8))
            }
        }
    }

    private fun rewriteEntry(
        source: File,
        target: File,
        entryName: String,
        transform: (String) -> String,
    ) {
        ZipFile(source).use { zip ->
            ZipOutputStream(target.outputStream().buffered()).use { out ->
                zip.entries().asSequence().forEach { entry ->
                    val bytes = zip.getInputStream(entry).use { it.readBytes() }
                    val rewritten = if (entry.name == entryName) {
                        transform(bytes.toString(Charsets.UTF_8)).toByteArray(Charsets.UTF_8)
                    } else {
                        bytes
                    }
                    out.putNextEntry(ZipEntry(entry.name))
                    out.write(rewritten)
                    out.closeEntry()
                }
            }
        }
    }

    private fun jsonInt(json: String, key: String): Int =
        Regex("\"$key\"\\s*:\\s*(\\d+)").find(json)?.groupValues?.get(1)?.toInt()
            ?: throw AssertionError("missing \"$key\" in $json")

    /** Canonical dump of everything a backup covers — used to prove "unchanged". */
    private fun snapshot(layer: ShioriDataLayer): String = buildString {
        layer.database.mangasQueries.getAllManga().executeAsList().sortedBy { it._id }.forEach {
            appendLine("manga|${it._id}|${it.source}|${it.url}|${it.title}|${it.favorite}|${it.notes}")
        }
        layer.database.chaptersQueries.getAllChapters().executeAsList().sortedBy { it._id }.forEach {
            appendLine("chapter|${it._id}|${it.manga_id}|${it.url}|${it.read}|${it.last_page_read}")
        }
        layer.database.categoriesQueries.getCategoriesForBackup().executeAsList().sortedBy { it._id }
            .forEach { appendLine("category|${it._id}|${it.name}|${it.sort}") }
        layer.database.mangas_categoriesQueries.getAllMangasCategories().executeAsList()
            .sortedWith(compareBy({ it.manga_id }, { it.category_id }))
            .forEach { appendLine("link|${it.manga_id}|${it.category_id}") }
        layer.database.historyQueries.getAllHistory().executeAsList().sortedBy { it.chapter_id }
            .forEach { appendLine("history|${it.chapter_id}|${it.last_read?.time}|${it.time_read}") }
        appendLine("preferences|" + layer.preferences.snapshot())
        appendLine("edits|" + layer.customMangaEdits.snapshot().toSortedMap())
    }
}
