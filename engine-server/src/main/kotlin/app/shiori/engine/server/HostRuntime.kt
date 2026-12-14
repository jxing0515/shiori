package app.shiori.engine.server

import app.shiori.sourcehost.api.SourceHostException
import app.shiori.sourcehost.ipc.HostLauncher
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * Locates the out-of-process extension host runtime for `--host native` (T52).
 *
 * Why this class exists instead of relying on [HostLauncher] alone: the engine server shares the
 * host-locator with the Compose app, but the Electron shell needs two more guarantees that belong
 * to *this* process, not to the shared IPC module:
 *
 *  - **An environment variable is a first-class input.** `SHIORI_HOST_DIST` lets the Electron
 *    shell point the engine at a runtime directory without inventing JVM flags; the shared
 *    locator only knows the `-Dshiori.hostDist` system property.
 *  - **No silent fallback.** `--host native` either finds a complete host runtime and says where
 *    it came from, or it fails with a message a human can act on. It never degrades to
 *    `--host-fixture`: a window showing 1 fake source when 36 real ones were expected would be a
 *    lie, so the failure is surfaced (exit code 1 + readable stderr) instead.
 *
 * Resolution order (documented in `docs/tasks/T52-real-host.md` and `--help`):
 *
 *  1. `-Dshiori.hostDist=<dir>` — explicit, highest precedence. An invalid value is an error; it
 *     is not skipped in favour of the next candidate, because that would hide a typo.
 *  2. `SHIORI_HOST_DIST=<dir>` — explicit environment override (the Electron default wiring).
 *     Also validated; invalid means error, never "try discovery instead".
 *  3. Auto-discovery through [HostLauncher.locateHostDist]: packaged `<appDir>/host`, then
 *     `<cwd>/build/host-dist` and the same name a few levels up (development layouts).
 *
 * A directory counts as a host runtime only when it holds `classpath.txt` (the ordered classpath
 * contract produced by `:source-host-native:hostDist`); checking that here turns "found a folder"
 * into "found a runnable host" before the engine graph is built.
 */
object HostRuntime {

    /** JVM property read by [HostLauncher] (shared with the Compose app). */
    const val HOST_DIST_PROPERTY: String = "shiori.hostDist"

    /** Environment override owned by `:engine-server` (Electron passes it through). */
    const val HOST_DIST_ENV: String = "SHIORI_HOST_DIST"

    /** Gradle task that produces the runtime directory (a `lib` folder of jars + `classpath.txt`). */
    const val HOST_DIST_TASK: String = ":source-host-native:hostDist"

    private const val CLASSPATH_FILE = "classpath.txt"

    /** Where a successfully resolved runtime came from; printed at startup for auditability. */
    enum class Origin(val label: String) {
        SYSTEM_PROPERTY("系统属性 -D$HOST_DIST_PROPERTY"),
        ENVIRONMENT("环境变量 $HOST_DIST_ENV"),
        DISCOVERY("自动发现（<appDir>/host、<cwd>/build/host-dist 及上级目录）"),
    }

    data class Resolved(val directory: Path, val origin: Origin)

    /** Offline command that builds the runtime; reused in all error messages and docs. */
    fun buildCommand(): String =
        "java -classpath \"gradle/wrapper/gradle-wrapper.jar\" " +
            "org.gradle.wrapper.GradleWrapperMain $HOST_DIST_TASK --offline --console=plain"

    /**
     * Pure resolution, so the precedence is unit-testable without touching real process state.
     *
     * @param property `-Dshiori.hostDist` value (test seam; production reads the JVM property).
     * @param environment `SHIORI_HOST_DIST` value (test seam; production reads the environment).
     * @param discovery auto-discovery seam (production: [HostLauncher.locateHostDist]).
     */
    fun resolve(
        property: String? = System.getProperty(HOST_DIST_PROPERTY),
        environment: String? = System.getenv(HOST_DIST_ENV),
        discovery: () -> Path = { HostLauncher.locateHostDist() },
    ): Resolved {
        property?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
            return checked(Paths.get(raw), Origin.SYSTEM_PROPERTY)
        }
        environment?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
            return checked(Paths.get(raw), Origin.ENVIRONMENT)
        }
        val discovered = try {
            discovery()
        } catch (e: SourceHostException) {
            throw SourceHostException(notFoundMessage(e.message), e)
        }
        return checked(discovered, Origin.DISCOVERY)
    }

    /**
     * Resolves the runtime and publishes it as the [`shiori.hostDist`][HOST_DIST_PROPERTY] system
     * property before the engine graph is built.
     *
     * Why the property and not an engine parameter: `ShioriEngine.start(dataDir)` builds the
     * production `RemoteSourceHost`, and that client reads the runtime location from the shared
     * locator. Publishing the already-validated directory keeps one source of truth (the
     * locator) instead of duplicating host construction in `:engine-server`.
     */
    fun prepare(): Resolved {
        val resolved = resolve()
        System.setProperty(HOST_DIST_PROPERTY, resolved.directory.toString())
        return resolved
    }

    private fun checked(directory: Path, origin: Origin): Resolved {
        val absolute = directory.toAbsolutePath().normalize()
        val manifest = absolute.resolve(CLASSPATH_FILE)
        if (!Files.isRegularFile(manifest)) {
            throw SourceHostException(
                "扩展宿主不可用：${origin.label} 指向的目录不是完整的宿主运行时：$absolute（缺少 $CLASSPATH_FILE）。\n" +
                    "先离线生成宿主运行时：\n  ${buildCommand()}\n" +
                    "然后重试；引擎不会静默退回 --host-fixture。",
            )
        }
        return Resolved(absolute, origin)
    }

    private fun notFoundMessage(detail: String?): String = buildString {
        append("扩展宿主不可用：--host native 需要扩展宿主运行时（host-dist），但没有找到。\n")
        append("查找顺序：1) -D$HOST_DIST_PROPERTY=<dir>；2) 环境变量 $HOST_DIST_ENV；")
        append("3) 自动发现（<appDir>/host、<cwd>/build/host-dist 及其上级目录）。\n")
        append("离线生成宿主运行时：\n  ").append(buildCommand()).append('\n')
        if (!detail.isNullOrBlank()) append("自动发现的细节：").append(detail).append('\n')
        append("引擎不会静默退回 --host-fixture；要离线夹具请显式传 --host-fixture。")
    }
}
