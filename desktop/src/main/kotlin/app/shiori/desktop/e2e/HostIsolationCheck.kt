package app.shiori.desktop.e2e

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import app.shiori.desktop.ShioriAppInfo
import app.shiori.desktop.ShioriEngine
import app.shiori.desktop.ShioriWindowContent
import app.shiori.sourcehost.ipc.RemoteSourceHost
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.Paths
import java.time.LocalDateTime
import kotlin.system.exitProcess

/**
 * T6R acceptance: the UI process is a real Compose window, the extension host is a separate JVM.
 *
 * Steps:
 *  1. open the real window (this JVM is the UI process; `-Xlog:class+load` records its classes);
 *  2. first host call starts the child JVM and lists the sources;
 *  3. `killForTest()` simulates an external kill;
 *  4. the next call must fail with the "扩展宿主已断开 / 自动重启" message while the UI keeps running;
 *  5. the call after that restarts the host and succeeds again.
 *
 * T43: the graph is built by `ShioriEngine.start()` in `:engine-core`; this run is the production
 * entry point, so the host is the concrete [RemoteSourceHost] and its test hooks are used directly.
 *
 * Evidence: `docs/evidence/t6r/ui-isolation-report.txt` (this report) plus the class-load logs
 * parsed by the `:desktop:hostIsolationCheck` Gradle task.
 */
fun main() {
    val reportPath = Paths.get(
        System.getProperty("shiori.isolation.report")
            ?: "docs/evidence/t6r/ui-isolation-report.txt",
    ).toAbsolutePath()
    val lines = mutableListOf<String>()
    fun line(text: String) {
        println(text)
        lines += text
    }

    var exitCode = 1
    val engine = ShioriEngine.start()
    val remoteHost = engine.host as RemoteSourceHost
    try {
        line("SHIORI_UI_ISOLATION_START ${LocalDateTime.now()}")
        line("uiPid=${ProcessHandle.current().pid()}")
        line("uiJava=${System.getProperty("java.home")}")
        line("hostDist=${System.getProperty("shiori.hostDist") ?: "(auto)"}")
        line("dataDir=${engine.dataDir}")

        application {
            Window(
                onCloseRequest = { },
                state = rememberWindowState(size = DpSize(960.dp, 640.dp)),
                title = ShioriAppInfo.WINDOW_TITLE,
            ) {
                ShioriWindowContent(engine)
                LaunchedEffect(Unit) {
                    delay(1200L)
                    val first = runCatching { runBlocking { remoteHost.listSources() } }
                    first.onSuccess { line("sourcesBeforeKill=${it.size}") }
                        .onFailure { line("sourcesBeforeKillFailed=$it") }
                    val firstPid = remoteHost.pidForTest()
                    line("hostPidAfterStart=$firstPid")
                    line("hostStatusAfterStart=${remoteHost.status.value}")

                    remoteHost.killForTest()
                    line("killedHostPid=$firstPid")

                    val afterKill = runCatching { runBlocking { remoteHost.listSources() } }
                    val message = afterKill.exceptionOrNull()?.message.orEmpty()
                    line("callAfterKillOk=${afterKill.isSuccess}")
                    line("callAfterKillMessage=$message")
                    line("uiAliveAfterKill=true")
                    val disconnectedReported = message.contains("已断开") && message.contains("重启")
                    line("disconnectMessagePresent=$disconnectedReported")

                    val restarted = runCatching { runBlocking { remoteHost.listSources() } }
                    restarted.onSuccess { line("sourcesAfterRestart=${it.size}") }
                        .onFailure { line("sourcesAfterRestartFailed=$it") }
                    line("hostPidAfterRestart=${remoteHost.pidForTest()}")
                    line("hostStatusAfterRestart=${remoteHost.status.value}")
                    line("restartCount=${remoteHost.restartCount()}")

                    val ok = first.isSuccess && !afterKill.isSuccess && disconnectedReported &&
                        restarted.isSuccess && remoteHost.pidForTest() != firstPid
                    line("SHIORI_UI_ISOLATION_RESULT ${if (ok) "PASS" else "FAIL"}")
                    exitCode = if (ok) 0 else 1
                    Files.createDirectories(reportPath.parent)
                    Files.writeString(reportPath, lines.joinToString("\n") + "\n")
                    println("SHIORI_UI_ISOLATION_REPORT=$reportPath")
                    exitApplication()
                }
            }
        }
    } catch (t: Throwable) {
        line("SHIORI_UI_ISOLATION_ERROR ${t::class.java.simpleName}: ${t.message}")
        t.printStackTrace()
        Files.createDirectories(reportPath.parent)
        Files.writeString(reportPath, lines.joinToString("\n") + "\n")
        exitCode = 1
    } finally {
        runCatching { engine.close() }
        line("SHIORI_UI_ISOLATION_END ${LocalDateTime.now()}")
        Files.createDirectories(reportPath.parent)
        Files.writeString(reportPath, lines.joinToString("\n") + "\n")
    }

    exitProcess(exitCode)
}
