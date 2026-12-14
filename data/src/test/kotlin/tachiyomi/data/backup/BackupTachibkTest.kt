package tachiyomi.data.backup

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoNumber
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.data.backup.BackupTestSupport.APP_VERSION
import tachiyomi.data.backup.BackupTestSupport.NARUTO_URL
import tachiyomi.data.backup.BackupTestSupport.ONE_PIECE_URL
import tachiyomi.data.backup.BackupTestSupport.SOURCE_ID
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.history.model.HistoryUpdate
import java.io.File
import java.util.Date
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipFile

/**
 * Official Komikku `.tachibk` import (gzip + protobuf) into the existing Shiori import pipeline.
 *
 * ## Fixture provenance (read this before trusting the tests)
 *
 * Most cases build their bytes here: the [FxBackup] schema below repeats Komikku's message/field
 * numbers (each annotated with the komikku file:line it comes from), is encoded with
 * `kotlinx-serialization-protobuf` 1.11.0 — the exact version Komikku pins
 * (`komikku/gradle/kotlinx.versions.toml:3`) — and gzipped, i.e. the same two steps as
 * `komikku/.../create/BackupCreator.kt:116-128`. That proves the decoder matches the documented
 * wire schema and keeps CI deterministic without binary fixtures.
 *
 * ## Real export (T14)
 *
 * A real export does exist and is used for the end-to-end cases at the bottom: `app.komikku`
 * 1.14.1 on the 823 dp tablet emulator produced `app.komikku_2026-11-26_17-39-with-category.tachibk`
 * (3 manga / 22 chapters / 1 category `t41check` / 1 history). T11 verified those counts with an
 * independent wire-format decoder and cross-checked the category semantics against the app's
 * SQLite (`docs/evidence/t41-bigscreen/sample/README.md`). The binary is **not** committed — it
 * lives outside the repo (`<outside-repo>\tachibk-samples`), so the real-export tests
 * only run when `SHIORI_TACHIBK` points at that file and are skipped otherwise (CI/default run
 * unchanged).
 *
 * `SHIORI_TACHIBK` is not a Gradle task input: run the real-export cases with
 * `:data:cleanTest :data:test --no-build-cache` (as T11 found), otherwise Gradle can report
 * UP-TO-DATE / restore from the build cache and silently keep testing the previous sample.
 */
class BackupTachibkTest {

    // --- 1. decode + import (overwrite) -------------------------------------------------------

