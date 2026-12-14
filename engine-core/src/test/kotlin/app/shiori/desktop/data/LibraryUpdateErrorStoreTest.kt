package app.shiori.desktop.data

import app.shiori.desktop.reader.toManga
import app.shiori.sourcehost.api.ChapterDto
import app.shiori.sourcehost.api.HostInfo
import app.shiori.sourcehost.api.ImagePayload
import app.shiori.sourcehost.api.MangaDto
import app.shiori.sourcehost.api.MangaPageDto
import app.shiori.sourcehost.api.PageDto
import app.shiori.sourcehost.api.SourceDto
import app.shiori.sourcehost.api.SourceHostApi
import app.shiori.sourcehost.api.SourceHostException
import app.shiori.ui.model.LibraryUpdateFailureReason
import app.shiori.ui.model.MangaSummary
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.data.ShioriDataLayer
import tachiyomi.domain.libraryUpdateError.model.LibraryUpdateError
import tachiyomi.domain.libraryUpdateErrorMessage.model.LibraryUpdateErrorMessage
import java.io.File

/**
 * T26 acceptance: 更新失败列表 is backed by the real SQLite tables, filled by the real update
 * check, and cleared/re-read exactly like upstream's `LibraryUpdateJob` bookkeeping.
 *
 * Covered:
 *  - a check with three different failure kinds writes one error row per manga with a readable
 *    reason (`源不可用` / `网络错误` / `已从源下架`) and resolves the source name from the host;
 *  - the rows survive reopening the database (the list is not a one-shot snackbar);
 *  - a manga that succeeds on the next check loses its stale error row;
 *  - deleting a row / clearing all really deletes through `LibraryUpdateErrorRepository`.
 */
class LibraryUpdateErrorStoreTest {

    private fun openData(dir: File): ShioriDataLayer =
        ShioriDataLayer.open(dir).also { it.registerInjekt() }

    private fun newScope() = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun summary(sourceId: Long, url: String, title: String): MangaSummary = MangaSummary(
        sourceId = sourceId.toString(),
        url = url,
        title = title,
    )

    private suspend fun insertFavorite(data: ShioriDataLayer, sourceId: Long, url: String, title: String) {
        data.mangaRepository.insertNetworkManga(
            listOf(summary(sourceId, url, title).toManga(sourceId).copy(favorite = true, dateAdded = 1_000L)),
            updateInfo = false,
        )
    }

    /**
     * A host with one installed source (`100`) and three scripted outcomes:
     *  - `gone://` -> 404 (manga removed from the source);
     *  - `net://`  -> connection error;
     *  - everything else succeeds with no chapters.
     * A manga on source `200` uses a source that is not installed at all.
     */
    private class ScriptedHost : SourceHostApi {
        override suspend fun start(): HostInfo = hostInfo()

        override suspend fun hostInfo(): HostInfo = HostInfo(1, "fake", "fake", "", 0, false, ".")

        override suspend fun listSources(): List<SourceDto> = listOf(
            SourceDto(
                id = "100",
                name = "测试源",
                displayName = "测试源 · 显示名",
                lang = "zh",
                supportsLatest = true,
                contentWarning = "",
                isConfigurable = false,
                iconUrl = null,
                extensionName = "测试扩展",
                extensionPackage = "test.extension",
                extensionVersion = "1.0.0",
            ),
        )

        override suspend fun popular(sourceId: String, page: Int): MangaPageDto =
            throw UnsupportedOperationException()

        override suspend fun latest(sourceId: String, page: Int): MangaPageDto =
            throw UnsupportedOperationException()

        override suspend fun search(sourceId: String, query: String, filters: Any?, page: Int): MangaPageDto =
            throw UnsupportedOperationException()

        override suspend fun mangaDetails(sourceId: String, url: String): MangaDto {
            when {
                url.startsWith("gone://") ->
                    throw SourceHostException("manga not found on source (HTTP 404)")

                url.startsWith("net://") ->
                    throw SourceHostException("connect to host failed: timeout")

                else -> return MangaDto(
                    id = url.hashCode(),
                    sourceId = sourceId,
                    url = url,
                    title = "ok",
                    artist = null,
                    author = null,
                    description = null,
                    genre = emptyList(),
                    status = "ONGOING",
                    thumbnailUrl = null,
                    initialized = true,
                    updateStrategy = null,
                )
            }
        }

        override suspend fun chapterList(sourceId: String, mangaUrl: String): List<ChapterDto> = emptyList()

        override suspend fun pageList(sourceId: String, chapterUrl: String): List<PageDto> =
            emptyList()

        override suspend fun fetchImage(sourceId: String, pageUrl: String): ImagePayload =
            throw UnsupportedOperationException()

        override fun close() = Unit
    }

