package app.shiori.desktop.source

import app.shiori.sourcehost.api.HostPaths
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * Where the extension jars live.
 *
 * The lightweight host (T2R) does not install extensions: it scans a directory of jars. That
 * directory must therefore be resolvable for a portable package:
 *
 *  1. `-Dshiori.extensionsDir=<path>` — explicit override (acceptance runs, advanced users).
 *  2. `<dataDir>/extensions` — the portable layout (T7 zip ships this directory). In portable mode
 *     the directory wins **even when empty**, so the package never reaches outside itself (that is
 *     what makes the folder movable); otherwise it is only used once it holds at least one jar.
 *  3. The platform Suwayomi directory that already holds the user's installed extensions
 *     (`%LOCALAPPDATA%\Tachidesk\extensions` on Windows) — so a normal install reuses them
 *     instead of asking the user to copy 180 MB of jars.
 *
 * The chosen directory is echoed on the browse screen and in the smoke report, because "no
 * sources" is otherwise indistinguishable from "wrong directory".
 */
object ExtensionDirectory {

    data class Resolved(
        val directory: Path,
        val source: Source,
        val exists: Boolean,
        val jarCount: Int,
    ) {
        enum class Source {
            /** `-Dshiori.extensionsDir=...` */
            OVERRIDE,

            /** `<dataDir>/extensions` (portable layout). */
            DATA_DIR,

            /** The platform Suwayomi directory. */
            SUWAYOMI,
        }

        val report: String
            get() = "extensionsDir=$directory extensionsSource=${source.name.lowercase()} " +
                "exists=$exists jars=$jarCount"
    }

    fun resolve(dataDir: Path, portable: Boolean = false): Resolved {
        System.getProperty("shiori.extensionsDir")?.takeIf { it.isNotBlank() }?.let { raw ->
            return describe(Paths.get(raw), Resolved.Source.OVERRIDE)
        }

        val inData = dataDir.resolve("extensions")
        if (Files.isDirectory(inData) && (portable || jarCount(inData) > 0)) {
            return describe(inData, Resolved.Source.DATA_DIR)
        }

        return describe(HostPaths.defaultExtensionsDir(), Resolved.Source.SUWAYOMI)
    }

    /**
     * T43 — resolve a caller-chosen directory without consulting the platform default.
     *
     * Used by [app.shiori.desktop.ShioriEngine.start] when the engine is built with an explicit
     * `extensionsDir` (`:engine-server --data-dir`, tests): the whole point is to stay off the
     * user's `%LOCALAPPDATA%\Tachidesk` directory. The result is reported as
     * [Resolved.Source.OVERRIDE] because that is what it is — an explicit choice, not a probe.
     */
    fun resolveExplicit(directory: Path): Resolved =
        describe(directory, Resolved.Source.OVERRIDE)

    /**
     * Status line shown in the UI: where extensions are read from and how many are present.
     * T22 installs extensions in place (settings -> extensions), so the hint no longer tells the
     * user to restart.
     */
    fun installHint(resolved: Resolved): String = if (resolved.jarCount > 0) {
        "扩展目录：${resolved.directory}（已加载 ${resolved.jarCount} 个 jar；可在 设置 → 扩展 安装/升级/卸载，无需重启）"
    } else {
        "扩展目录：${resolved.directory}（还没有 jar；可在 设置 → 扩展 选择 .apk/.jar 安装，无需重启）"
    }

    private fun describe(directory: Path, source: Resolved.Source): Resolved {
        val absolute = directory.toAbsolutePath().normalize()
        val exists = Files.isDirectory(absolute)
        return Resolved(absolute, source, exists, jarCount(absolute))
    }

    private fun jarCount(dir: Path): Int {
        if (!Files.isDirectory(dir)) return 0
        return runCatching {
            Files.list(dir).use { stream ->
                stream.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".jar", true) }
                    .count()
                    .toInt()
            }
        }.getOrDefault(0)
    }
}
