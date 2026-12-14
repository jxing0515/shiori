package app.shiori.engine.server

import app.shiori.sourcehost.api.SourceHostApi
import java.security.SecureRandom

/**
 * Which extension-host implementation the engine runs (T44, extended by T52).
 *
 *  - [NATIVE] — production: `ShioriEngine` builds the real `RemoteSourceHost`, which launches the
 *    out-of-process extension-host JVM described by a host-dist directory (see [HostRuntime]).
 *    This is the **default**, because an engine started from the Electron shell is supposed to
 *    show the user's installed extensions, not a fixture.
 *  - [FIXTURE] — tests and offline demos: an in-process deterministic fake
 *    ([FixtureSourceHost]); no child JVM, no network, no extension directory needed.
 */
enum class HostMode(val cliName: String) {
    NATIVE("native"),
    FIXTURE("fixture"),
    ;

    companion object {
        fun parse(raw: String): HostMode = when (raw.trim().lowercase()) {
            NATIVE.cliName -> NATIVE
            FIXTURE.cliName -> FIXTURE
            else -> throw OptionException(
                "--host 只接受 ${NATIVE.cliName} / ${FIXTURE.cliName}，收到：$raw" +
                    "（离线夹具用 --host-fixture，它是 --host fixture 的兼容写法）",
            )
        }
    }
}

/**
 * CLI configuration of the engine process (`EngineServerMain`).
 *
 * The engine itself ([app.shiori.desktop.ShioriEngine]) knows nothing about HTTP, ports or
 * tokens (docs/tasks/T43-engine-core.md §8.5). Everything in this file is the transport-level
 * decision the server owns:
 *
 *  - `--port 0` (default) lets the OS pick a free port; the real one is reported on stdout in
 *    the handshake line, so two Shiori instances never fight over a fixed port;
 *  - `--token` is the Bearer token every API and image request must present; when omitted one is
 *    generated (32 hex chars) and printed in the handshake line;
 *  - `--data-dir` selects the engine data root; when omitted the process default from
 *    [app.shiori.desktop.DataLocator] is used;
 *  - `--host native|fixture` selects the extension-host implementation. **Default `native`**:
 *    the real `RemoteSourceHost` child JVM, i.e. the user's installed extensions. `--host
 *    fixture` keeps the deterministic in-process [FixtureSourceHost] for tests/offline demos;
 *  - `--host-fixture` is the pre-T52 flag spelling of `--host fixture` and stays supported so
 *    existing acceptance commands and tests do not change meaning. `--host-fixture=false` means
 *    `--host native`; declaring both options with contradictory values is a usage error.
 *
 * Native mode additionally needs the host runtime directory (host-dist). Resolution is
 * documented in [HostRuntime] and repeated in `--help`: `-Dshiori.hostDist` >
 * `SHIORI_HOST_DIST` > auto-discovery. When it cannot be found the process exits 1 with a
 * readable message; it never falls back to the fixture.
 *
 * Parsing is pure (no I/O), so the CLI contract is unit-testable without starting a process.
 */
