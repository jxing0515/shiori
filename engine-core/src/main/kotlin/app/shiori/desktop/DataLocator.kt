package app.shiori.desktop

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * The one and only place that decides where Shiori keeps its mutable state.
 *
 * T6 requirement (and T7's zip/portable deliverable): no code may hardcode
 * `%APPDATA%\Shiori`. Everything that needs the data root asks [Locator] instead.
 *
 * Resolution order (first match wins):
 *
 *  1. `-Dshiori.dataDir=<path>` — explicit override. Tests and power users use this; it also
 *     keeps test runs from touching a real library.
 *  2. Portable: `shiori.portable` next to the launcher, `-Dshiori.portable=true`, **or** a
 *     `data/` directory that already exists next to the launcher. Data then lives in
 *     `<app>/data`, which is what the T7 zip ships (`<pkg>/Shiori.exe` + `<pkg>/data/`), so the
 *     whole folder can be moved or copied to another machine and keeps its library.
 *  3. Platform application data:
 *     Windows   `%APPDATA%\Shiori`
 *     macOS     `~/Library/Application Support/Shiori`
 *     Linux     `$XDG_DATA_HOME/Shiori` or `~/.local/share/Shiori`
 *
 * Extensions are *not* part of this directory: they are large third-party jars and are resolved
 * separately (see `source.ExtensionDirectory`), so a portable `data/` stays small.
 */
object DataLocator {

    enum class Mode {
        /** `-Dshiori.dataDir=...` */
        OVERRIDE,

        /** Portable marker found: data lives next to the application. */
        PORTABLE,

        /** Platform application data directory (default for a normal install). */
        APPDATA,
    }

    data class Resolved(
        val dataDir: Path,
        val mode: Mode,
        /** Where the portable marker was looked for (always reported, even when not used). */
        val appDir: Path,
        val portableMarker: Path,
        /** True when a packaged `data/` directory already sits next to the launcher (T7 zip). */
        val portableDataDirPresent: Boolean = false,
    ) {
        val report: String
            get() = "dataDir=$dataDir mode=${mode.name.lowercase()} appDir=$appDir " +
                "portableMarker=$portableMarker markerPresent=${Files.isRegularFile(portableMarker)} " +
                "portableDataDirPresent=$portableDataDirPresent"
    }

    /** Portable marker filename, next to the launcher (`Shiori.exe`) or the app jar. */
    const val PORTABLE_MARKER = "shiori.portable"

    /** Package-local data directory that makes a zip "extract and run" (T7). */
    const val DATA_DIR_NAME = "data"

    private val resolved: Resolved by lazy { resolve() }

    val dataDir: Path get() = resolved.dataDir
    val mode: Mode get() = resolved.mode
    val appDir: Path get() = resolved.appDir

    /**
     * Re-resolves from system properties on every call. Used by tests, which point each scenario
     * at its own temp directory via `-Dshiori.dataDir` (or [withDataDir]).
     */
    fun resolve(
        appDir: Path = applicationDirectory(),
        env: (String) -> String? = System::getenv,
        property: (String) -> String? = System::getProperty,
    ): Resolved {
        val marker = appDir.resolve(PORTABLE_MARKER)
        val packagedDataDir = appDir.resolve(DATA_DIR_NAME)
        val packagedDataPresent = Files.isDirectory(packagedDataDir)

        property("shiori.dataDir")?.takeIf { it.isNotBlank() }?.let { raw ->
            return Resolved(
                Paths.get(raw).toAbsolutePath().normalize(),
                Mode.OVERRIDE,
                appDir,
                marker,
                packagedDataPresent,
            )
        }

        val portableRequested = property("shiori.portable")?.toBoolean() == true
        if (portableRequested || Files.isRegularFile(marker) || packagedDataPresent) {
            return Resolved(packagedDataDir, Mode.PORTABLE, appDir, marker, packagedDataPresent)
        }

        return Resolved(
            platformDataRoot(env).resolve(ShioriAppInfo.APP_NAME),
            Mode.APPDATA,
            appDir,
            marker,
            packagedDataPresent,
        )
    }

    /** Creates the data root (and nothing else) if needed. */
    fun ensureDataDir(): Path = Files.createDirectories(dataDir)

    /**
     * Root of downloaded chapters (T12/T13), always inside [dataDir].
     *
     * The download engine takes this as a parameter (never hardcodes it), and the reader passes it
     * nowhere: it only asks the engine. Keeping the location here means portable mode
     * (`<app>/data/downloads`) and the normal profile share one definition.
     */
    val downloadsDir: Path get() = resolved.dataDir.resolve(DOWNLOADS_DIR_NAME)

    /** Creates the downloads root if needed (called once by the runtime, never by the reader). */
    fun ensureDownloadsDir(): Path = Files.createDirectories(downloadsDir)

    /** Directory name of the download root under [dataDir]. */
    const val DOWNLOADS_DIR_NAME: String = "downloads"

    /**
     * Where the application itself lives.
     *
     * In a jpackage image (`createDistributable` / the T7 zip) the launcher is `<pkg>/Shiori.exe`
     * and the jars are in `<pkg>/app/`. jpackage's launcher exports
     * `-Djpackage.app-path=<pkg>/Shiori.exe`, which is the exact anchor we want: the portable
     * `data/` then sits next to the exe instead of inside the jar directory. Fallbacks keep tests
     * and `gradlew run` working: `-Dshiori.appDir`, then the code-source directory (hoisted one
     * level when it is the `app/` folder of a packaged image), then the working directory.
     */
    fun applicationDirectory(): Path {
        System.getProperty("jpackage.app-path")?.takeIf { it.isNotBlank() }?.let { exe ->
            Paths.get(exe).toAbsolutePath().normalize().parent?.let { return it }
        }
        System.getProperty("shiori.appDir")?.takeIf { it.isNotBlank() }?.let {
            return Paths.get(it).toAbsolutePath().normalize()
        }
        val codeSource = runCatching {
            Paths.get(DataLocator::class.java.protectionDomain.codeSource.location.toURI())
        }.getOrNull()
        if (codeSource != null) {
            val dir = (if (Files.isDirectory(codeSource)) codeSource else codeSource.parent)
                ?.toAbsolutePath()
                ?.normalize()
            if (dir != null) {
                // Packaged layout: jars in <pkg>/app -> the portable marker/data belong in <pkg>.
                return if (dir.fileName?.toString() == "app" && dir.parent != null) dir.parent else dir
            }
        }
        return Paths.get("").toAbsolutePath().normalize()
    }

    private fun platformDataRoot(env: (String) -> String?): Path {
        val os = System.getProperty("os.name").orEmpty().lowercase()
        val home = Paths.get(System.getProperty("user.home"))
        return when {
            os.contains("win") ->
                env("APPDATA")?.takeIf { it.isNotBlank() }?.let(Paths::get)
                    ?: home.resolve("AppData").resolve("Roaming")

            os.contains("mac") || os.contains("darwin") ->
                home.resolve("Library").resolve("Application Support")

            else ->
                env("XDG_DATA_HOME")?.takeIf { it.isNotBlank() }?.let(Paths::get)
                    ?: home.resolve(".local").resolve("share")
        }
    }
}
