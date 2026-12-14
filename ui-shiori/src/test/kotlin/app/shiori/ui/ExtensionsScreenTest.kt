package app.shiori.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.runComposeUiTest
import app.shiori.ui.data.DemoCatalogue
import app.shiori.ui.data.DemoLibraryStore
import app.shiori.ui.data.ExtensionInstallUiResult
import app.shiori.ui.data.ExtensionManager
import app.shiori.ui.data.ExtensionSettingsUi
import app.shiori.ui.data.ExtensionSettingsUpdateUi
import app.shiori.ui.data.ExtensionUninstallUiResult
import app.shiori.ui.data.InstalledExtensionUi
import app.shiori.ui.model.ShioriBuildInfo
import app.shiori.ui.theme.ShioriTheme
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * T22 UI acceptance for 设置 → 扩展.
 *
 * Drives the real screens and the real navigation; only the `ExtensionManager` seam is fake, which
 * is exactly the boundary the desktop runtime implements over IPC. The assertions cover what the
 * user must be able to do: pick a file, install, see the source count/entry appear, refuse a
 * duplicate with a distinguishable reason, survive a class-load failure, and uninstall.
 */
@OptIn(ExperimentalTestApi::class)
class ExtensionsScreenTest {

    private val buildInfo = ShioriBuildInfo(
        appName = "Shiori",
        version = "1.0.0",
        upstreamBaseCommit = "815e1370eba51eb65cb781f41679e192389a3be0",
        dataDirectory = "C:/Users/test/AppData/Roaming/Shiori",
    )

    private class FakeExtensionManager : ExtensionManager {
        override val directory: String = "C:/data/extensions"

        var installedList = mutableListOf(
            InstalledExtensionUi(
                packageName = "eu.kanade.tachiyomi.extension.zh.copymanga",
                versionName = "1.4.79",
                fileName = "tachiyomi-zh.copymanga-v1.4.79.jar",
                displayName = "Tachiyomi: CopyManga",
                lang = "zh",
                sourceNames = listOf("拷贝漫画"),
                loaded = true,
                loadError = null,
            ),
        )

        val installedPaths = mutableListOf<String>()
        val uninstalledPackages = mutableListOf<String>()

        var installOutcome: (String) -> ExtensionInstallUiResult = { path ->
            ExtensionInstallUiResult(
                ok = false,
                code = "INTERNAL_ERROR",
                message = "unexpected install call for $path",
            )
        }
        var uninstallOutcome: (String) -> ExtensionUninstallUiResult = { pkg ->
            ExtensionUninstallUiResult(
                ok = false,
                code = "INTERNAL_ERROR",
                message = "unexpected uninstall call for $pkg",
                packageName = pkg,
            )
        }

        override suspend fun installed(): List<InstalledExtensionUi> = installedList.toList()

        override suspend fun install(filePath: String): ExtensionInstallUiResult {
            installedPaths += filePath
            return installOutcome(filePath)
        }

        override suspend fun uninstall(packageName: String): ExtensionUninstallUiResult {
            uninstalledPackages += packageName
            return uninstallOutcome(packageName)
        }

        // T23 added the extension-settings surface to the seam; this fake does not exercise it, but
        // it has to satisfy the interface (the T22 tests only cover install/uninstall).
        override suspend fun preferences(sourceId: String): ExtensionSettingsUi =
            ExtensionSettingsUi(sourceId = sourceId, sourceName = "", supported = false)

        override suspend fun setPreference(
            sourceId: String,
            key: String,
            value: String?,
            values: List<String>?,
        ): ExtensionSettingsUpdateUi = ExtensionSettingsUpdateUi(
            ok = false,
            code = "UNSUPPORTED",
            message = "test fake",
        )
    }

    @Composable
    private fun App(manager: ExtensionManager, pickedPath: String?) {
        ShioriTheme {
            ShioriApp(
                catalogue = DemoCatalogue(latencyMillis = 0),
                libraryStore = DemoLibraryStore(),
                buildInfo = buildInfo,
                extensions = manager,
                pickExtensionFile = { pickedPath },
            )
        }
    }

