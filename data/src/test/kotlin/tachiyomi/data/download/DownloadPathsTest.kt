package tachiyomi.data.download

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/**
 * Naming + lookup rules for downloaded chapter directories (PLAN §4.3, aligned with Komikku
 * `DownloadProvider.getChapterDirName` / `getValidChapterDirNames`).
 *
 * These are pure filesystem/name tests; `DownloadEngineScanlatorTest` covers the same rules
 * through the download engine (write -> read, legacy resume, archive read).
 */
class DownloadPathsTest {

    private fun candidates(
        root: File,
        chapterName: String = "第 1 话",
        scanlator: String? = "汉化组",
        chapterId: Long = 42,
    ): List<File> = DownloadPaths.chapterDirCandidates(
        downloadsRoot = root,
        sourceId = 7,
        mangaTitle = "One Piece",
        mangaId = 3,
        chapterName = chapterName,
        scanlator = scanlator,
        chapterId = chapterId,
    )

    private fun storage(
        root: File,
        chapterName: String = "第 1 话",
        scanlator: String? = "汉化组",
        chapterId: Long = 42,
    ): ChapterStorage = DownloadPaths.chapterStorage(
        downloadsRoot = root,
        sourceId = 7,
        mangaTitle = "One Piece",
        mangaId = 3,
        chapterName = chapterName,
        scanlator = scanlator,
        chapterId = chapterId,
    )

    // --- naming -------------------------------------------------------------------------------

    @Test
    fun `current name prefixes the scanlator and keeps the chapter id`() {
        assertEquals("汉化组_第 1 话-42", DownloadPaths.chapterDirName("第 1 话", "汉化组", 42))
        assertEquals("Group_Chapter 12-7", DownloadPaths.chapterDirName("Chapter 12", "Group", 7))
    }

    @Test
    fun `chapter without scanlator keeps the legacy name shape with no extra separators`() {
        assertEquals("第 1 话-42", DownloadPaths.legacyChapterDirName("第 1 话", 42))
        listOf(null, "", "   ").forEach { scanlator ->
            val name = DownloadPaths.chapterDirName("第 1 话", scanlator, 42)
            assertEquals("第 1 话-42", name, "scanlator=${scanlator?.let { "\"$it\"" }}")
            assertFalse(name.startsWith(DownloadPaths.SCANLATOR_SEPARATOR), "no leading separator: $name")
            assertFalse(name.contains("_-"), "no empty segment before the id: $name")
            // The legacy name is the current name here, so candidates must not duplicate it.
            assertEquals(listOf("第 1 话-42"), DownloadPaths.chapterDirNames("第 1 话", scanlator, 42))
        }
    }

    @Test
    fun `scanlator that only holds separators is treated as absent`() {
        assertEquals("第 1 话-42", DownloadPaths.chapterDirName("第 1 话", "...", 42))
        assertEquals("第 1 话-42", DownloadPaths.chapterDirName("第 1 话", "   ", 42))
    }

    @Test
    fun `illegal characters are sanitised in both parts`() {
        // Same rules as before the scanlator existed: every Windows-illegal char becomes "_".
        assertEquals("Ch_1_-42", DownloadPaths.legacyChapterDirName("Ch:1?", 42))
        assertEquals("A_B_C_Ch_1_-42", DownloadPaths.chapterDirName("Ch:1?", "A/B*C", 42))
        // A blank chapter name still gets the "untitled" fallback instead of an empty segment.
        assertEquals("Group_untitled-5", DownloadPaths.chapterDirName("   ", "Group", 5))
    }

    @Test
    fun `scanlator part is capped without touching the chapter name`() {
        val longGroup = "G".repeat(DownloadPaths.MAX_SCANLATOR_LENGTH + 10)
        val name = DownloadPaths.chapterDirName("Chapter 1", longGroup, 9)
        assertEquals(
            "${"G".repeat(DownloadPaths.MAX_SCANLATOR_LENGTH)}_Chapter 1-9",
            name,
        )
    }

    // --- candidates + resolution ---------------------------------------------------------------

    @Test
    fun `candidates follow komikku order under the manga directory`(@TempDir root: File) {
        val candidates = candidates(root)
        assertEquals(
            listOf(
                "汉化组_第 1 话-42",
                "汉化组_第 1 话-42.cbz",
                "第 1 话-42",
                "第 1 话-42.cbz",
            ),
            candidates.map { it.name },
        )
        assertEquals(1, candidates.map { it.parentFile }.distinct().size, "all under one manga dir")
        assertEquals("One Piece-3", candidates.first().parentFile?.name)
    }

    @Test
    fun `nothing on disk resolves to the current-generation directory`(@TempDir root: File) {
        val candidates = candidates(root)
        assertNull(DownloadPaths.resolveChapterStorage(candidates))
        assertEquals(ChapterStorage.Directory(candidates[0]), storage(root))
    }

    @Test
    fun `legacy directory is found in place`(@TempDir root: File) {
        val legacy = candidates(root)[2].apply {
            mkdirs()
            File(this, "page_0000.jpg").writeBytes(byteArrayOf(1, 2, 3))
        }
        assertEquals(ChapterStorage.Directory(legacy), DownloadPaths.resolveChapterStorage(candidates(root)))
        assertEquals(ChapterStorage.Directory(legacy), storage(root))
        assertFalse(candidates(root)[0].exists(), "resolution must not create the current directory")
    }

    @Test
    fun `current directory wins when both generations exist`(@TempDir root: File) {
        candidates(root)[2].mkdirs() // legacy on disk
        val current = candidates(root)[0].apply { mkdirs() }
        assertEquals(ChapterStorage.Directory(current), DownloadPaths.resolveChapterStorage(candidates(root)))
    }

    @Test
    fun `current archive wins over a legacy directory, like komikku`(@TempDir root: File) {
        candidates(root)[2].mkdirs() // legacy directory
        val archive = candidates(root)[1].apply {
            parentFile.mkdirs()
            writeText("PK")
        }
        assertEquals(ChapterStorage.Archive(archive), DownloadPaths.resolveChapterStorage(candidates(root)))
    }

    @Test
    fun `legacy cbz is resolved as an archive`(@TempDir root: File) {
        val archive = candidates(root)[3].apply {
            parentFile.mkdirs()
            writeText("PK")
        }
        assertEquals(ChapterStorage.Archive(archive), DownloadPaths.resolveChapterStorage(candidates(root)))
    }

    @Test
    fun `resolution never renames or deletes an existing legacy directory`(@TempDir root: File) {
        val legacy = candidates(root)[2].apply {
            mkdirs()
            File(this, "page_0000.jpg").writeBytes(byteArrayOf(1, 2, 3))
        }
        val before = legacy.listFiles().orEmpty().map { it.name to it.length() }.toSet()

        repeat(3) { storage(root) }

        assertTrue(legacy.isDirectory, "legacy directory must survive lookups")
        assertEquals(before, legacy.listFiles().orEmpty().map { it.name to it.length() }.toSet())
        assertFalse(candidates(root)[0].exists(), "no current-generation directory is created by lookup")
    }
}
