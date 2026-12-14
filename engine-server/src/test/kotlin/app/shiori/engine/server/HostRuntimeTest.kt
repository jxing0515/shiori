package app.shiori.engine.server

import app.shiori.sourcehost.api.SourceHostException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

/**
 * T52 — the host-runtime locator contract of `--host native`.
 *
 * The acceptance is about precedence and honesty, not about a particular path: a
 * `-Dshiori.hostDist`/`SHIORI_HOST_DIST` value that is wrong must fail loudly (never "try the
 * next candidate", never "fall back to the fixture"), and a missing runtime must produce a
 * message that names the three inputs and the Gradle task that fixes it.
 */
class HostRuntimeTest {

    @TempDir
    lateinit var tempDir: File

    @Test
    fun `the system property wins over the environment variable`() {
        val fromProperty = hostDist("prop")
        val fromEnvironment = hostDist("env")
        val neverCalled = { error("已通过系统属性指定宿主时不应再自动发现") }

        val resolved = HostRuntime.resolve(
            property = fromProperty.toString(),
            environment = fromEnvironment.toString(),
            discovery = neverCalled,
        )

        assertEquals(normalized(fromProperty), resolved.directory)
        assertEquals(HostRuntime.Origin.SYSTEM_PROPERTY, resolved.origin)
    }

    @Test
    fun `the environment variable is used when the system property is blank`() {
        val fromEnvironment = hostDist("env")

        val resolved = HostRuntime.resolve(
            property = "   ",
            environment = fromEnvironment.toString(),
            discovery = { error("环境变量有效时不应再自动发现") },
        )

        assertEquals(normalized(fromEnvironment), resolved.directory)
        assertEquals(HostRuntime.Origin.ENVIRONMENT, resolved.origin)
    }

    @Test
    fun `auto discovery is used only when neither input is set`() {
        val discovered = hostDist("discovered")

        val resolved = HostRuntime.resolve(
            property = null,
            environment = null,
            discovery = { discovered },
        )

        assertEquals(normalized(discovered), resolved.directory)
        assertEquals(HostRuntime.Origin.DISCOVERY, resolved.origin)
    }

    @Test
    fun `an invalid system property fails instead of falling through to the environment`() {
        val empty = Files.createDirectories(tempDir.toPath().resolve("empty-prop"))
        val validEnvironment = hostDist("env")

        val error = assertThrows(SourceHostException::class.java) {
            HostRuntime.resolve(
                property = empty.toString(),
                environment = validEnvironment.toString(),
                discovery = { error("显式属性无效时不能悄悄改用自动发现") },
            )
        }

        val message = error.message.orEmpty()
        assertTrue(message.contains(HostRuntime.HOST_DIST_PROPERTY), message)
        assertTrue(message.contains("classpath.txt"), message)
        assertTrue(message.contains(HostRuntime.buildCommand()), message)
        assertTrue(message.contains("不会静默退回 --host-fixture"), message)
    }

    @Test
    fun `an invalid environment variable fails instead of being skipped`() {
        val empty = Files.createDirectories(tempDir.toPath().resolve("empty-env"))

        val error = assertThrows(SourceHostException::class.java) {
            HostRuntime.resolve(
                property = null,
                environment = empty.toString(),
                discovery = { error("显式环境变量无效时不能悄悄改用自动发现") },
            )
        }

        val message = error.message.orEmpty()
        assertTrue(message.contains(HostRuntime.HOST_DIST_ENV), message)
        assertTrue(message.contains("classpath.txt"), message)
    }

    @Test
    fun `a missing runtime names all three inputs and the build task`() {
        val error = assertThrows(SourceHostException::class.java) {
            HostRuntime.resolve(
                property = null,
                environment = null,
                discovery = { throw SourceHostException("已查找：A；B；C") },
            )
        }

        val message = error.message.orEmpty()
        assertTrue(message.contains("--host native"), message)
        assertTrue(message.contains("-D${HostRuntime.HOST_DIST_PROPERTY}"), message)
        assertTrue(message.contains(HostRuntime.HOST_DIST_ENV), message)
        assertTrue(message.contains("自动发现"), message)
        assertTrue(message.contains(HostRuntime.HOST_DIST_TASK), message)
        assertTrue(message.contains(HostRuntime.buildCommand()), message)
        assertTrue(message.contains("已查找：A；B；C"), "自动发现的细节要保留：$message")
        assertTrue(message.contains("不会静默退回 --host-fixture"), message)
        assertFalse(message.contains("FixtureSourceHost"), "错误信息不能暗示会使用夹具")
    }

    @Test
    fun `prepare publishes the resolved directory as the shared system property`() {
        val dist = hostDist("published")
        val previous = System.getProperty(HostRuntime.HOST_DIST_PROPERTY)
        try {
            System.setProperty(HostRuntime.HOST_DIST_PROPERTY, dist.toString())
            val resolved = HostRuntime.prepare()

            assertEquals(normalized(dist), resolved.directory)
            assertEquals(
                resolved.directory.toString(),
                System.getProperty(HostRuntime.HOST_DIST_PROPERTY),
                "RemoteSourceHost 通过这个属性拿到同一份运行时",
            )
        } finally {
            if (previous == null) System.clearProperty(HostRuntime.HOST_DIST_PROPERTY)
            else System.setProperty(HostRuntime.HOST_DIST_PROPERTY, previous)
        }
    }

    /** A directory that satisfies the runtime contract (only `classpath.txt` is checked). */
    private fun hostDist(name: String): Path {
        val dir = Files.createDirectories(tempDir.toPath().resolve(name))
        Files.writeString(dir.resolve("classpath.txt"), "lib/host.jar\nlib/suwayomi.jar\n")
        return dir
    }

    private fun normalized(path: Path): Path = path.toAbsolutePath().normalize()
}