    @Test
    fun `official backup restores shelf categories read progress and history`(@TempDir dir: File) = runBlocking {
        val tachibk = writeTachibk(File(dir, "komikku.tachibk"), fullBackup())

        val target = BackupTestSupport.open(File(dir, "target"))
        try {
            // A pre-existing library that overwrite must replace.
            target.mangaRepository.insertNetworkManga(
                listOf(BackupTestSupport.manga("https://example.com/manga/old", "旧漫画")),
            )
            target.categoryRepository.insert(Category(id = 0, name = "旧分类", order = 9, flags = 0, hidden = false))
            target.preferences.getString(KEPT_PREF, "").set("keep-me")

            val manager = target.backupManager(APP_VERSION)

            val info = manager.inspect(tachibk)
            assertEquals(BackupFormat.FORMAT_KOMIKKU_TACHIBK, info.format, "decoded as the official format")
            assertEquals(BackupFormat.SCHEMA_VERSION, info.schemaVersion)
            assertTrue(info.isSupported, "an official backup must be importable")
            assertEquals("Komikku", info.appVersion, "official file carries no app version")
            assertTrue(info.createdAt > 0L, "createdAt falls back to the file timestamp")
            assertEquals(
                BackupCounts(mangas = 2, chapters = 3, categories = 2, categoryLinks = 2, history = 1),
                info.counts,
                "counts are recomputed from the decoded protobuf",
            )

            val preview = manager.preview(tachibk, ImportMode.OVERWRITE)
            assertEquals(2, preview.mangas.added)
            assertEquals(1, preview.mangas.overwritten, "the local-only manga is replaced")
            assertEquals(3, preview.chapters.added)
            assertEquals(2, preview.categories.added)
            assertEquals(0, preview.preferences.total, "an official backup never resets Shiori preferences")

            val result = manager.import(tachibk, ImportMode.OVERWRITE)
            assertEquals(preview, result.impact)

            // Shelf.
            assertEquals(
                BackupTestSupport.DbCounts(
                    mangas = 2,
                    chapters = 3,
                    categories = 2,
                    links = 2,
                    history = 1,
                    edits = 0,
                    preferences = 1, // the local preference survived the official overwrite
                ),
                BackupTestSupport.counts(target),
            )
            assertNull(
                target.mangaRepository.getMangaByUrlAndSourceId("https://example.com/manga/old", SOURCE_ID),
                "overwrite replaced the previous library",
            )
            assertEquals(
                "keep-me",
                target.preferences.getString(KEPT_PREF, "").get(),
                "official overwrite must not wipe Shiori settings it cannot carry",
            )

            val onePiece = target.mangaRepository.getMangaByUrlAndSourceId(ONE_PIECE_URL, SOURCE_ID)!!
            assertEquals("海贼王", onePiece.ogTitle)
            assertEquals("尾田荣一郎", onePiece.ogArtist)
            assertEquals("尾田荣一郎", onePiece.ogAuthor)
            assertEquals("官方备份的简介", onePiece.ogDescription)
            assertEquals(listOf("冒险", "热血"), onePiece.ogGenre)
            assertEquals(1L, onePiece.ogStatus)
            assertEquals("https://example.com/cover/one-piece.jpg", onePiece.ogThumbnailUrl)
            assertEquals(1_690_000_000_000, onePiece.dateAdded)
            assertTrue(onePiece.favorite, "favorite defaults to true in the official model")
            assertTrue(onePiece.initialized)
            assertEquals("第一卷备注", onePiece.notes)
            assertEquals("来自官方备份", onePiece.memo["userNote"]?.jsonPrimitive?.content)
            assertEquals(2L, onePiece.viewerFlags, "viewer_flags (103) wins over the legacy viewer (14)")
            assertEquals(3L, onePiece.chapterFlags)
            assertEquals(
                "ONLY_FETCH_ONCE",
                onePiece.updateStrategy.name,
                "enum ordinal 1 maps to ONLY_FETCH_ONCE",
            )

            // Chapters, including the read state.
            val chapters = target.chapterRepository.getChapterByMangaId(onePiece.id).associateBy { it.url }
            assertEquals(2, chapters.size)
            val first = chapters.getValue("$ONE_PIECE_URL/chapter/1")
            assertTrue(first.read)
            assertTrue(first.bookmark)
            assertEquals(12L, first.lastPageRead)
            assertEquals("汉化组 A", first.scanlator)
            assertEquals(1.0, first.chapterNumber)
            assertEquals("18", first.memo["pages"]?.jsonPrimitive?.content)
            assertFalse(chapters.getValue("$ONE_PIECE_URL/chapter/2").read)

            // Categories: names restored, membership resolved through the category ORDER values.
            val categories = target.database.categoriesQueries.getCategoriesForBackup().executeAsList()
            assertEquals(setOf("在追", "已完结"), categories.map { it.name }.toSet())
            assertEquals(0L, categories.single { it.name == "在追" }.sort)
            assertEquals(4L, categories.single { it.name == "已完结" }.flags)
            assertEquals(1L, categories.single { it.name == "已完结" }.hidden)
            assertEquals(
                setOf("已完结"),
                target.categoryRepository.getCategoriesByMangaId(onePiece.id).map { it.name }.toSet(),
                "manga category 1 is '已完结' by order",
            )
            val naruto = target.mangaRepository.getMangaByUrlAndSourceId(NARUTO_URL, SOURCE_ID)!!
            assertEquals(
                setOf("在追"),
                target.categoryRepository.getCategoriesByMangaId(naruto.id).map { it.name }.toSet(),
                "manga category 0 is '在追' by order",
            )

            // History: official `lastRead` is epoch millis, `readDuration` the session time.
            val history = target.historyRepository.getHistoryByMangaId(onePiece.id).single()
            assertEquals(Date(1_700_000_000_000), history.readAt)
            assertEquals(301L, history.readDuration)
        } finally {
            target.close()
        }
    }

    // --- 2. merge semantics -------------------------------------------------------------------

