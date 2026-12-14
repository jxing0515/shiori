package app.shiori.engine.server

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * T44 — the CLI contract of `EngineServerMain`, without starting a process.
 *
 * The acceptance asks for `--port 0` / `--token` / `--data-dir` / `--host-fixture`; that is only
 * true if malformed input fails loudly (exit code 2 in [EngineServerMain.run]) instead of silently
 * falling back to defaults.
 */
class EngineServerOptionsTest {

    @Test
    fun `defaults are an OS-chosen port, a generated token and no fixture`() {
        val options = EngineServerOptions.parse(emptyArray())

        assertEquals(0, options.port, "default port must be 0 so the OS picks a free one")
        assertEquals(32, options.token.length)
        assertTrue(options.token.all { it in "0123456789abcdef" }, "token must be 32 hex chars")
        assertNull(options.dataDir)
        assertFalse(options.hostFixture)
        assertFalse(options.help)
        assertNull(options.fixtureHostOrNull(), "only --host-fixture injects a fake host")
    }

    @Test
    fun `every parse generates a fresh token`() {
        val first = EngineServerOptions.parse(emptyArray()).token
        val second = EngineServerOptions.parse(emptyArray()).token
        assertNotEquals(first, second)
    }

    @Test
    fun `all documented options are parsed in both spaced and inline form`() {
        val spaced = EngineServerOptions.parse(
            arrayOf("--port", "8080", "--token", "secret", "--data-dir", "D:\\shiori-data", "--host-fixture"),
        )
        assertEquals(8080, spaced.port)
        assertEquals("secret", spaced.token)
        assertEquals("D:\\shiori-data", spaced.dataDir)
        assertTrue(spaced.hostFixture)
        assertTrue(spaced.fixtureHostOrNull() is FixtureSourceHost)

        val inline = EngineServerOptions.parse(
            arrayOf("--port=0", "--token=t", "--data-dir=/tmp/shiori", "--host-fixture=false"),
        )
        assertEquals(0, inline.port)
        assertEquals("t", inline.token)
        assertEquals("/tmp/shiori", inline.dataDir)
        assertFalse(inline.hostFixture)
        assertNull(inline.fixtureHostOrNull())
    }

    @Test
    fun `help is recognised without requiring other options`() {
        assertTrue(EngineServerOptions.parse(arrayOf("--help")).help)
        assertTrue(EngineServerOptions.parse(arrayOf("-h")).help)
    }

    // --- T52: host mode ---------------------------------------------------------------

    @Test
    fun `the default host is the real native host, not the fixture`() {
        val options = EngineServerOptions.parse(emptyArray())

        assertEquals(HostMode.NATIVE, options.host, "默认必须是真实宿主（Electron 要看到已安装扩展）")
        assertFalse(options.hostFixture, "默认不能启用夹具")
        assertNull(options.fixtureHostOrNull(), "默认不能注入假宿主")
    }

    @Test
    fun `--host selects native or fixture and --host-fixture stays supported`() {
        assertEquals(HostMode.NATIVE, EngineServerOptions.parse(arrayOf("--host", "native")).host)
        assertEquals(HostMode.FIXTURE, EngineServerOptions.parse(arrayOf("--host", "fixture")).host)
        assertEquals(HostMode.FIXTURE, EngineServerOptions.parse(arrayOf("--host=fixture")).host)
        assertEquals(HostMode.FIXTURE, EngineServerOptions.parse(arrayOf("--host=FIXTURE")).host)

        val legacy = EngineServerOptions.parse(arrayOf("--host-fixture"))
        assertEquals(HostMode.FIXTURE, legacy.host)
        assertTrue(legacy.hostFixture)
        assertTrue(legacy.fixtureHostOrNull() is FixtureSourceHost)

        // "=false" keeps the old flag semantics (= native) and is not a contradiction.
        assertEquals(HostMode.NATIVE, EngineServerOptions.parse(arrayOf("--host-fixture=false")).host)
        assertEquals(HostMode.NATIVE, EngineServerOptions.parse(arrayOf("--host", "native", "--host-fixture=false")).host)
    }

    @Test
    fun `host options reject unknown modes and contradictory values`() {
        val bad = assertThrows(OptionException::class.java) {
            EngineServerOptions.parse(arrayOf("--host", "real"))
        }
        assertTrue(bad.message!!.contains("--host"), bad.message)

        val missing = assertThrows(OptionException::class.java) {
            EngineServerOptions.parse(arrayOf("--host"))
        }
        assertTrue(missing.message!!.contains("--host"), missing.message)

        val conflict = assertThrows(OptionException::class.java) {
            EngineServerOptions.parse(arrayOf("--host", "native", "--host-fixture"))
        }
        assertTrue(conflict.message!!.contains("矛盾"), conflict.message)
    }

    @Test
    fun `usage documents the native default, hostDist lookup and the legacy flag`() {
        val usage = EngineServerOptions.usage()

        assertTrue(usage.contains("默认 native"), usage)
        assertTrue(usage.contains("SHIORI_HOST_DIST"), usage)
        assertTrue(usage.contains("shiori.hostDist"), usage)
        assertTrue(usage.contains("--host-fixture"), usage)
        assertTrue(usage.contains(HostRuntime.HOST_DIST_TASK), usage)
    }

    @Test
    fun `a malformed command line fails with a readable message`() {
        fun rejected(vararg args: String): OptionException =
            assertThrows(OptionException::class.java) { EngineServerOptions.parse(arrayOf(*args)) }

        val badPort = rejected("--port", "70000")
        assertTrue(badPort.message!!.contains("--port"))

        rejected("--port", "not-a-number")
        rejected("--token", " ")
        rejected("--token=")
        rejected("--data-dir")
        rejected("--host-fixture=maybe")
        rejected("--unknown-option")
        rejected("positional-value")
    }
}
