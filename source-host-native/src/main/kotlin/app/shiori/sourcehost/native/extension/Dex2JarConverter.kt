package app.shiori.sourcehost.native.extension

import app.shiori.sourcehost.api.ExtensionInstallCode
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.concurrent.TimeUnit

/**
 * APK `classes.dex` -> JVM jar conversion via **dex-tools 2.4** (the toolchain proven in `_spike/`).
 *
 * The host shells out to the same `com.googlecode.dex2jar.tools.Dex2jarCmd` entry point the spike
 * used (`java -cp <tools>/lib/<name>.jar`), which keeps the conversion out of the host's own
 * dependencies
 * and makes the tool replaceable/upgradable without rebuilding the app.
 *
 * Location order (first hit wins):
 *  1. `-Dshiori.dexToolsDir=<dir>`
 *  2. `SHIORI_DEX_TOOLS_DIR` environment variable
 *  3. `<appDir>/dex-tools`, `<appDir>/vendor/dex-tools`
 *  4. `dex-tools`, `dex-tools-v2.4`, `vendor/dex-tools` under the working directory
 *  5. `_spike/dex-tools-v2.4` found by walking up from the working directory (developer checkout)
 *
 * When no toolchain is found the install fails with [ExtensionInstallCode.DEX_TOOLS_MISSING]
 * (a distinguishable reason, not "install failed").
 */
object Dex2JarConverter {

    const val TOOLS_PROPERTY = "shiori.dexToolsDir"
    const val TOOLS_ENV = "SHIORI_DEX_TOOLS_DIR"

    class ConversionException(
        val code: ExtensionInstallCode,
        message: String,
        cause: Throwable? = null,
    ) : Exception(message, cause)

    /** The directory that contains `lib/dex-tools-*.jar`, or null when it is not installed. */
    fun locate(toolsHint: Path? = null): Path? {
        val candidates = buildList {
            toolsHint?.let { add(it) }
            System.getProperty(TOOLS_PROPERTY)?.takeIf { it.isNotBlank() }?.let { add(Paths.get(it)) }
            System.getenv(TOOLS_ENV)?.takeIf { it.isNotBlank() }?.let { add(Paths.get(it)) }
            val appDir = applicationDirectory()
            add(appDir.resolve("dex-tools"))
            add(appDir.resolve("vendor").resolve("dex-tools"))
            // Host jar lives in `<dist>/lib`; the packaged layout puts the toolchain next to it.
            add(appDir.parent.resolve("dex-tools"))
            add(appDir.parent.resolve("vendor").resolve("dex-tools"))
            val cwd = Paths.get("").toAbsolutePath().normalize()
            add(cwd.resolve("dex-tools"))
            add(cwd.resolve("dex-tools-v2.4"))
            add(cwd.resolve("vendor").resolve("dex-tools"))
            // Walk up from both the working directory and the application directory: the
            // developer checkout keeps the proven toolchain in `_spike/dex-tools-v2.4`.
            listOf(cwd, appDir).forEach { start ->
                var cursor: Path? = start
                repeat(6) {
                    cursor = cursor?.parent
                    cursor?.let {
                        add(it.resolve("_spike").resolve("dex-tools-v2.4"))
                        add(it.resolve("_spike").resolve("dex-tools"))
                        add(it.resolve("dex-tools-v2.4"))
                        add(it.resolve("dex-tools"))
                    }
                }
            }
        }
        return candidates
            .map { it.toAbsolutePath().normalize() }
            .firstOrNull { looksLikeDexTools(it) }
    }