    @Test
    fun `failed check writes source name and reason and survives a restart`(@TempDir dir: File) =
        runBlocking {
            var data = openData(dir)
            val scope = newScope()
            try {
                insertFavorite(data, 100, "gone://a", "已下架作品")
                insertFavorite(data, 100, "net://b", "网络失败作品")
                insertFavorite(data, 200, "https://ex.test/c", "源缺失作品")
                insertFavorite(data, 100, "https://ex.test/ok", "正常作品")

                val host = ScriptedHost()
                val outcome = SqlLibraryUpdateRunner(data, host).checkLibrary()
                assertEquals(4, outcome.mangaChecked)
                // `failed` counts FAILED + MANGA_GONE (upstream `LibraryUpdateReport`), skipped is
                // the uninstalled source.
                assertEquals(2, outcome.failed)
                assertEquals(1, outcome.skipped, "uninstalled source is skipped")

                val store = SqlLibraryUpdateErrorStore(data, host, scope)
                store.refresh()
                val failures = store.errors.value
                assertEquals(3, failures.size)

                val byTitle = failures.associateBy { it.mangaTitle }
                assertEquals(
                    LibraryUpdateFailureReason.MANGA_GONE,
                    byTitle.getValue("已下架作品").reason,
                )
                assertEquals(
                    LibraryUpdateFailureReason.NETWORK,
                    byTitle.getValue("网络失败作品").reason,
                )
                assertEquals(
                    LibraryUpdateFailureReason.SOURCE_UNAVAILABLE,
                    byTitle.getValue("源缺失作品").reason,
                )
                // Source name comes from the host's `displayName`.
                assertEquals("测试源 · 显示名", byTitle.getValue("已下架作品").sourceName)
                // An uninstalled source cannot be resolved; the numeric id is shown instead of hiding it.
                assertEquals("200", byTitle.getValue("源缺失作品").sourceName)
                assertTrue(
                    byTitle.getValue("网络失败作品").message.startsWith("网络错误"),
                    "message should carry the reason prefix: ${byTitle.getValue("网络失败作品").message}",
                )
                assertTrue(byTitle.getValue("已下架作品").detail.contains("404"))
                // The manga row is still reachable, so tapping the row can open its detail screen.
                assertEquals("gone://a", byTitle.getValue("已下架作品").mangaUrl)
            } finally {
                scope.cancel()
                data.close()
            }

            // New process: the failure rows are still there.
            data = openData(dir)
            val reopenedScope = newScope()
            try {
                val store = SqlLibraryUpdateErrorStore(data, ScriptedHost(), reopenedScope)
                store.refresh()
                assertEquals(3, store.errors.value.size)
            } finally {
                reopenedScope.cancel()
                data.close()
            }
        }

    @Test
    fun `successful recheck clears the stale error and deletes work`(@TempDir dir: File) = runBlocking {
        val data = openData(dir)
        val scope = newScope()
        try {
            insertFavorite(data, 100, "net://b", "时好时坏作品")
            val host = ScriptedHost()
            val mangaId = data.mangaRepository
                .getMangaByUrlAndSourceId("net://b", 100L)!!
                .id

            // Seed a stale error (as if a previous check failed).
            val messageId = data.libraryUpdateErrorMessageRepository.insert(
                LibraryUpdateErrorMessage(-1, "网络错误：旧的失败"),
            )
            data.libraryUpdateErrorRepository.upsert(
                LibraryUpdateError(id = -1, mangaId = mangaId, messageId = messageId),
            )
            val store = SqlLibraryUpdateErrorStore(data, host, scope)
            store.refresh()
            assertEquals(1, store.errors.value.size)

            // Same URL, host no longer fails -> the error row must disappear.
            val healedHost = object : SourceHostApi by host {
                override suspend fun mangaDetails(sourceId: String, url: String): MangaDto =
                    ScriptedHost().mangaDetails("100", "https://ex.test/healed")
            }
            SqlLibraryUpdateRunner(data, healedHost).checkLibrary()
            store.refresh()
            assertTrue(store.errors.value.isEmpty(), "a successful re-check clears the old error")
            assertTrue(data.libraryUpdateErrorRepository.getAll().isEmpty())

            // Delete / clear are real repository deletes.
            val secondMessage = data.libraryUpdateErrorMessageRepository.insert(
                LibraryUpdateErrorMessage(-1, "源不可用：手动播种"),
            )
            data.libraryUpdateErrorRepository.upsert(
                LibraryUpdateError(id = -1, mangaId = mangaId, messageId = secondMessage),
            )
            store.refresh()
            val errorId = store.errors.value.single().errorId
            store.delete(listOf(errorId))
            assertTrue(store.errors.value.isEmpty())
            assertNull(data.libraryUpdateErrorRepository.getAll().firstOrNull())

            val thirdMessage = data.libraryUpdateErrorMessageRepository.insert(
                LibraryUpdateErrorMessage(-1, "网络错误：清空测试"),
            )
            data.libraryUpdateErrorRepository.upsert(
                LibraryUpdateError(id = -1, mangaId = mangaId, messageId = thirdMessage),
            )
            store.refresh()
            assertEquals(1, store.errors.value.size)
            store.clear()
            assertTrue(store.errors.value.isEmpty())
        } finally {
            scope.cancel()
            data.close()
        }
    }
}
