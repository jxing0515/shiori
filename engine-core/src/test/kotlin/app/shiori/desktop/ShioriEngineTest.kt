package app.shiori.desktop

import app.shiori.sourcehost.api.ChapterDto
import app.shiori.sourcehost.api.HostInfo
import app.shiori.sourcehost.api.ImagePayload
import app.shiori.sourcehost.api.MangaDto
import app.shiori.sourcehost.api.MangaPageDto
import app.shiori.sourcehost.api.PageDto
import app.shiori.sourcehost.api.SourceDto
import app.shiori.sourcehost.api.SourceHostApi
import app.shiori.sourcehost.ipc.RemoteSourceHost
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

/**
 * T43 — the engine can be built **without a UI on the classpath**, and with an injected
 * [SourceHostApi] it must not launch the out-of-process host or touch the network.
 *
 * This test lives in `:engine-core`, whose test runtime classpath has no Compose / `:ui-shiori`
 * (the module does not depend on them). Merely compiling and running this file is part of the
 * evidence for "引擎能在不加载任何界面代码的 JVM 里被构造"; the assertions below cover the
 * injection contract documented in `docs/tasks/T43-engine-core.md`:
 *
 *  - the supplied host is the engine's host, byte for byte (no wrapping, no RemoteSourceHost);
 *  - building the graph performs **zero** host calls (the fake throws if anything calls it), so
 *    no child JVM is spawned and no image/network fetch happens;
 *  - the data directory is the injected one (created on demand), and the downloads root lives
 *    under it;
 *  - the graph is fully wired (the settings store answers through the persisted preferences, the
 *    scheduler defaults to off), and `close()` can be called twice.
 */
class ShioriEngineTest {

    @Test
    fun `injected host is used as-is and building the graph makes no host call`(@TempDir dir: File) {
        val dataDir = dir.resolve("data").toPath()
        val extensionsDir = dir.resolve("extensions")
        Files.createDirectories(extensionsDir.toPath())
        val fake = ThrowingHost()

        val engine = ShioriEngine.start(
            dataDir = dataDir,
            host = fake,
            extensionsDir = extensionsDir.toPath(),
        )
        try {
            assertSame(fake, engine.host, "the injected SourceHostApi must not be wrapped or replaced")
            assertSame(fake, engine.sourceHost)
            assertFalse(engine.host is RemoteSourceHost, "an injected host must not be a RemoteSourceHost")
            assertEquals(
                0,
                fake.calls.get(),
                "building the engine must not talk to the host, so no child JVM and no network",
            )
            assertEquals(
                dataDir.toFile().absoluteFile,
                engine.dataDir.absoluteFile,
                "the engine reports the injected data dir",
            )
            assertEquals(
                extensionsDir.toPath().toAbsolutePath().normalize(),
                engine.extensions.directory,
                "an explicit extensions dir is used without probing the platform directory",
            )
            assertTrue(
                engine.buildInfo.dataDirectory.startsWith(engine.dataDir.toString()),
                "the About screen must name the engine's effective data dir, not the process default",
            )
        } finally {
            engine.close()
        }
    }

    @Test
    fun `the graph is wired offline - settings answer from the data dir, schedule defaults to off`(
        @TempDir dir: File,
    ) {
        val fake = ThrowingHost()
        val engine = ShioriEngine.start(
            dataDir = dir.resolve("data").toPath(),
            host = fake,
            extensionsDir = dir.resolve("extensions").toPath(),
        )
        try {
            // The settings store is the SQLDelight/preferences-backed one, not a no-op fallback.
            assertNotNull(engine.settingsStore.settings.value)
            assertEquals(
                listOf(12, 24, 48, 72, 168),
                engine.settingsStore.intervalHoursOptions,
                "the 定时更新 interval options come from the engine store",
            )
            assertFalse(
                engine.settingsStore.scheduledUpdateState.value.enabled,
                "T12 default: the periodic update check is off, so no scheduler run is planned",
            )
            assertEquals(null, engine.settingsStore.scheduledUpdateState.value.nextRunAt)

            // The download root is created under the injected data dir (never under %APPDATA%).
            assertTrue(
                File(engine.dataDir, DataLocator.DOWNLOADS_DIR_NAME).isDirectory,
                "downloads root must live under the engine's data dir",
            )
            assertEquals(0, fake.calls.get(), "reading settings/schedule must not reach the host")
        } finally {
            engine.close()
        }
    }

    @Test
    fun `close is idempotent`(@TempDir dir: File) {
        val engine = ShioriEngine.start(
            dataDir = dir.resolve("data").toPath(),
            host = ThrowingHost(),
            extensionsDir = dir.resolve("extensions").toPath(),
        )
        engine.close()
        engine.close()
    }

    /**
     * A [SourceHostApi] that records and fails every call. The engine is expected to make **no**
     * call while being constructed, so any call means the injected host was bypassed (e.g. a
     * `RemoteSourceHost` was created and used instead) — fail loudly instead of going to the
     * network in a unit test.
     */
    private class ThrowingHost : SourceHostApi {
        val calls = AtomicInteger()

        private fun fail(what: String): Nothing {
            calls.incrementAndGet()
            throw AssertionError("host.$what must not be called while building/using the engine offline")
        }

        override suspend fun start(): HostInfo = fail("start")
        override suspend fun hostInfo(): HostInfo = fail("hostInfo")
        override suspend fun listSources(): List<SourceDto> = fail("listSources")
        override suspend fun popular(sourceId: String, page: Int): MangaPageDto = fail("popular")
        override suspend fun latest(sourceId: String, page: Int): MangaPageDto = fail("latest")
        override suspend fun search(sourceId: String, query: String, filters: Any?, page: Int): MangaPageDto =
            fail("search")

        override suspend fun mangaDetails(sourceId: String, url: String): MangaDto = fail("mangaDetails")
        override suspend fun chapterList(sourceId: String, mangaUrl: String): List<ChapterDto> =
            fail("chapterList")

        override suspend fun pageList(sourceId: String, chapterUrl: String): List<PageDto> = fail("pageList")
        override suspend fun fetchImage(sourceId: String, pageUrl: String): ImagePayload = fail("fetchImage")

        override fun close() = Unit
    }
}
