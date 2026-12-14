package app.shiori.desktop.platform

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * T37 — the 动态 theme's system-accent source.
 *
 * `reg query` output is the only thing this can test deterministically (the real value depends on
 * the user's Windows theme), so the parser is checked against real `reg` output shapes, and
 * [WindowsAccent.read] is only required to be opaque-or-null rather than a specific colour.
 */
class WindowsAccentTest {

    @Test
    fun parsesARealRegQueryResult() {
        val output = """

HKEY_CURRENT_USER\Software\Microsoft\Windows\DWM
    ColorizationColor    REG_DWORD    0xc40078d4
""".trimIndent()
        // 0xC4 alpha is dropped, the RGB stays, the result is forced opaque.
        assertEquals(0xFF0078D4L, WindowsAccent.parseColorizationColor(output))
    }

    @Test
    fun parsesLowercaseAndPaddedValues() {
        assertEquals(
            0xFF2B2B2BL,
            WindowsAccent.parseColorizationColor(
                "HKEY_CURRENT_USER\\Software\\Microsoft\\Windows\\DWM\r\n" +
                    "    ColorizationColor    REG_DWORD    0x2b2b2b\r\n",
            ),
        )
    }

    @Test
    fun aBlackOrMissingAccentFallsBackToNull() {
        assertNull(
            WindowsAccent.parseColorizationColor(
                "    ColorizationColor    REG_DWORD    0xc4000000",
            ),
        )
        assertNull(WindowsAccent.parseColorizationColor("ColorizationColor    REG_DWORD    0xzz"))
        assertNull(WindowsAccent.parseColorizationColor(""))
        assertNull(WindowsAccent.parseColorizationColor("ERROR: The system was unable to find the specified registry key or value."))
    }

    @Test
    fun readReturnsAnOpaqueColourOrNull() {
        val accent = WindowsAccent.read()
        if (accent != null) {
            assertEquals(0xFF, (accent ushr 24) and 0xFF, "accent must be opaque")
            assertTrue(accent and 0x00FFFFFFL != 0L, "a zero RGB would have been rejected")
        }
        // Cached: the second call must not spawn another process and must agree.
        assertEquals(accent, WindowsAccent.read())
    }
}
