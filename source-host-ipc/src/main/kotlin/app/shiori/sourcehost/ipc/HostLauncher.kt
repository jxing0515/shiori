package app.shiori.sourcehost.ipc

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * Locates the out-of-process host runtime and builds the child JVM command.
 *
 * The host distribution is a directory with `lib/<name>.jar` files plus `classpath.txt` (one jar
 * per line, relative to the distribution directory). The order in that file is the T2R classpath
 * contract: Shiori's `:source-api`/`:core-common` first, `suwayomi.jar` last. A plain `lib` glob
 * would lose that order, which is why the explicit file exists.
 *
 * Resolution order:
 *  1. `-Dshiori.hostDist=<dir>`
 *  2. `<appDir>/host` — the packaged layout produced by T7
 *  3. `<user.dir>/build/host-dist` (development, run from the repository root)
 *  4. the same `build/host-dist` walking up from `user.dir`/appDir a few levels
 */
object HostLauncher {

    const val HOST_MAIN_CLASS = "app.shiori.sourcehost.native.HostDaemonKt"
    const val HOST_DIST_PROPERTY = "shiori.hostDist"
    const val JAVA_PROPERTY = "shiori.javaExecutable"

    /** Name of the JVM system property that redirects AndroidCompat's AppDirs root. */
    const val ANDROIDCOMPAT_ROOT_PROPERTY = "suwayomi.tachidesk.config.server.rootDir"

    class LaunchPlan(
        val javaExecutable: Path,
        val classpath: List<Path>,
        val hostDist: Path,
        val dataDir: Path,
        val extensionsDir: Path?,
        val hostLog: Path,
        val xlogFile: Path?,
    ) {
        fun command(): List<String> = buildList {
            add(javaExecutable.toString())
            xlogFile?.let { add("-Xlog:class+load=info:file=${it.toAbsolutePath()}") }
            add("-Dfile.encoding=UTF-8")
            add("-Dstdout.encoding=UTF-8")
            add("-Dstderr.encoding=UTF-8")
            add("-D$ANDROIDCOMPAT_ROOT_PROPERTY=${dataDir.toAbsolutePath()}")
            add("-cp")
            add(classpath.joinToString(File.pathSeparator) { it.toAbsolutePath().toString() })
            add(HOST_MAIN_CLASS)
            add("--data-dir")
            add(dataDir.toAbsolutePath().toString())
            extensionsDir?.let {
                add("--extensions-dir")
                add(it.toAbsolutePath().toString())
            }
        }
    }

    fun locateHostDist(appDir: Path = applicationDirectory()): Path {
        System.getProperty(HOST_DIST_PROPERTY)?.takeIf { it.isNotBlank() }?.let { raw ->
            val dir = Paths.get(raw).toAbsolutePath().normalize()
            requireHostDist(dir, "system property $HOST_DIST_PROPERTY")
            return dir
        }

        val candidates = buildList {
            add(appDir.resolve("host"))
            add(Paths.get("").toAbsolutePath().resolve("build").resolve("host-dist"))
            var cursor: Path? = appDir
            repeat(4) {
                cursor = cursor?.parent
                cursor?.let { add(it.resolve("build").resolve("host-dist")) }
            }
        }
        val found = candidates.firstOrNull { Files.isRegularFile(it.resolve("classpath.txt")) }
        requireHostDist(
            found ?: throw app.shiori.sourcehost.api.SourceHostException(
                "扩展宿主不可用：找不到宿主运行时（host-dist）。已查找：" +
                    candidates.joinToString("；") +
                    "。请先运行 :source-host-native:hostDist，或用 -D$HOST_DIST_PROPERTY 指定目录。",
            ),
            "host-dist search",
        )
        return found
    }

    fun plan(
        hostDist: Path,
        dataDir: Path,
        extensionsDir: Path?,
    ): LaunchPlan {
        val classpathFile = hostDist.resolve("classpath.txt")
        if (!Files.isRegularFile(classpathFile)) {
            throw app.shiori.sourcehost.api.SourceHostException(
                "扩展宿主不可用：宿主运行时目录缺少 classpath.txt（$hostDist）。" +
                    "请先运行 :source-host-native:hostDist，或用 -D$HOST_DIST_PROPERTY 指定目录。",
            )
        }
        val classpath = Files.readAllLines(classpathFile)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { hostDist.resolve(it).toAbsolutePath().normalize() }
        classpath.forEach { entry ->
            if (!Files.isRegularFile(entry)) {
                throw app.shiori.sourcehost.api.SourceHostException(
                    "扩展宿主运行时损坏：classpath 条目不存在 $entry（来自 $classpathFile）",
                )
            }
        }
        if (classpath.isEmpty()) {
            throw app.shiori.sourcehost.api.SourceHostException(
                "扩展宿主运行时损坏：$classpathFile 为空",
            )
        }

        val java = resolveJava()
        // Host state lives under <data>/host: the AndroidCompat filesystem, its settings and the
        // host log. Keeping it in a subdirectory makes the portable package auditable
        // (data/host = extension host, data/databases = library).
        val hostData = dataDir.resolve("host")
        Files.createDirectories(hostData)
        val log = hostData.resolve("host.log")
        val xlog = System.getProperty("shiori.host.xlog")
            ?.takeIf { it.isNotBlank() }
            ?.let { hostData.resolve(it) }
        return LaunchPlan(
            javaExecutable = java,
            classpath = classpath,
            hostDist = hostDist,
            dataDir = hostData,
            extensionsDir = extensionsDir,
            hostLog = log,
            xlogFile = xlog,
        )
    }

    private fun requireHostDist(dir: Path, source: String) {
        val cp = dir.resolve("classpath.txt")
        if (!Files.isRegularFile(cp)) {
            throw app.shiori.sourcehost.api.SourceHostException(
                "扩展宿主不可用：$source 指向的目录没有 classpath.txt（$dir）",
            )
        }
    }

    fun resolveJava(): Path {
        System.getProperty(JAVA_PROPERTY)?.takeIf { it.isNotBlank() }?.let {
            val path = Paths.get(it)
            if (Files.isExecutable(path) || Files.isRegularFile(path)) return path
        }
        val home = Paths.get(System.getProperty("java.home"))
        val exe = if (System.getProperty("os.name").orEmpty().lowercase().contains("win")) {
            home.resolve("bin").resolve("java.exe")
        } else {
            home.resolve("bin").resolve("java")
        }
        if (!Files.isRegularFile(exe)) {
            throw app.shiori.sourcehost.api.SourceHostException(
                "扩展宿主不可用：找不到 java 可执行文件（$exe）。",
            )
        }
        return exe
    }

    fun applicationDirectory(): Path {
        System.getProperty("shiori.appDir")?.takeIf { it.isNotBlank() }?.let {
            return Paths.get(it).toAbsolutePath().normalize()
        }
        val codeSource = runCatching {
            Paths.get(HostLauncher::class.java.protectionDomain.codeSource.location.toURI())
        }.getOrNull()
        if (codeSource != null) {
            val dir = if (Files.isDirectory(codeSource)) codeSource else codeSource.parent
            if (dir != null) return dir.toAbsolutePath().normalize()
        }
        return Paths.get("").toAbsolutePath().normalize()
    }
}