    private fun ComposeUiTest.openExtensions() {
        onNodeWithTag(ShioriTestTags.railItem("more")).performClick()
        onNodeWithTag(ShioriTestTags.MORE_SETTINGS_ENTRY).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.SETTINGS_SCREEN).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag(ShioriTestTags.SETTINGS_ROW_BROWSE).performScrollTo().performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.EXTENSIONS_SCREEN).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun listsInstalledExtensionsWithPackageVersionAndSources() = runComposeUiTest {
        setContent { App(FakeExtensionManager(), pickedPath = null) }
        openExtensions()

        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(
                ShioriTestTags.extensionRow("eu.kanade.tachiyomi.extension.zh.copymanga"),
            ).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithText("Tachiyomi: CopyManga").assertExists()
        onNodeWithText("版本 1.4.79", substring = true).assertExists()
        onNodeWithText("拷贝漫画", substring = true).assertExists()
    }

    @Test
    fun emptyStateTellsTheUserHowToInstall() = runComposeUiTest {
        val manager = FakeExtensionManager().apply { installedList = mutableListOf() }
        setContent { App(manager, pickedPath = null) }
        openExtensions()

        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.EXTENSIONS_EMPTY).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithText("还没有安装任何扩展").assertExists()
    }

    @Test
    fun installReportsTheNewSourceWithoutRestart() = runComposeUiTest {
        val manager = FakeExtensionManager()
        manager.installOutcome = { path ->
            assertEquals("C:/Users/test/Downloads/picacomic.apk", path)
            manager.installedList += InstalledExtensionUi(
                packageName = "eu.kanade.tachiyomi.extension.zh.picacomic",
                versionName = "1.4.8",
                fileName = "tachiyomi-zh.picacomic-v1.4.8.jar",
                displayName = "Tachiyomi: Picacomic",
                lang = "zh",
                sourceNames = listOf("哔咔漫画"),
                loaded = true,
                loadError = null,
            )
            ExtensionInstallUiResult(
                ok = true,
                code = "INSTALLED",
                message = "安装成功：eu.kanade.tachiyomi.extension.zh.picacomic（源：哔咔漫画）",
                packageName = "eu.kanade.tachiyomi.extension.zh.picacomic",
                versionName = "1.4.8",
                addedSources = listOf("哔咔漫画"),
            )
        }
        setContent { App(manager, pickedPath = "C:/Users/test/Downloads/picacomic.apk") }
        openExtensions()

        onNodeWithTag(ShioriTestTags.EXTENSIONS_INSTALL).performClick()
        waitUntil(timeoutMillis = 5_000) { manager.installedPaths.isNotEmpty() }
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.EXTENSIONS_RESULT).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithText("安装成功", substring = true).assertExists()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(
                ShioriTestTags.extensionRow("eu.kanade.tachiyomi.extension.zh.picacomic"),
            ).fetchSemanticsNodes().isNotEmpty()
        }
        // The source name appears both in the result banner and in the new row.
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithText("哔咔漫画", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(listOf("C:/Users/test/Downloads/picacomic.apk"), manager.installedPaths)
    }

    @Test
    fun duplicateInstallShowsTheSameVersionReason() = runComposeUiTest {
        val manager = FakeExtensionManager()
        manager.installOutcome = {
            ExtensionInstallUiResult(
                ok = false,
                code = "ALREADY_INSTALLED",
                message = "已安装相同版本（1.4.79）：tachiyomi-zh.copymanga-v1.4.79.jar；未写入任何文件",
            )
        }
        setContent { App(manager, pickedPath = "C:/extensions/copymanga.apk") }
        openExtensions()

        onNodeWithTag(ShioriTestTags.EXTENSIONS_INSTALL).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.EXTENSIONS_RESULT).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithText("已安装相同版本", substring = true).assertExists()
        // The existing row is still there exactly once — no duplicate entry was created.
        onNodeWithTag(
            ShioriTestTags.extensionRow("eu.kanade.tachiyomi.extension.zh.copymanga"),
        ).assertExists()
    }

    @Test
    fun classLoadFailureIsReportedAndTheScreenStaysUsable() = runComposeUiTest {
        val manager = FakeExtensionManager()
        manager.installOutcome = {
            ExtensionInstallUiResult(
                ok = false,
                code = "CLASS_LOAD_FAILED",
                message = "扩展无法实例化：komga.jar：cannot instantiate Komga（混淆）",
            )
        }
        setContent { App(manager, pickedPath = "C:/extensions/komga.apk") }
        openExtensions()

        onNodeWithTag(ShioriTestTags.EXTENSIONS_INSTALL).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.EXTENSIONS_RESULT).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithText("类加载失败", substring = true).assertExists()
        // Still on the extensions screen with the existing list intact.
        onNodeWithTag(ShioriTestTags.EXTENSIONS_SCREEN).assertExists()
        onNodeWithTag(
            ShioriTestTags.extensionRow("eu.kanade.tachiyomi.extension.zh.copymanga"),
        ).assertExists()
    }

    @Test
    fun uninstallAsksForConfirmationAndRemovesTheRow() = runComposeUiTest {
        val manager = FakeExtensionManager()
        manager.uninstallOutcome = { pkg ->
            manager.installedList.removeAll { it.packageName == pkg }
            ExtensionUninstallUiResult(
                ok = true,
                code = "UNINSTALLED",
                message = "已卸载 $pkg",
                packageName = pkg,
                removedSources = listOf("拷贝漫画"),
            )
        }
        setContent { App(manager, pickedPath = null) }
        openExtensions()

        val packageName = "eu.kanade.tachiyomi.extension.zh.copymanga"
        onNodeWithTag(ShioriTestTags.extensionUninstall(packageName)).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.EXTENSIONS_UNINSTALL_CONFIRM).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag(ShioriTestTags.EXTENSIONS_UNINSTALL_CONFIRM).performClick()
        waitUntil(timeoutMillis = 5_000) { manager.uninstalledPackages.isNotEmpty() }
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.extensionRow(packageName)).fetchSemanticsNodes().isEmpty()
        }
        assertEquals(listOf(packageName), manager.uninstalledPackages)
        onNodeWithTag(ShioriTestTags.EXTENSIONS_EMPTY).assertExists()
    }
}
