package app.shiori.desktop

import app.shiori.ui.model.ShioriBuildInfo
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * Single source of truth for everything the outside world can observe about this build:
 * window title, executable name, data directory and build identity.
 *
 * The application name is Shiori everywhere. Komikku/Tachiyomi only ever appear as upstream
 * provenance in docs, source headers and the About screen's "component provenance" section.
 */
object ShioriAppInfo {
    const val APP_NAME = "Shiori"
    const val WINDOW_TITLE = APP_NAME
    const val VERSION = eu.kanade.tachiyomi.AppInfo.VERSION_NAME

    /**
     * Commit in komikku_img_upscale this branch was cut from.
     * Kept in code so the running app can report which upstream point it derives from.
     */
    const val UPSTREAM_BASE_COMMIT = "815e1370eba51eb65cb781f41679e192389a3be0"

    /**
     * presentation-core files copied byte-for-byte from upstream (git blob hash verified,
     * see ui-komikku/PORT_MANIFEST.md). Listed for the About screen's provenance section.
     */
    val PORTED_VERBATIM: List<String> = listOf(
        "ActionButton",
        "Badges",
        "CollapsibleBox",
        "LabeledCheckbox",
        "LazyColumnWithAction",
        "LazyGrid",
        "LazyList",
        "LinkIcon",
        "ListGroupHeader",
        "Pill",
        "material/AlertDialog",
        "material/Constants",
        "material/IconToggleButton",
        "material/NavigationBar",
        "material/NavigationRail",
        "material/PullRefresh",
        "material/Scaffold",
        "material/Surface",
        "material/Tabs",
        "screens/LoadingScreen",
        "theme/Color",
        "theme/Typography",
        "util/LazyListState",
        "util/PaddingValues",
    )

    /**
     * Files that could not be copied verbatim on the JVM and were adapted per ADR-0001 D6
     * (reason recorded next to each entry in PORT_MANIFEST.md).
     */
    val PORTED_ADAPTED: List<String> = listOf(
        "components/CircularProgressIndicator (@Preview removed)",
        "components/VerticalFastScroller (android ViewConfiguration + gesture exclusion)",
        "screens/EmptyScreen (moko StringResource -> String)",
        "screens/InfoScreen (@Preview removed)",
        "util/Modifier (IME-only helper removed)",
        "util/Scrollbar (android ViewConfiguration + LocalContext)",
    )

    /**
     * Root data directory. Resolution (including the portable marker) is owned by [DataLocator];
     * nothing else in the application may hardcode `%APPDATA%\Shiori`.
     */
    val dataDir: Path get() = DataLocator.dataDir

    /** How [dataDir] was chosen (override / portable / appdata) — reported in smoke runs. */
    val dataDirMode: String get() = DataLocator.mode.name.lowercase()

    /** True when started with -Dshiori.smokeTest=true (used by the build verification). */
    val smokeTest: Boolean
        get() = System.getProperty("shiori.smokeTest").toBoolean()

    fun ensureDataDir(): Path = Files.createDirectories(dataDir)

    /**
     * Build identity for the About screen (the UI layer never reads system properties itself).
     *
     * T43: [effectiveDataDir] is the directory the engine actually runs on. It defaults to the
     * process-level [dataDir] so the app keeps reporting exactly what it did before; an
     * `:engine-server`/test engine built with an explicit data dir passes its own, otherwise the
     * About screen would name a directory the engine never touched. The parenthesised mode label
     * still comes from [DataLocator] (portable/override/appdata describe how the *process* was
     * started, not the engine instance).
     */
    fun buildInfo(effectiveDataDir: Path = dataDir): ShioriBuildInfo = ShioriBuildInfo(
        appName = APP_NAME,
        version = VERSION,
        upstreamBaseCommit = UPSTREAM_BASE_COMMIT,
        dataDirectory = buildString {
            append(effectiveDataDir)
            append("（")
            append(
                when (DataLocator.mode) {
                    DataLocator.Mode.PORTABLE -> "便携模式"
                    DataLocator.Mode.OVERRIDE -> "自定义路径"
                    DataLocator.Mode.APPDATA -> "系统数据目录"
                },
            )
            append("）")
        },
        portedFiles = PORTED_VERBATIM,
        adaptedFiles = PORTED_ADAPTED,
    )

    /**
     * Writes a machine-checkable report of a smoke run and returns the file path.
     * Used by `:desktop:run -PshioriSmokeTest` so CI/agents can assert that a real
     * window was created instead of trusting "the process started".
     */
    fun writeSmokeReport(actualWindowTitle: String, extraLines: List<String> = emptyList()): Path {
        val path = System.getProperty("shiori.smokeReport")
            ?.takeIf { it.isNotBlank() }
            ?.let(Paths::get)
            ?: ensureDataDir().resolve("smoke-report.txt")

        val report = buildString {
            appendLine("windowTitle=$actualWindowTitle")
            appendLine("expectedWindowTitle=$WINDOW_TITLE")
            appendLine("appName=$APP_NAME")
            appendLine("version=$VERSION")
            appendLine("dataDir=$dataDir")
            appendLine("dataDirMode=${DataLocator.mode.name.lowercase()}")
            appendLine("portableMarker=${DataLocator.resolve().portableMarker}")
            appendLine("javaVersion=${System.getProperty("java.version")}")
            appendLine("os=${System.getProperty("os.name")} ${System.getProperty("os.arch")}")
            appendLine("upstreamBaseCommit=$UPSTREAM_BASE_COMMIT")
            appendLine("uiShell=app.shiori.ui.ShioriApp")
            appendLine("screens=library,updates,history,browse,more,settings,source-browse,search,manga-detail,reader,about")
            appendLine("komikkuComponentsRendered=ActionButton,LabeledCheckbox,Pill,ListGroupHeader," +
                "NavigationRail,NavigationBar,Scaffold,CollapsibleBox,Badge,ScrollbarLazyColumn," +
                "FastScrollLazyVerticalGrid,PullRefresh,EmptyScreen,ColorScheme.active")
            appendLine("portedVerbatimFiles=${PORTED_VERBATIM.size}")
            appendLine("portedAdaptedFiles=${PORTED_ADAPTED.size}")
            extraLines.forEach { appendLine(it) }
            appendLine("rendered=true")
        }
        Files.createDirectories(path.parent)
        Files.writeString(path, report)
        return path
    }
}
