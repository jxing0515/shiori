package app.shiori.desktop.e2e

import app.shiori.sourcehost.api.SourceHostException
import app.shiori.sourcehost.ipc.RemoteSourceHost
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * T6R host lifecycle tests (JUnit 5, no network).
 *
 * They exercise the real out-of-process host: `:desktop:test` depends on
 * `:source-host-native:hostDist` and passes `-Dshiori.hostDist=...`.
 *
 * Covered:
 *  1. the UI classpath contains no Android/Suwayomi/host classes at all;
 *  2. the host starts, lists sources, and survives being killed externally: the next call reports
 *     "扩展宿主已断开 … 自动重启" while the UI process keeps running, and the call after that
 *     restarts the host and succeeds;
 *  3. a caller-supplied data dir captures all host state while the platform
 *     `%LOCALAPPDATA%\Tachidesk` directory keeps its exact file list (no new files);
 *  4. a missing host runtime produces a clear, actionable error (UI degradation).
 */
class HostProcessTest {

    private val hostDist: Path = Paths.get(
        System.getProperty("shiori.hostDist")
            ?: error("shiori.hostDist is not set; run via :desktop:test"),
    ).toAbsolutePath()

    @Test
    fun uiClasspathHasNoAndroidSuwayomiOrExtensionClasses() {
        val loader = javaClass.classLoader
        listOf(
            "android/content/Context.class",
            "android/view/View.class",
            "xyz/nulldev/androidcompat/AndroidCompat.class",
            "xyz/nulldev/ts/config/ConfigManager.class",
            "suwayomi/tachidesk/MainKt.class",
            "eu/kanade/tachiyomi/extension/all/komga/Komga.class",
        ).forEach { resource ->
            assertNull(loader.getResource(resource), "$resource leaked onto the UI classpath")
        }
    }

    @Test
    fun hostSurvivesExternalKillAndRestarts(@TempDir dir: Path) = runBlocking {
        val host = RemoteSourceHost(
            dataDir = dir,
            extensionsDir = null,
            hostDist = hostDist,
            requestTimeoutMillis = 180_000,
        )
        try {
            val before = host.listSources()
            val pid = host.pidForTest()
            assertTrue(pid > 0, "host process should be running after the first call")
            assertEquals(RemoteSourceHost.Status.RUNNING, host.status.value)

            host.killForTest()

            val failure = runCatching { host.listSources() }.exceptionOrNull()
            assertTrue(
                failure is SourceHostException,
                "a killed host must surface as SourceHostException, got $failure",
            )
            val message = failure?.message.orEmpty()
            assertTrue(message.contains("已断开"), "message should say the host disconnected: $message")
            assertTrue(message.contains("重启"), "message should say the host will restart: $message")
            assertEquals(RemoteSourceHost.Status.DISCONNECTED, host.status.value)

            // The UI process is still alive (this test keeps running) and the next call restarts it.
            val after = host.listSources()
            assertEquals(before.size, after.size)
            assertNotEquals(pid, host.pidForTest(), "restart should spawn a new host process")
            assertEquals(RemoteSourceHost.Status.RUNNING, host.status.value)
            assertTrue(host.restartCount() >= 1)
        } finally {
            host.close()
        }
    }

    @Test
    fun customDataDirKeepsPlatformTachideskUntouched(@TempDir dir: Path) = runBlocking {
        val platform = platformSuwayomiDir()
        val before = snapshot(platform)

        val host = RemoteSourceHost(
            dataDir = dir,
            extensionsDir = null,
            hostDist = hostDist,
            requestTimeoutMillis = 180_000,
        )
        try {
            host.listSources()
        } finally {
            host.close()
        }

        val after = snapshot(platform)
        assertEquals(
            before, after,
            "platform Tachidesk directory must not gain files when the host data dir is redirected",
        )
        val hostData = dir.resolve("host")
        assertTrue(Files.isDirectory(hostData), "host data should live under the caller's data dir")
        assertTrue(
            Files.isDirectory(hostData.resolve("android-compat/appdata/files")) &&
                Files.isDirectory(hostData.resolve("android-compat/appdata/cache")),
            "expected AndroidCompat filesystem under $hostData, found: " +
                Files.walk(hostData).use { it.map { p -> hostData.relativize(p).toString() }.toList() },
        )
    }

    @Test
    fun missingHostRuntimeIsReportedClearly(@TempDir dir: Path) = runBlocking {
        val host = RemoteSourceHost(
            dataDir = dir,
            extensionsDir = null,
            hostDist = dir.resolve("does-not-exist"),
        )
        try {
            val failure = runCatching { host.listSources() }.exceptionOrNull()
            assertTrue(failure is SourceHostException, "expected SourceHostException, got $failure")
            val message = failure?.message.orEmpty()
            assertTrue(
                message.contains("扩展宿主不可用") && message.contains("classpath.txt"),
                "error should be actionable: $message",
            )
        } finally {
            host.close()
        }
    }

    private fun platformSuwayomiDir(): Path {
        val localAppData = System.getenv("LOCALAPPDATA")?.takeIf { it.isNotBlank() }
            ?: Paths.get(System.getProperty("user.home"), "AppData", "Local").toString()
        return Paths.get(localAppData, "Tachidesk")
    }

    private fun snapshot(root: Path): Map<String, String> {
        if (!Files.isDirectory(root)) return emptyMap()
        return Files.walk(root).use { stream ->
            stream.filter { Files.isRegularFile(it) }.toList().associate { file ->
                root.relativize(file).toString() to
                    "${Files.size(file)}|${Files.getLastModifiedTime(file).toMillis()}"
            }
        }
    }
}
