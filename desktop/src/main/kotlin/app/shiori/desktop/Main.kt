package app.shiori.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import app.shiori.desktop.source.ExtensionFilePicker
import app.shiori.sourcehost.api.HostDiagnostics
import app.shiori.sourcehost.ipc.RemoteSourceHost
import app.shiori.ui.platform.LocalWindowSizeClass
import app.shiori.ui.platform.WindowSizeClass
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import shiori.log.JvmLog
import shiori.log.JvmLogLevel
import java.awt.Dimension

/**
 * Shiori desktop entry point — the window over the engine (T43).
 *
 * The object graph is [ShioriEngine.start] (`:engine-core`, zero Compose); this file only owns the
 * Compose window and its lifecycle. [ShioriWindowContent] in `ShioriWindow.kt` performs the actual
 * screen wiring.
 *
 * T6R (ADR-0005): the extension host is a **separate JVM** started by the engine's
 * [RemoteSourceHost]. This process keeps only Compose, the SQLDelight data layer and the IPC
 * client; it never loads `android.*`, androidcompat, suwayomi classes or extension jars.
 */
fun main() {
    val engine = ShioriEngine.start()

    var shuttingDown = false
    fun shutdown() {
        if (shuttingDown) return
        shuttingDown = true
        runCatching { engine.close() }
    }

    application {
        val windowState = rememberWindowState(size = DpSize(1200.dp, 820.dp))
        Window(
            onCloseRequest = {
                shutdown()
                exitApplication()
            },
            state = windowState,
            title = ShioriAppInfo.WINDOW_TITLE,
        ) {
            // T28: the layout's minimum size, in real pixels (dp scaled by the current density).
            // Below this the library/manga layouts have no room; the window manager enforces it.
            val density = LocalDensity.current
            LaunchedEffect(window, density) {
                window.minimumSize = with(density) {
                    Dimension(
                        WindowSizeClass.MIN_WINDOW_WIDTH.roundToPx(),
                        WindowSizeClass.MIN_WINDOW_HEIGHT.roundToPx(),
                    )
                }
            }

            // T28: the window tier is computed here, once, from the real window width. Screens read
            // `LocalWindowSizeClass` instead of measuring the window themselves; resizing the window
            // republishes the tier and layout adapts on the next frame.
            CompositionLocalProvider(
                LocalWindowSizeClass provides WindowSizeClass.fromWidth(windowState.size.width),
            ) {
                ShioriWindowContent(
                    engine = engine,
                    pickExtensionFile = { ExtensionFilePicker.pick(window) },
                )
            }

            if (ShioriAppInfo.smokeTest) {
                SmokeTestProbe(
                    windowTitle = window.title,
                    engine = engine,
                    onFinished = {
                        shutdown()
                        exitApplication()
                    },
                )
            }
        }
    }
}

/**
 * Verification hook for `:desktop:run -PshioriSmokeTest`: waits until the first frame is on
 * screen, records the window title, data-dir mode, extension directory, how many sources the
 * **out-of-process** host returned, and exits.
 *
 * Source-load failures are reported (`sources=-1`, `sourceError=...`) but do not fail the smoke
 * run: rendering must stay independent from the host. The end-to-end acceptance is the gate that
 * requires real sources.
 */
@Composable
private fun SmokeTestProbe(
    windowTitle: String,
    engine: ShioriEngine,
    onFinished: () -> Unit,
) {
    LaunchedEffect(Unit) {
        delay(800L)
        val hostFailure = runCatching {
            runBlocking { engine.host.listSources().size }
        }.getOrElse { error ->
            JvmLog.log(
                JvmLogLevel.ERROR.priority,
                "Main",
                "extension host unavailable: ${error::class.java.simpleName}: ${error.message}",
            )
            -1
        }
        val loadFailures = runCatching {
            (engine.host as? HostDiagnostics)?.loadFailures().orEmpty()
        }.getOrDefault(emptyList())
        // T43: the engine may run with an injected host; the smoke run is the production path, so
        // the concrete RemoteSourceHost hooks (pid/status) are only read when that is the host.
        val remoteHost = engine.host as? RemoteSourceHost
        val report = ShioriAppInfo.writeSmokeReport(
            windowTitle,
            extraLines = buildList {
                add("catalogue=ExtensionCatalogue(RemoteSourceHost @ separate JVM)")
                add("hostProcess=out-of-process")
                add("hostPid=${remoteHost?.pidForTest() ?: 0L}")
                add("hostStatus=${remoteHost?.status?.value}")
                add("reader=app.shiori.ui.reader.ReaderScreen")
                add("readerModes=single-page,continuous")
                add("readerPageSource=ExtensionChapterPageSource(host IPC)")
                add("readerProgressStore=ReaderDataBridge(ChapterRepository/HistoryRepository, numeric source keys)")
                add("readerImageLoader=coil3-jvm(memory=15%,disk=256MB,host fetcher)")
                add("dataLayer=ShioriDataLayer(SQLDelight/JDBC)")
                add(engine.extensions.report)
                add("sources=$hostFailure")
                add("sourceFailures=${loadFailures.size}")
                add("library=SqlLibraryStore(favorite rows)")
                add("settings=DesktopSettingsStore(preferences.json)")
                add(
                    "settingsKeys=themeMode,themePreset(customSeed/pureBlack/panoramaCover)," +
                        "reader(mode/direction/maxZoom/tapZone),library(columns/badges)," +
                        "downloads(concurrency/directory)",
                )
                add("settingsActions=DesktopSettingsActions(history,cache,dirs)")
                add("mainTabs=library,updates,history,browse,more")
                add("history=SqlHistoryStore(HistoryRepository.getHistory)")
                add("updates=SqlUpdatesStore(MangaRepository.getLibraryManga)")
                add("updateChecker=SqlLibraryUpdateRunner(T11 LibraryUpdateChecker)")
                add(
                    "scheduledUpdateChecker=LibraryUpdateScheduler(" +
                        "enabled=${engine.scheduledUpdateSettings.snapshot().enabled}," +
                        "intervalHours=${engine.scheduledUpdateSettings.snapshot().intervalHours}," +
                        "nextRunAt=${engine.scheduledUpdateSettings.snapshot().nextRunAt})",
                )
                add("aboutDataDirectory=${engine.buildInfo.dataDirectory}")
            },
        )
        println("SHIORI_SMOKE_OK title=$windowTitle report=$report")
        onFinished()
    }
}