    @Test
    fun `merge keeps the existing library and only fills the gaps`(@TempDir dir: File) = runBlocking {
        val tachibk = writeTachibk(File(dir, "komikku.tachibk"), fullBackup())
        val target = BackupTestSupport.open(File(dir, "target"))
        try {
            val current = target.mangaRepository.insertNetworkManga(
                listOf(BackupTestSupport.manga(ONE_PIECE_URL, "当前标题")),
            ).single()
            val currentChapters = target.chapterRepository.addAll(
                listOf(
                    BackupTestSupport.chapter(current.id, "$ONE_PIECE_URL/chapter/1", "当前第 1 话"),
                    BackupTestSupport.chapter(current.id, "$ONE_PIECE_URL/chapter/extra", "本地追加话"),
                ),
            ).associateBy { it.url }
            val followingId = target.categoryRepository.insert(
                Category(id = 0, name = "在追", order = 9, flags = 2, hidden = false),
            )
            target.mangaRepository.setMangaCategories(current.id, listOf(followingId))
            target.historyRepository.upsertHistory(
                HistoryUpdate(currentChapters.getValue("$ONE_PIECE_URL/chapter/1").id, Date(1_000), 1L),
            )

            val manager = target.backupManager(APP_VERSION)
            val preview = manager.preview(tachibk, ImportMode.MERGE)
            assertEquals(0, preview.totalOverwritten, "merge never overwrites")
            assertEquals(1, preview.mangas.added, "Naruto is new")
            assertEquals(1, preview.mangas.kept, "One Piece already exists")
            assertEquals(2, preview.chapters.added, "chapter 2 + Naruto's chapter")
            assertEquals(1, preview.chapters.kept)
            assertEquals(1, preview.categories.added)
            assertEquals(1, preview.categories.kept)
            assertEquals(2, preview.categoryLinks.added)
            assertEquals(1, preview.history.kept, "the existing history row is kept")

            manager.import(tachibk, ImportMode.MERGE)

            val kept = target.mangaRepository.getMangaByUrlAndSourceId(ONE_PIECE_URL, SOURCE_ID)!!
            assertEquals("当前标题", kept.ogTitle, "merge must not overwrite existing metadata")
            val chapters = target.chapterRepository.getChapterByMangaId(kept.id).associateBy { it.url }
            assertEquals(
                setOf("$ONE_PIECE_URL/chapter/1", "$ONE_PIECE_URL/chapter/2", "$ONE_PIECE_URL/chapter/extra"),
                chapters.keys,
                "missing backup chapters added, local-only chapter kept",
            )
            assertFalse(chapters.getValue("$ONE_PIECE_URL/chapter/1").read, "existing read state kept")
            assertEquals(0L, chapters.getValue("$ONE_PIECE_URL/chapter/1").lastPageRead)
            assertFalse(chapters.getValue("$ONE_PIECE_URL/chapter/2").read)
            assertNotNull(target.mangaRepository.getMangaByUrlAndSourceId(NARUTO_URL, SOURCE_ID), "new manga added")

            val categories = target.database.categoriesQueries.getCategoriesForBackup().executeAsList()
            val following = categories.single { it.name == "在追" }
            assertEquals(9L, following.sort, "existing category order kept")
            assertEquals(2L, following.flags, "existing category flags kept")
            assertEquals(2, categories.size)
            assertEquals(
                setOf("在追", "已完结"),
                target.categoryRepository.getCategoriesByMangaId(kept.id).map { it.name }.toSet(),
                "existing link kept, missing link added",
            )

            val history = target.historyRepository.getHistoryByMangaId(kept.id).single()
            assertEquals(Date(1_000), history.readAt, "existing history kept (merge adds nothing here)")
            assertEquals(1L, history.readDuration)
        } finally {
            target.close()
        }
    }

    // --- 3. empty backup ----------------------------------------------------------------------

    @Test
    fun `an empty official backup imports nothing and touches no existing row`(@TempDir dir: File) = runBlocking {
        val empty = writeGzip(File(dir, "empty.tachibk"), ByteArray(0))
        val target = BackupTestSupport.open(File(dir, "target"))
        try {
            val existing = target.mangaRepository.insertNetworkManga(
                listOf(BackupTestSupport.manga(ONE_PIECE_URL, "已有漫画")),
            ).single()
            target.preferences.getString(KEPT_PREF, "").set("keep-me")
            val before = BackupTestSupport.counts(target)

            val manager = target.backupManager(APP_VERSION)
            val info = manager.inspect(empty)
            assertEquals(0, info.counts.mangas, "no manga")
            assertEquals(0, info.counts.chapters)
            assertEquals(0, info.counts.categories, "no category")
            assertEquals(0, info.counts.history, "no history")
            assertTrue(info.isSupported)

            val preview = manager.preview(empty, ImportMode.MERGE)
            assertEquals(0, preview.totalAdded)
            assertEquals(0, preview.totalOverwritten)
            assertEquals(0, manager.import(empty, ImportMode.MERGE).impact.totalAdded)

            assertEquals(before, BackupTestSupport.counts(target), "merge with an empty backup changes nothing")
            assertNotNull(target.mangaRepository.getMangaByUrlAndSourceId(ONE_PIECE_URL, SOURCE_ID))
            assertEquals("已有漫画", target.mangaRepository.getMangaByUrlAndSourceId(ONE_PIECE_URL, SOURCE_ID)!!.ogTitle)
            assertEquals(existing.id, target.mangaRepository.getMangaByUrlAndSourceId(ONE_PIECE_URL, SOURCE_ID)!!.id)

            // Overwrite with an empty backup really empties the covered tables, but — because the
            // official format has no Shiori preference block — keeps the local settings.
            manager.import(empty, ImportMode.OVERWRITE)
            assertEquals(
                BackupTestSupport.DbCounts(0, 0, 0, 0, 0, 0, before.preferences),
                BackupTestSupport.counts(target),
            )
            assertEquals("keep-me", target.preferences.getString(KEPT_PREF, "").get())
        } finally {
            target.close()
        }
    }

