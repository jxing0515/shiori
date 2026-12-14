package app.shiori.sourcehost.native

import java.io.File

/**
 * Diagnostic entry point for the host's on-disk locations.
 *
 * Used by T6R to prove that AndroidCompat's data directories can be redirected into a
 * caller-supplied root before the extension host boots (the default is AppDirs ->
 * `%LOCALAPPDATA%\Tachidesk`, which is exactly what a portable package must not touch).
 *
 *   ./gradlew :source-host-native:hostPathsProbe -PhostDataDir=<dir>
 *
 * It prints the resolved paths and writes one SharedPreferences value so the actual prefs file
 * can be located; the acceptance script asserts that the platform Tachidesk directory is
 * untouched.
 */
fun main(args: Array<String>) {
    val root = args.firstOrNull()?.takeIf { it.isNotBlank() }
        ?: System.getenv("SHIORI_HOST_DATA_DIR")?.takeIf { it.isNotBlank() }
        ?: error("usage: hostPathsProbe <data-root>")

    // The documented override for xyz.nulldev.ts.config.ApplicationRootDir: the function is
    // `System.getProperty("suwayomi.tachidesk.config.server.rootDir", AppDirs("Tachidesk")...)`.
    System.setProperty("suwayomi.tachidesk.config.server.rootDir", root)

    val runtime = AndroidCompatRuntime()
    runtime.start()

    val context = runtime.context
    println("hostRoot=$root")
    println("filesDir=${context.filesDir}")
    println("cacheDir=${context.cacheDir}")

    val prefs = context.getSharedPreferences("shiori-paths-probe", 0)
    prefs.edit().putString("probe", "ok").apply()
    println("prefsWritten=true")

    // Locate the actual preferences file by walking the expected Android layout under the root.
    val candidates = sequenceOf(File(root), File(root, "host")).flatMap { base ->
        base.walkTopDown().filter { it.isFile && it.name == "shiori-paths-probe.xml" }
    }.toList()
    candidates.forEach { println("prefsFile=${it.absolutePath}") }
    println("probeDone=true")
}