    /**
     * Converts [apk] into [outputJar]. [outputJar] must be inside the extension directory: the
     * caller owns cleanup, and dex2jar itself writes only there.
     */
    fun convert(apk: Path, outputJar: Path, toolsDir: Path?, timeoutSeconds: Long = 180) {
        if (!Files.isRegularFile(apk)) {
            throw ConversionException(ExtensionInstallCode.FILE_CORRUPT, "APK 不存在：$apk")
        }
        val tools = toolsDir ?: locate()
            ?: throw ConversionException(
                ExtensionInstallCode.DEX_TOOLS_MISSING,
                "未找到 dex-tools（APK 需要它转换成 jar）。请把 dex-tools 放到 <应用目录>/dex-tools，" +
                    "或用 -D$TOOLS_PROPERTY / 环境变量 $TOOLS_ENV 指定。",
            )
        Files.createDirectories(outputJar.parent)
        Files.deleteIfExists(outputJar)
        val java = javaExecutable()
        val command = listOf(
            java.toString(),
            "-cp",
            tools.resolve("lib").toString() + File.separator + "*",
            "com.googlecode.dex2jar.tools.Dex2jarCmd",
            "-f",
            "--output",
            outputJar.toString(),
            apk.toString(),
        )
        val process = try {
            ProcessBuilder(command)
                .redirectErrorStream(true)
                .directory(tools.toFile())
                .start()
        } catch (e: Throwable) {
            throw ConversionException(
                ExtensionInstallCode.DEX_CONVERSION_FAILED,
                "无法启动 dex-tools：${e::class.java.simpleName}: ${e.message}",
                e,
            )
        }
        val output = StringBuilder()
        val reader = Thread {
            runCatching {
                process.inputStream.bufferedReader().forEachLine { line ->
                    synchronized(output) { output.appendLine(line) }
                }
            }
        }.apply { isDaemon = true }
        reader.start()
        val finished = runCatching { process.waitFor(timeoutSeconds, TimeUnit.SECONDS) }
            .getOrElse { false }
        if (!finished) {
            process.destroyForcibly()
            throw ConversionException(
                ExtensionInstallCode.DEX_CONVERSION_FAILED,
                "dex2jar 超时（${timeoutSeconds}s）：$apk",
            )
        }
        reader.join(2_000)
        val exit = process.exitValue()
        if (exit != 0 || !Files.isRegularFile(outputJar) || Files.size(outputJar) == 0L) {
            val tail = synchronized(output) {
                output.lineSequence().filter { it.isNotBlank() }.toList().takeLast(12).joinToString("\n")
            }
            throw ConversionException(
                ExtensionInstallCode.DEX_CONVERSION_FAILED,
                "dex2jar 转换失败（exit=$exit）：${apk.fileName}" +
                    if (tail.isBlank()) "" else "\n$tail",
            )
        }
    }

    private fun looksLikeDexTools(dir: Path): Boolean {
        val lib = dir.resolve("lib")
        if (!Files.isDirectory(lib)) return false
        return runCatching {
            Files.list(lib).use { stream ->
                stream.anyMatch { file ->
                    val name = file.fileName.toString()
                    Files.isRegularFile(file) && name.startsWith("dex-tools") && name.endsWith(".jar")
                }
            }
        }.getOrDefault(false)
    }

    private fun javaExecutable(): Path {
        val home = Paths.get(System.getProperty("java.home"))
        val exe = if (System.getProperty("os.name").orEmpty().lowercase().contains("win")) {
            home.resolve("bin").resolve("java.exe")
        } else {
            home.resolve("bin").resolve("java")
        }
        return if (Files.isRegularFile(exe)) exe else Paths.get("java")
    }

    private fun applicationDirectory(): Path {
        System.getProperty("shiori.appDir")?.takeIf { it.isNotBlank() }?.let {
            return Paths.get(it).toAbsolutePath().normalize()
        }
        val codeSource = runCatching {
            Paths.get(Dex2JarConverter::class.java.protectionDomain.codeSource.location.toURI())
        }.getOrNull()
        if (codeSource != null) {
            val dir = if (Files.isDirectory(codeSource)) codeSource else codeSource.parent
            if (dir != null) return dir.toAbsolutePath().normalize()
        }
        return Paths.get("").toAbsolutePath().normalize()
    }
}