    // --- 4. broken files ----------------------------------------------------------------------

    @Test
    fun `broken official files fail before writing anything`(@TempDir dir: File) = runBlocking {
        val target = BackupTestSupport.open(File(dir, "target"))
        try {
            BackupTestSupport.seed(target)
            val before = BackupTestSupport.rawSnapshot(target)
            val manager = target.backupManager(APP_VERSION)

            val notProtobuf = File(dir, "garbage.tachibk")
            notProtobuf.writeBytes(byteArrayOf(0x0F, 0x00, 0x00))
            assertFailure(manager, notProtobuf, "protobuf")

            val fieldNumberZero = writeGzip(File(dir, "field-zero.tachibk"), byteArrayOf(0x00))
            assertFailure(manager, fieldNumberZero, "protobuf")

            val truncated = File(dir, "truncated.tachibk")
            val validBytes = writeTachibk(File(dir, "komikku.tachibk"), fullBackup()).readBytes()
            truncated.writeBytes(validBytes.copyOf(validBytes.size / 2))
            assertFailure(manager, truncated, "gzip")

            val json = File(dir, "renamed-json.tachibk")
            json.writeText("""{"backupManga": []}""", Charsets.UTF_8)
            assertFailure(manager, json, "JSON")

            val zip = File(dir, "renamed-zip.tachibk")
            zip.writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04))
            assertFailure(manager, zip, "zip")

