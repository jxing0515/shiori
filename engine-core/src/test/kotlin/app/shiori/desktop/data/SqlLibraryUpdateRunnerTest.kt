package app.shiori.desktop.data

import app.shiori.desktop.reader.toManga
import app.shiori.desktop.settings.ScheduledUpdateSettings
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
import app.shiori.ui.model.LibraryUpdateOutcome
import app.shiori.ui.model.MangaSummary
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.core.common.preference.JvmPreferenceStore
import tachiyomi.data.ShioriDataLayer
import java.io.File
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

/**
 * T42 — the shared piece between manual and scheduled checks: [SqlLibraryUpdateRunner].
 *
 *  - manual "检查更新" and a scheduled tick call the same runner, so the runner must single-flight
 *    them (one pass over the sources, both callers get the same result);
 *  - failures written by a scheduled check must land in T26's `library_update_error` /
 *    `library_update_error_message` tables and be visible in 更新失败列表.
 *
 * Real SQLDelight database + real runner; only the extension host is fake. The scheduler's clock
 * is a plain lambda, so no real interval is ever waited for.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SqlLibraryUpdateRunnerTest {

    // --- mutual exclusion ---------------------------------------------------------------------

    @Test
    fun `concurrent checks share one run instead of overlapping`(@TempDir dir: File) = runBlocking {
        val data = openData(dir)
        try {
            seedFavorite(data, url = "https://ex.test/one", title = "并发作品")
            val host = BlockingHost()
            val runner = SqlLibraryUpdateRunner(data, host)
            val outcomes = Collections.synchronizedList(mutableListOf<LibraryUpdateOutcome>())

            val scheduled = launch(Dispatchers.Default) { outcomes.add(runner.checkLibrary()) }
            withTimeout(10_000) { host.entered.await() }

            // UNDISPATCHED: the manual caller reaches the runner and suspends on the in-flight
            // result before this line returns, so the assertions below cannot race.
            val manual = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                outcomes.add(runner.checkLibrary())
            }

            host.release.complete(Unit)
            scheduled.join()
            manual.join()

            assertEquals(1, host.mangaDetailsCalls.get(), "the manual check joined the running one")
            assertEquals(1, host.maxConcurrentDetails, "checks must never overlap at the source")
            assertEquals(2, outcomes.size)
            assertEquals(outcomes[0], outcomes[1], "both callers receive the same result")
        } finally {
            data.close()
        }
    }

    @Test
    fun `a manual check during a scheduled tick joins it without a second source pass`(@TempDir dir: File) = runBlocking {
        val data = openData(dir)
        val schedulerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            seedFavorite(data, url = "https://ex.test/one", title = "并发作品")
            val host = BlockingHost()
            val runner = SqlLibraryUpdateRunner(data, host)
            val settings = ScheduledUpdateSettings(JvmPreferenceStore(File(dir, "config/preferences.json")))
                .apply {
                    setEnabled(true) // the default is off (aligned with Komikku's "never")
                    setIntervalHours(1)
                    saveNextRunAt(1L) // overdue at the fake clock -> the scheduled tick runs now
                }
            val scheduler = LibraryUpdateScheduler(
                settings = settings,
                runner = runner,
                scope = schedulerScope,
                clock = { 1_000L },
                startupDelayMillis = 60_000L,
            )
            try {
                scheduler.start()
                withTimeout(10_000) { host.entered.await() } // the scheduled tick owns the check

                val manualOutcome = CompletableDeferred<LibraryUpdateOutcome>()
                // UNDISPATCHED: the manual caller joins the in-flight check before returning.
                launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                    manualOutcome.complete(runner.checkLibrary())
                }

                host.release.complete(Unit)
                withTimeout(10_000) { manualOutcome.await() }

                assertEquals(1, host.mangaDetailsCalls.get(), "manual + scheduled must share one pass")
                assertEquals(1, host.maxConcurrentDetails, "they must never run at the same time")
            } finally {
                scheduler.stop()
            }
        } finally {
            schedulerScope.cancel()
            data.close()
        }
    }

    // --- default off -------------------------------------------------------------------------

    @Test
    fun `default disabled schedule never calls the source host`(@TempDir dir: File) = runTest {
        val data = openData(dir)
        try {
            seedFavorite(data, url = "https://ex.test/one", title = "未开启作品")
            val host = CountingHost()
            val runner = SqlLibraryUpdateRunner(data, host)
            val settings = ScheduledUpdateSettings(JvmPreferenceStore(File(dir, "config/preferences.json")))
            assertEquals(false, settings.snapshot().enabled, "the default must be off (Komikku: never)")

            val scheduler = LibraryUpdateScheduler(
                settings = settings,
                runner = runner,
                scope = backgroundScope,
                clock = { testScheduler.currentTime },
                startupDelayMillis = 60_000L,
            )
            scheduler.start()
            runCurrent()

            // Two days of virtual time: an enabled schedule would have made the runner ask the
            // host for sources at least twice. The default-off schedule must not even do that.
            advanceTimeBy(48 * 60 * 60_000L)
            runCurrent()

            assertEquals(0L, settings.snapshot().nextRunAt, "nothing may be scheduled by default")
            assertEquals(0L, settings.snapshot().lastRunAt)
            assertEquals(0, host.listSourcesCalls.get(), "the source host must never be called")

            scheduler.stop()
        } finally {
            data.close()
        }
    }

    // --- failure persistence ------------------------------------------------------------------

    @Test
    fun `a scheduled check records its failures in the library update error tables`(@TempDir dir: File) = runBlocking {
        val data = openData(dir)
        val schedulerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val storeScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            seedFavorite(data, url = "https://ex.test/fail", title = "失败作品")
            val host = FailingHost()
            val runner = SqlLibraryUpdateRunner(data, host)
            val settings = ScheduledUpdateSettings(JvmPreferenceStore(File(dir, "config/preferences.json")))
                .apply {
                    setEnabled(true) // the default is off (aligned with Komikku's "never")
                    setIntervalHours(1)
                    saveNextRunAt(1L) // already overdue at the fake clock below -> runs immediately
                }
            val now = 1_000L
            val scheduler = LibraryUpdateScheduler(
                settings = settings,
                runner = runner,
                scope = schedulerScope,
                clock = { now },
                startupDelayMillis = 60_000L,
            )
            try {
                scheduler.start()
                withTimeout(15_000) {
                    while (data.libraryUpdateErrorRepository.getAll().isEmpty()) delay(10)
                }

                // T26 storage, not a second failure store.
                assertEquals(1, data.libraryUpdateErrorRepository.getAll().size)
                val storedMessage = data.libraryUpdateErrorMessageRepository.getAll().single().message
                assertTrue(
                    storedMessage.startsWith(LibraryUpdateFailureReason.NETWORK.label),
                    "the scheduled failure is classified and stored: $storedMessage",
                )

                // ... and the same row is what 更新失败列表 shows.
                val store = SqlLibraryUpdateErrorStore(data, host, storeScope)
                store.refresh()
                val failure = store.errors.value.single()
                assertEquals("失败作品", failure.mangaTitle)
                assertEquals(LibraryUpdateFailureReason.NETWORK, failure.reason)
                assertEquals("https://ex.test/fail", failure.mangaUrl)

                // The scheduler persisted the next run so a restart continues instead of resetting.
                assertEquals(now, settings.snapshot().lastRunAt)
                assertEquals(now + 3_600_000L, settings.snapshot().nextRunAt)
            } finally {
                scheduler.stop()
            }
        } finally {
            storeScope.cancel()
            schedulerScope.cancel()
            data.close()
        }
    }

    // --- fixtures -----------------------------------------------------------------------------

    private fun openData(dir: File): ShioriDataLayer =
        ShioriDataLayer.open(dir).also { it.registerInjekt() }

    private suspend fun seedFavorite(data: ShioriDataLayer, url: String, title: String) {
        val summary = MangaSummary(sourceId = SOURCE.id, url = url, title = title)
        data.mangaRepository.insertNetworkManga(
            listOf(summary.toManga(SOURCE_KEY).copy(favorite = true, dateAdded = 1_000L)),
            updateInfo = false,
        )
    }

    /** Blocks inside `mangaDetails` until [release], tracking how many calls overlap. */
    private class BlockingHost : SourceHostApi {
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val mangaDetailsCalls = AtomicInteger()
        private val concurrentDetails = AtomicInteger()

        @Volatile
        var maxConcurrentDetails: Int = 0

        override suspend fun start(): HostInfo = hostInfo()

        override suspend fun hostInfo(): HostInfo = HostInfo(1, "fake", "fake", "", 0, false, ".")

        override suspend fun listSources(): List<SourceDto> = listOf(SOURCE)

        override suspend fun popular(sourceId: String, page: Int): MangaPageDto =
            throw UnsupportedOperationException()

        override suspend fun latest(sourceId: String, page: Int): MangaPageDto =
            throw UnsupportedOperationException()

        override suspend fun search(sourceId: String, query: String, filters: Any?, page: Int): MangaPageDto =
            throw UnsupportedOperationException()

        override suspend fun mangaDetails(sourceId: String, url: String): MangaDto {
            mangaDetailsCalls.incrementAndGet()
            val running = concurrentDetails.incrementAndGet()
            maxConcurrentDetails = maxOf(maxConcurrentDetails, running)
            entered.complete(Unit)
            try {
                release.await()
            } finally {
                concurrentDetails.decrementAndGet()
            }
            return MANGA_DTO
        }

        override suspend fun chapterList(sourceId: String, mangaUrl: String): List<ChapterDto> = emptyList()

        override suspend fun pageList(sourceId: String, chapterUrl: String): List<PageDto> = emptyList()

        override suspend fun fetchImage(sourceId: String, pageUrl: String): ImagePayload =
            throw UnsupportedOperationException()

        override fun close() = Unit
    }

    /** Counts host calls so a test can prove a default-off schedule never reaches a source. */
    private class CountingHost : SourceHostApi {
        val listSourcesCalls = AtomicInteger()

        override suspend fun start(): HostInfo = hostInfo()

        override suspend fun hostInfo(): HostInfo = HostInfo(1, "fake", "fake", "", 0, false, ".")

        override suspend fun listSources(): List<SourceDto> {
            listSourcesCalls.incrementAndGet()
            return listOf(SOURCE)
        }

        override suspend fun popular(sourceId: String, page: Int): MangaPageDto =
            throw UnsupportedOperationException()

        override suspend fun latest(sourceId: String, page: Int): MangaPageDto =
            throw UnsupportedOperationException()

        override suspend fun search(sourceId: String, query: String, filters: Any?, page: Int): MangaPageDto =
            throw UnsupportedOperationException()

        override suspend fun mangaDetails(sourceId: String, url: String): MangaDto =
            throw UnsupportedOperationException()

        override suspend fun chapterList(sourceId: String, mangaUrl: String): List<ChapterDto> = emptyList()

        override suspend fun pageList(sourceId: String, chapterUrl: String): List<PageDto> = emptyList()

        override suspend fun fetchImage(sourceId: String, pageUrl: String): ImagePayload =
            throw UnsupportedOperationException()

        override fun close() = Unit
    }

    /** Every manga fails with a network-looking error. */
    private class FailingHost : SourceHostApi {        override suspend fun start(): HostInfo = hostInfo()

        override suspend fun hostInfo(): HostInfo = HostInfo(1, "fake", "fake", "", 0, false, ".")

        override suspend fun listSources(): List<SourceDto> = listOf(SOURCE)

        override suspend fun popular(sourceId: String, page: Int): MangaPageDto =
            throw UnsupportedOperationException()

        override suspend fun latest(sourceId: String, page: Int): MangaPageDto =
            throw UnsupportedOperationException()

        override suspend fun search(sourceId: String, query: String, filters: Any?, page: Int): MangaPageDto =
            throw UnsupportedOperationException()

        override suspend fun mangaDetails(sourceId: String, url: String): MangaDto =
            throw SourceHostException("connect timed out")

        override suspend fun chapterList(sourceId: String, mangaUrl: String): List<ChapterDto> = emptyList()

        override suspend fun pageList(sourceId: String, chapterUrl: String): List<PageDto> = emptyList()

        override suspend fun fetchImage(sourceId: String, pageUrl: String): ImagePayload =
            throw UnsupportedOperationException()

        override fun close() = Unit
    }

    private companion object {
        const val SOURCE_KEY = 100L

        val SOURCE = SourceDto(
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
        )

        val MANGA_DTO = MangaDto(
            id = 1,
            sourceId = "100",
            url = "https://ex.test/one",
            title = "并发作品",
            artist = null,
            author = "测试作者",
            description = null,
            genre = emptyList(),
            status = "ONGOING",
            thumbnailUrl = null,
            initialized = true,
            updateStrategy = "ALWAYS_UPDATE",
        )
    }
}