data class EngineServerOptions(
    val port: Int = DEFAULT_PORT,
    val token: String = generateToken(),
    val dataDir: String? = null,
    /** Extension-host implementation; [HostMode.NATIVE] is the production default. */
    val host: HostMode = HostMode.NATIVE,
    /** `--help`/`-h`: print [usage] and exit 0 without starting anything. */
    val help: Boolean = false,
) {
    /** `--host-fixture` compatibility view: true only when the fixture guest is selected. */
    val hostFixture: Boolean get() = host == HostMode.FIXTURE

    /**
     * `--host fixture`: an in-process [SourceHostApi]. Injecting a host is the documented offline
     * entry point of `ShioriEngine.start`, so no child JVM is spawned and the graph makes no
     * network call while being built (T43 §8.3).
     */
    fun fixtureHostOrNull(): SourceHostApi? = if (host == HostMode.FIXTURE) FixtureSourceHost() else null

    companion object {
        /** 0 = let the OS choose; the actual port goes to stdout in the handshake line. */
        const val DEFAULT_PORT: Int = 0

        private const val PORT_MAX = 65535

        /**
         * Parses the command line. Throws [OptionException] for anything malformed; the caller
         * (`EngineServerMain.run`) turns that into exit code 2 plus the usage text on stderr.
         */
        fun parse(args: Array<String>): EngineServerOptions {
            var options = EngineServerOptions()
            // Tracks the *declared* host mode so "native + --host-fixture" is a usage error
            // instead of "last one wins" (silently running the opposite of what was asked).
            var declaredHost: HostMode? = null

            fun declareHost(mode: HostMode, flag: String) {
                val previous = declaredHost
                if (previous != null && previous != mode) {
                    throw OptionException(
                        "$flag 与之前的宿主选项矛盾：之前是 ${previous.cliName}，这次是 ${mode.cliName}",
                    )
                }
                declaredHost = mode
                options = options.copy(host = mode)
            }

            var index = 0
            while (index < args.size) {
                val raw = args[index]
                if (raw == "--help" || raw == "-h") {
                    options = options.copy(help = true)
                    index++
                    continue
                }
                if (!raw.startsWith("--")) throw OptionException("无法识别的参数：$raw（选项都以 -- 开头）")

                val name = raw.substringBefore('=')
                val inline = if (raw.contains('=')) raw.substringAfter('=') else null
                when (name) {
                    "--port" -> {
                        val value = valueOf(args, index, inline, name)
                        if (inline == null) index++
                        val port = value.toIntOrNull()?.takeIf { it in 0..PORT_MAX }
                            ?: throw OptionException("--port 需要 0..$PORT_MAX 的整数（0 = 随机端口），收到：$value")
                        options = options.copy(port = port)
                    }

                    "--token" -> {
                        val value = valueOf(args, index, inline, name)
                        if (inline == null) index++
                        if (value.isBlank()) throw OptionException("--token 不能为空")
                        options = options.copy(token = value)
                    }

                    "--data-dir" -> {
                        val value = valueOf(args, index, inline, name)
                        if (inline == null) index++
                        if (value.isBlank()) throw OptionException("--data-dir 不能为空")
                        options = options.copy(dataDir = value)
                    }

                    "--host" -> {
                        val value = valueOf(args, index, inline, name)
                        if (inline == null) index++
                        declareHost(HostMode.parse(value), "--host")
                    }

                    "--host-fixture" -> {
                        val value = when (inline) {
                            null -> true
                            else -> when (inline.lowercase()) {
                                "true", "1" -> true
                                "false", "0" -> false
                                else -> throw OptionException("--host-fixture 只接受 true/false，收到：$inline")
                            }
                        }
                        declareHost(if (value) HostMode.FIXTURE else HostMode.NATIVE, "--host-fixture")
                    }

                    else -> throw OptionException("未知参数：$name")
                }
                index++
            }
            return options
        }

        private fun valueOf(
            args: Array<String>,
            index: Int,
            inline: String?,
            name: String,
        ): String = inline ?: args.getOrNull(index + 1)
            ?: throw OptionException("$name 需要一个值")

        /** Printed on `--help` and on a malformed command line (stderr, exit code 2). */
        fun usage(): String = """
            |用法：shiori-engine [选项]
            |
            |  --port <n>          监听端口；0（默认）= 由系统分配空闲端口
            |  --token <str>       Bearer token；缺省时随机生成 32 位十六进制
            |  --data-dir <path>   引擎数据目录；缺省用 DataLocator 的进程默认值
            |  --host <mode>       扩展宿主模式，默认 native（真实 RemoteSourceHost 子 JVM，读取已安装扩展）
            |                      native  = 启动扩展宿主进程，显示真实源
            |                      fixture = 内置离线假宿主（1 个示例源；不启动子 JVM、不联网）
            |  --host-fixture      等价于 --host fixture（测试/离线兼容写法；保留不删）
            |  -h, --help          打印本说明
            |
            |native 模式的宿主运行时定位顺序（缺一即失败，不会退回 fixture）：
            |  1) -Dshiori.hostDist=<dir>（JVM 系统属性）
            |  2) 环境变量 SHIORI_HOST_DIST=<dir>
            |  3) 自动发现：<appDir>/host、<cwd>/build/host-dist 及其上级目录
            |目录必须含 classpath.txt（由 :source-host-native:hostDist 生成）。离线生成：
            |  java -classpath "gradle/wrapper/gradle-wrapper.jar" \
            |    org.gradle.wrapper.GradleWrapperMain :source-host-native:hostDist --offline --console=plain
            |
            |只绑定 127.0.0.1。启动成功后 stdout 只打印一行握手 JSON（Electron 读这一行）：
            |  {"type":"shiori-engine-ready","port":54321,"baseUrl":"http://127.0.0.1:54321",
            |   "token":"…","apiVersion":1,"version":"1.0.0","pid":1234}
            |日志走 stderr，stdout 不放别的输出。
            |
            |HTTP API：GET /health（免鉴权）、GET /api/sources、GET|POST /api/library、
            |GET /api/manga、GET /api/reader/pages、GET /img/page、GET /img/cover。
            |T52 源资源：GET /api/sources/{id}、GET /api/sources/{id}/preferences、
            |GET /api/sources/{id}/filters、GET /api/sources/{id}/browse?page=1。
            |T57 其余 seam：GET|DELETE /api/history、GET /api/updates、POST /api/updates/check、
            |GET /api/updates/errors、GET|POST /api/categories、PATCH|DELETE /api/categories/{id}、
            |GET|POST /api/library/{key}/categories、GET|POST /api/sort-tags、
            |GET /api/statistics、GET|PUT /api/settings、GET /api/storage/usage、
            |POST /api/backup/export|import、GET /api/extensions、POST /api/extensions/install、
            |DELETE /api/extensions/{packageName}、GET|PUT /api/extensions/preferences。
            |T87 扩展仓库：GET|POST|PUT|DELETE /api/extensions/repositories、
            |GET /api/extensions/repositories/extensions（多仓库合并目录）、
            |GET /api/extensions/repository?url=（单地址读取，支持 index.pb / index.min.json / repo.json）。
            |/api/* 用 Authorization: Bearer <token>；/img/* 也可以改带 &token=<token>。
        """.trimMargin()
    }
}

/** Malformed command line; `EngineServerMain` maps this to exit code 2 plus the usage text. */
class OptionException(message: String) : IllegalArgumentException(message)

/** 16 random bytes as 32 lowercase hex chars. */
internal fun generateToken(): String {
    val bytes = ByteArray(16)
    SecureRandom().nextBytes(bytes)
    return bytes.joinToString("") { "%02x".format(it) }
}