            // A refused file never half-applies: the data directory is byte-identical.
            assertEquals(before, BackupTestSupport.rawSnapshot(target), "failed imports must not write")
        } finally {
            target.close()
        }
    }

    // --- 5. format detection + export stays JSON ----------------------------------------------

    @Test
    fun `gzip content is detected without the tachibk extension`(@TempDir dir: File) = runBlocking {
        val disguised = writeTachibk(File(dir, "backup.bin"), fullBackup())
        val target = BackupTestSupport.open(File(dir, "target"))
        try {
            val manager = target.backupManager(APP_VERSION)
            val info = manager.inspect(disguised)
            assertEquals(BackupFormat.FORMAT_KOMIKKU_TACHIBK, info.format)
            assertTrue(info.isSupported)
        } finally {
            target.close()
        }
    }

    @Test
    fun `export after an official import is still the Shiori JSON zip`(@TempDir dir: File) = runBlocking {
        val tachibk = writeTachibk(File(dir, "komikku.tachibk"), fullBackup())
        val target = BackupTestSupport.open(File(dir, "target"))
        try {
            val manager = target.backupManager(APP_VERSION)
            assertTrue(manager.suggestedFileName().endsWith(".zip"))
            manager.import(tachibk, ImportMode.OVERWRITE)

            val export = File(dir, "export.zip")
            manager.export(export)

            ZipFile(export).use { zip ->
                val manifest = BackupJson.parseToJsonElement(
                    zip.getInputStream(zip.getEntry("manifest.json")).readBytes().toString(Charsets.UTF_8),
                ).jsonObject
                assertEquals(BackupFormat.FORMAT, manifest.getValue("format").jsonPrimitive.content)
                assertEquals(
                    BackupFormat.SCHEMA_VERSION,
                    manifest.getValue("schemaVersion").jsonPrimitive.content.toInt(),
                )
                assertEquals(2, manifest.getValue("counts").jsonObject.getValue("mangas").jsonPrimitive.content.toInt())

                val library = BackupJson.parseToJsonElement(
                    zip.getInputStream(zip.getEntry("library.json")).readBytes().toString(Charsets.UTF_8),
                ).jsonObject
                val mangas = library.getValue("mangas")
                assertTrue(mangas.toString().contains("已完结"), "categories are exported as names: $mangas")

                val history = BackupJson.parseToJsonElement(
                    zip.getInputStream(zip.getEntry("history.json")).readBytes().toString(Charsets.UTF_8),
                ).toString()
                assertTrue(history.contains("$ONE_PIECE_URL/chapter/1"), "history exported as JSON: $history")
            }

            // The exported file goes back through the JSON reader (not the official decoder).
            val reimported = manager.inspect(export)
            assertEquals(BackupFormat.FORMAT, reimported.format)
            assertTrue(reimported.isSupported)
        } finally {
            target.close()
        }
    }

    // --- real export: full import pipeline (runs only when SHIORI_TACHIBK is set) -------------

    /**
     * Optional evidence run against whatever real Komikku export `SHIORI_TACHIBK` points at.
     * Skipped when the variable is unset/missing, so the default test run is unchanged.
     */
    @Test
    fun `real official backup decodes`(@TempDir dir: File) = runBlocking {
        val sample = assumeRealExport()

        val decoded = KomikkuTachibk.decode(sample)
        println(
            "REAL_TACHIBK mangas=${decoded.mangas.size} chapters=${decoded.mangas.sumOf { it.chapters.size }} " +
                "categories=${decoded.categories.size} history=${decoded.history.size}",
        )
        assertTrue(decoded.mangas.size + decoded.categories.size > 0, "a real export should not be empty")
    }

    /**
     * T14 acceptance: the real export goes through the **whole** pipeline (preview → apply), not
     * just the decoder — importing it must restore the shelf into real SQLite.
     *
     * Expected values are T11's independently verified ones for the with-category sample
     * (`docs/evidence/t41-bigscreen/sample/decode-withcat.txt`): 3 manga / 22 chapters / 1 category
     * (`t41check`, order 0, flags 64) / 1 history (`Pandra/1-1.cbz`, epoch 1795676797855, 550467 ms).
     */
    @Test
    fun `real tachibk imports with overwrite and restores the shelf`(@TempDir dir: File) = runBlocking {
        val sample = assumeRealWithCategorySample()
        val decoded = KomikkuTachibk.decode(sample)
        assertEquals(3, decoded.mangas.size, "sample mangas")
        assertEquals(22, decoded.mangas.sumOf { it.chapters.size }, "sample chapters")
        assertEquals(1, decoded.categories.size, "sample categories")
        assertEquals(1, decoded.history.size, "sample history")

        val target = BackupTestSupport.open(File(dir, "target"))
        try {
            // A pre-existing library that OVERWRITE must replace.
            target.mangaRepository.insertNetworkManga(
                listOf(BackupTestSupport.manga("https://example.com/manga/old", "旧漫画")),
            )
            target.categoryRepository.insert(Category(id = 0, name = "旧分类", order = 9, flags = 0, hidden = false))

            val manager = target.backupManager(APP_VERSION)
            val preview = manager.preview(sample, ImportMode.OVERWRITE)
            assertEquals(3, preview.mangas.added, "preview: 3 shelf manga from the file")
            assertEquals(1, preview.mangas.overwritten, "preview: the local manga is replaced")
            assertEquals(22, preview.chapters.added)
            assertEquals(1, preview.categories.added)
            assertEquals(1, preview.categoryLinks.added, "only Pandra has a category in the sample")
            assertEquals(1, preview.history.added)

            val result = manager.import(sample, ImportMode.OVERWRITE)
            assertEquals(preview, result.impact, "the executed plan matches the preview")

            assertEquals(
                BackupTestSupport.DbCounts(
                    mangas = 3,
                    chapters = 22,
                    categories = 1,
                    links = 1,
                    history = 1,
                    edits = 0,
                    preferences = 0,
                ),
                BackupTestSupport.counts(target),
                "the real backup's bookshelf was actually written to SQLite",
            )
            assertNull(
                target.mangaRepository.getMangaByUrlAndSourceId("https://example.com/manga/old", BackupTestSupport.SOURCE_ID),
                "overwrite replaced the previous library",
            )

            // Every decoded manga exists with its title and chapter count (source is 0 = local in
            // this export, so lookup is by that real key).
            decoded.mangas.forEach { manga ->
                val db = target.mangaRepository.getMangaByUrlAndSourceId(manga.url, manga.source)
                    ?: error("manga '${manga.title}' must be restored")
                assertEquals(manga.title, db.ogTitle)
                assertTrue(db.favorite, "the sample's manga are shelf entries (favorite defaults to true)")
                assertEquals(
                    manga.chapters.size,
                    target.chapterRepository.getChapterByMangaId(db.id).size,
                    "chapters of '${manga.title}'",
                )
            }
            val pandra = target.mangaRepository.getMangaByUrlAndSourceId("Pandra", 0L)!!
            assertEquals("Pandra", pandra.ogTitle)
            assertEquals(18, target.chapterRepository.getChapterByMangaId(pandra.id).size)

            // Category membership: the file stores order 0, NOT the category id (T11's SQLite
            // cross-check), so this asserts the order→name mapping all the way into mangas_categories.
            val category = decoded.categories.single()
            assertEquals("t41check", category.name)
            assertEquals(0L, category.order)
            val dbCategory = target.database.categoriesQueries.getCategoriesForBackup().executeAsList().single()
            assertEquals("t41check", dbCategory.name)
            assertEquals(0L, dbCategory.sort, "the category row keeps the file's order")
            assertEquals(64L, dbCategory.flags)
            assertEquals(0L, dbCategory.hidden)
            assertEquals(
                listOf("t41check"),
                target.categoryRepository.getCategoriesByMangaId(pandra.id).map { it.name },
                "manga.categories=[0] must resolve to the category NAME through its order",
            )
            decoded.mangas.filter { it.url != "Pandra" }.forEach { manga ->
                val db = target.mangaRepository.getMangaByUrlAndSourceId(manga.url, manga.source)!!
                assertTrue(
                    target.categoryRepository.getCategoriesByMangaId(db.id).isEmpty(),
                    "'${manga.title}' has no category in the sample",
                )
            }

            // Reading history: one row, addressed via the manga + chapter url the file stores.
            val history = decoded.history.single()
            val historyRows = target.historyRepository.getHistoryByMangaId(pandra.id)
            assertEquals(1, historyRows.size)
            assertEquals(Date(history.lastRead), historyRows.single().readAt)
            assertEquals(history.timeRead, historyRows.single().readDuration)
            assertEquals(
                target.chapterRepository.getChapterByUrlAndMangaId(history.chapterUrl, pandra.id)!!.id,
                historyRows.single().chapterId,
            )
            assertEquals(550_467L, target.historyRepository.getTotalReadDuration())
        } finally {
            target.close()
        }
    }

    /**
     * T14 acceptance: MERGE with the same real export keeps what the target already has and only
     * fills the gaps — the same semantics as the fixture merge case above.
     */
    @Test
    fun `real tachibk imports with merge and only fills the gaps`(@TempDir dir: File) = runBlocking {
        val sample = assumeRealWithCategorySample()
        val decoded = KomikkuTachibk.decode(sample)
        val pandraBackup = decoded.mangas.single { it.url == "Pandra" }

        val target = BackupTestSupport.open(File(dir, "target"))
        try {
            // Current library: Pandra under a local title with one already-downloaded chapter, and
            // a local-only manga that merge must never delete.
            val seeded = target.mangaRepository.insertNetworkManga(
                listOf(BackupTestSupport.manga(pandraBackup.url, "本机保留标题", source = pandraBackup.source)),
            ).single()
            target.chapterRepository.addAll(
                listOf(
                    BackupTestSupport.chapter(
                        mangaId = seeded.id,
                        url = pandraBackup.chapters.first().url,
                        name = "本机第 1 话",
                    ),
                ),
            )
            target.mangaRepository.insertNetworkManga(
                listOf(BackupTestSupport.manga("https://example.com/manga/local-only", "只在本地")),
            )

            val manager = target.backupManager(APP_VERSION)
            val preview = manager.preview(sample, ImportMode.MERGE)
            assertEquals(0, preview.totalOverwritten, "merge never overwrites")
            assertEquals(2, preview.mangas.added, "the other two shelf manga are new")
            assertEquals(1, preview.mangas.kept, "Pandra is already on the shelf")
            assertEquals(21, preview.chapters.added, "22 chapters minus the one already present")
            assertEquals(1, preview.chapters.kept)
            assertEquals(1, preview.categories.added)
            assertEquals(1, preview.categoryLinks.added)
            assertEquals(1, preview.history.added)

            manager.import(sample, ImportMode.MERGE)

            val kept = target.mangaRepository.getMangaByUrlAndSourceId(pandraBackup.url, pandraBackup.source)!!
            assertEquals("本机保留标题", kept.ogTitle, "merge must not overwrite existing metadata")
            assertEquals(18, target.chapterRepository.getChapterByMangaId(kept.id).size, "missing chapters added")
            val existingChapter = target.chapterRepository.getChapterByUrlAndMangaId(
                pandraBackup.chapters.first().url,
                kept.id,
            )!!
            assertEquals("本机第 1 话", existingChapter.name, "an existing chapter is kept as-is")
            assertEquals(0L, existingChapter.lastPageRead)

            // The local-only manga survived, so merge did not clear the library.
            assertNotNull(
                target.mangaRepository.getMangaByUrlAndSourceId("https://example.com/manga/local-only", BackupTestSupport.SOURCE_ID),
                "merge never deletes local-only rows",
            )
            assertEquals(
                BackupTestSupport.DbCounts(
                    mangas = 4,
                    chapters = 22,
                    categories = 1,
                    links = 1,
                    history = 1,
                    edits = 0,
                    preferences = 0,
                ),
                BackupTestSupport.counts(target),
            )

            // Category name resolution + history land on the kept manga too.
            assertEquals(listOf("t41check"), target.categoryRepository.getCategoriesByMangaId(kept.id).map { it.name })
            assertEquals(1, target.historyRepository.getHistoryByMangaId(kept.id).size)
        } finally {
            target.close()
        }
    }

    // --- real-export helpers -------------------------------------------------------------------

    private fun assumeRealExport(): File {
        val path = System.getenv("SHIORI_TACHIBK")
        assumeTrue(
            !path.isNullOrBlank(),
            "SHIORI_TACHIBK not set; skipping real-export test (binary samples are not committed)",
        )
        val file = File(requireNotNull(path))
        assumeTrue(file.isFile, "SHIORI_TACHIBK points at a missing file: $path")
        return file
    }

    /** The T11 export this task's import assertions are pinned to (counts and category differ per sample). */
    private fun assumeRealWithCategorySample(): File {
        val file = assumeRealExport()
        assertEquals(
            T11_WITH_CATEGORY_SHA256,
            sha256(file),
            "SHIORI_TACHIBK must point at the T11 'with-category' export " +
                "(app.komikku_2026-11-26_17-39-with-category.tachibk); other samples have no category",
        )
        return file
    }

    private fun sha256(file: File): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { byte -> "%02x".format(byte) }
    }

    // --- fixture helpers ----------------------------------------------------------------------

    private fun writeTachibk(file: File, backup: FxBackup): File =
        writeGzip(file, ProtoBuf.encodeToByteArray(FxBackup.serializer(), backup))

    private fun writeGzip(file: File, bytes: ByteArray): File {
        file.parentFile?.mkdirs()
        file.outputStream().use { out -> GZIPOutputStream(out).use { it.write(bytes) } }
        return file
    }

    private suspend fun assertFailure(manager: BackupManager, file: File, keyword: String) {
        val error = try {
            manager.inspect(file)
            throw AssertionError("expected ${file.name} to be refused")
        } catch (e: BackupFormatException) {
            e
        }
        assertNotNull(error.message)
        assertTrue(
            error.message!!.contains(keyword),
            "${file.name}: message should mention '$keyword', was: ${error.message}",
        )
        // Import must refuse with the same readable error (never a crash).
        try {
            manager.import(file, ImportMode.OVERWRITE)
            throw AssertionError("expected import of ${file.name} to be refused")
        } catch (e: BackupFormatException) {
            assertNotNull(e.message)
        }
    }

    // Field numbers below are copied from komikku's models; the file:line is noted per field so
    // the fixture can be audited against the official schema instead of trusting the decoder.
    @Serializable
    private data class FxBackup(
        @ProtoNumber(1) val backupManga: List<FxManga> = emptyList(), // models/Backup.kt:8
        @ProtoNumber(2) val backupCategories: List<FxCategory> = emptyList(), // models/Backup.kt:9
    )

    @Serializable
    private data class FxManga(
        @ProtoNumber(1) val source: Long, // models/BackupManga.kt:14
        @ProtoNumber(2) val url: String, // models/BackupManga.kt:16
        @ProtoNumber(3) val title: String = "", // :17
        @ProtoNumber(4) val artist: String? = null, // :18
        @ProtoNumber(5) val author: String? = null, // :19
        @ProtoNumber(6) val description: String? = null, // :20
        @ProtoNumber(7) val genre: List<String> = emptyList(), // :21
        @ProtoNumber(8) val status: Int = 0, // :22
        @ProtoNumber(9) val thumbnailUrl: String? = null, // :24
        @ProtoNumber(13) val dateAdded: Long = 0, // :28
        @ProtoNumber(14) val viewer: Int = 0, // :29
        @ProtoNumber(16) val chapters: List<FxChapter> = emptyList(), // :31
        @ProtoNumber(17) val categories: List<Long> = emptyList(), // :32 — category ORDER values
        @ProtoNumber(100) val favorite: Boolean = true, // :35
        @ProtoNumber(101) val chapterFlags: Int = 0, // :36
        @ProtoNumber(103) val viewerFlags: Int? = null, // :38
        @ProtoNumber(104) val history: List<FxHistory> = emptyList(), // :39
        @ProtoNumber(105) val updateStrategy: FxUpdateStrategy = FxUpdateStrategy.ALWAYS_UPDATE, // :40
        @ProtoNumber(110) val notes: String = "", // :46
        @ProtoNumber(111) val initialized: Boolean = false, // :47
        @ProtoNumber(112) val memo: ByteArray = "{}".toByteArray(), // :48
    )

    @Serializable
    private data class FxChapter(
        @ProtoNumber(1) val url: String, // models/BackupChapter.kt:14
        @ProtoNumber(2) val name: String, // :15
        @ProtoNumber(3) val scanlator: String? = null, // :16
        @ProtoNumber(4) val read: Boolean = false, // :17
        @ProtoNumber(5) val bookmark: Boolean = false, // :18
        @ProtoNumber(6) val lastPageRead: Long = 0, // :20
        @ProtoNumber(7) val dateFetch: Long = 0, // :21
        @ProtoNumber(8) val dateUpload: Long = 0, // :22
        @ProtoNumber(9) val chapterNumber: Float = 0F, // :24
        @ProtoNumber(10) val sourceOrder: Long = 0, // :25
        @ProtoNumber(13) val memo: ByteArray = "{}".toByteArray(), // :28
    )

    @Serializable
    private data class FxCategory(
        @ProtoNumber(1) val name: String, // models/BackupCategory.kt:9
        @ProtoNumber(2) val order: Long = 0, // :10
        @ProtoNumber(100) val flags: Long = 0, // :13
        @ProtoNumber(900) val hidden: Boolean = false, // :15 (KMK)
    )

    @Serializable
    private data class FxHistory(
        @ProtoNumber(1) val url: String, // models/BackupHistory.kt:10 — the CHAPTER url
        @ProtoNumber(2) val lastRead: Long, // :11
        @ProtoNumber(3) val readDuration: Long = 0, // :12
    )

    /** Same entries/order as `eu.kanade.tachiyomi.source.model.UpdateStrategy`; protobuf uses ordinal. */
    private enum class FxUpdateStrategy { ALWAYS_UPDATE, ONLY_FETCH_ONCE }

    private fun fullBackup() = FxBackup(
        backupManga = listOf(
            FxManga(
                source = SOURCE_ID,
                url = ONE_PIECE_URL,
                title = "海贼王",
                artist = "尾田荣一郎",
                author = "尾田荣一郎",
                description = "官方备份的简介",
                genre = listOf("冒险", "热血"),
                status = 1,
                thumbnailUrl = "https://example.com/cover/one-piece.jpg",
                dateAdded = 1_690_000_000_000,
                viewer = 5,
                viewerFlags = 2,
                chapterFlags = 3,
                chapters = listOf(
                    FxChapter(
                        url = "$ONE_PIECE_URL/chapter/1",
                        name = "第 1 话",
                        scanlator = "汉化组 A",
                        read = true,
                        bookmark = true,
                        lastPageRead = 12,
                        dateFetch = 1_700_000_050_000,
                        dateUpload = 1_690_000_000_000,
                        chapterNumber = 1F,
                        sourceOrder = 1,
                        memo = """{"pages":18}""".toByteArray(),
                    ),
                    FxChapter(
                        url = "$ONE_PIECE_URL/chapter/2",
                        name = "第 2 话",
                        chapterNumber = 2F,
                        sourceOrder = 2,
                    ),
                ),
                categories = listOf(1L), // 已完结
                history = listOf(
                    FxHistory(url = "$ONE_PIECE_URL/chapter/1", lastRead = 1_700_000_000_000, readDuration = 301),
                ),
                updateStrategy = FxUpdateStrategy.ONLY_FETCH_ONCE,
                notes = "第一卷备注",
                initialized = true,
                memo = """{"userNote":"来自官方备份"}""".toByteArray(),
            ),
            FxManga(
                source = SOURCE_ID,
                url = NARUTO_URL,
                title = "火影忍者",
                chapters = listOf(
                    FxChapter(url = "$NARUTO_URL/chapter/1", name = "第 1 话", chapterNumber = 1F),
                ),
                categories = listOf(0L), // 在追
            ),
        ),
        backupCategories = listOf(
            FxCategory(name = "在追", order = 0),
            FxCategory(name = "已完结", order = 1, flags = 4, hidden = true),
        ),
    )

    private companion object {
        const val KEPT_PREF = "t39.test.kept"

        /**
         * sha256 of the T11 with-category export
         * (`app.komikku_2026-11-26_17-39-with-category.tachibk`), copied from
         * `docs/evidence/t41-bigscreen/sample/README.md` §2. Pinning it stops a different sample
         * (no category / no history) from being silently tested.
         */
        const val T11_WITH_CATEGORY_SHA256 = "969ff8c0f2cf255c51fae64706ee4cae00f04ef4e2a2ceb674d3bec8e95eda0e"
    }
}
