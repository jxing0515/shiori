package app.shiori.desktop.platform

import java.util.concurrent.TimeUnit

/**
 * T37 — the Windows accent colour behind the 动态 theme preset.
 *
 * Windows exposes the user's accent through the DWM registry value
 * `HKCU\Software\Microsoft\Windows\CurrentVersion\DWM\ColorizationColor` (AARRGGBB, alpha often
 * `0xC4`). There is no JVM API for it, so this reads it once with `reg query` and keeps the result
 * for the process lifetime (the app reads it while building the first frame; spawning a process per
 * frame would be absurd).
 *
 * Failure is a valid answer, not an exception: a missing value, a non-Windows OS, a locked-down
 * `reg.exe` or a parse error all return `null`, and `ShioriTheme` then falls back to the DEFAULT
 * palette — the 外观 page says so instead of showing an invented "dynamic" colour.
 */
object WindowsAccent {

    @Volatile
    private var cached: Long? = null

    @Volatile
    private var loaded = false

    /** Opaque ARGB (`0xFFRRGGBB`), or `null` when the platform has no accent to report. */
    fun read(): Long? {
        if (loaded) return cached
        synchronized(this) {
            if (!loaded) {
                cached = detect()
                loaded = true
            }
        }
        return cached
    }

    private fun detect(): Long? {
        val os = System.getProperty("os.name").orEmpty()
        if (!os.contains("windows", ignoreCase = true)) return null
        return runCatching {
            val process = ProcessBuilder(
                "reg.exe",
                "query",
                "HKCU\\Software\\Microsoft\\Windows\\DWM",
                "/v",
                "ColorizationColor",
            )
                .redirectErrorStream(true)
                .start()
            val output = process.inputStream.bufferedReader().use { it.readText() }
            process.waitFor(3, TimeUnit.SECONDS)
            if (process.isAlive) process.destroy()
            parseColorizationColor(output)
        }.getOrNull()
    }

    /**
     * Parses the `reg query` output, e.g. `    ColorizationColor    REG_DWORD    0xc42b2b2b`.
     *
     * The value is AARRGGBB, so the alpha byte is dropped and the result forced opaque. A zero RGB
     * (the "no accent" case) returns `null`.
     */
    fun parseColorizationColor(output: String): Long? {
        val match = Regex("""ColorizationColor\s+REG_DWORD\s+0x([0-9a-fA-F]{1,8})""")
            .find(output) ?: return null
        val value = match.groupValues[1].toLongOrNull(16) ?: return null
        val rgb = value and 0x00FFFFFFL
        if (rgb == 0L) return null
        return rgb or 0xFF000000L
    }
}
