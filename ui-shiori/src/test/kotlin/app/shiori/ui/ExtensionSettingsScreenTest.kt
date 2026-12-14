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
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.runComposeUiTest
import app.shiori.ui.data.DemoCatalogue
import app.shiori.ui.data.DemoLibraryStore
import app.shiori.ui.data.ExtensionInstallUiResult
import app.shiori.ui.data.ExtensionManager
import app.shiori.ui.data.ExtensionPreferenceChoice
import app.shiori.ui.data.ExtensionPreferenceItem
import app.shiori.ui.data.ExtensionPreferenceKind
import app.shiori.ui.data.ExtensionSettingsUi
import app.shiori.ui.data.ExtensionSettingsUpdateUi
import app.shiori.ui.data.ExtensionUninstallUiResult
import app.shiori.ui.data.InstalledExtensionUi
import app.shiori.ui.model.ShioriBuildInfo
import app.shiori.ui.screens.settings.ExtensionSettingsScreen
import app.shiori.ui.theme.ShioriTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T23 UI acceptance for 设置 → 扩展 → 设置.
 *
 * The real screens and real navigation run against a fake [ExtensionManager]; the seam is exactly
 * what the desktop runtime implements over IPC. Assertions cover the full preference tree (group,
 * list, boolean, text, multi-select), immediate writes, diagnostics, and the "no settings → no
 * entry" rule.
 */
@OptIn(ExperimentalTestApi::class)
class ExtensionSettingsScreenTest {

    private val buildInfo = ShioriBuildInfo(
        appName = "Shiori",
        version = "1.0.0",
        upstreamBaseCommit = "815e1370eba51eb65cb781f41679e192389a3be0",
        dataDirectory = "C:/Users/test/AppData/Roaming/Shiori",
    )

    private fun screenState(
        enabled: String = "true",
        domain: String = "www.copy4000.com",
        token: String = "",
        tags: List<String> = listOf("action"),
        domainVisible: Boolean = true,
        diagnostics: List<String> = emptyList(),
        supported: Boolean = true,
    ): ExtensionSettingsUi = ExtensionSettingsUi(
        sourceId = "42",
        sourceName = "拷贝漫画",
        supported = supported,
        items = listOf(
            ExtensionPreferenceItem(
                key = null,
                kind = ExtensionPreferenceKind.GROUP,
                title = "网络",
                summary = null,
                enabled = true,
                visible = true,
                defaultValue = null,
                defaultValues = emptyList(),
                value = null,
                values = emptyList(),
                choices = emptyList(),
                children = listOf(
                    ExtensionPreferenceItem(
                        key = "enabled",
                        kind = ExtensionPreferenceKind.BOOLEAN,
                        title = "启用",
                        summary = "总开关",
                        enabled = true,
                        visible = true,
                        defaultValue = "true",
                        defaultValues = emptyList(),
                        value = enabled,
                        values = emptyList(),
                        choices = emptyList(),
                        children = emptyList(),
                    ),
                    ExtensionPreferenceItem(
                        key = "domain",
                        kind = ExtensionPreferenceKind.LIST,
                        title = "站点",
                        summary = null,
                        enabled = true,
                        visible = domainVisible,
                        defaultValue = "www.copy4000.com",
                        defaultValues = emptyList(),
                        value = domain,
                        values = emptyList(),
                        choices = listOf(
                            ExtensionPreferenceChoice("www.copy4000.com", "大陸專線4"),
                            ExtensionPreferenceChoice("www.mangacopy.com", "國際服"),
                        ),
                        children = emptyList(),
                    ),
                ),
            ),
            ExtensionPreferenceItem(
                key = "token",
                kind = ExtensionPreferenceKind.TEXT,
                title = "令牌",
                summary = "登录令牌",
                enabled = true,
                visible = true,
                defaultValue = "",
                defaultValues = emptyList(),
                value = token,
                values = emptyList(),
                choices = emptyList(),
                children = emptyList(),
            ),
            ExtensionPreferenceItem(
                key = "tags",
                kind = ExtensionPreferenceKind.MULTI_SELECT,
                title = "标签",
                summary = null,
                enabled = true,
                visible = true,
                defaultValue = null,
                defaultValues = listOf("action"),
                value = null,
                values = tags,
                choices = listOf(
                    ExtensionPreferenceChoice("action", "动作"),
                    ExtensionPreferenceChoice("romance", "恋爱"),
                ),
                children = emptyList(),
            ),
        ),
        diagnostics = diagnostics,
        readOnlyReason = if (supported) null else "扩展没有可编辑的设置项",
    )

    private inner class FakeExtensionManager(
        var installedList: MutableList<InstalledExtensionUi> = mutableListOf(),
    ) : ExtensionManager {
        override val directory: String = "C:/data/extensions"
        var state: ExtensionSettingsUi = ExtensionSettingsUi("42", "拷贝漫画", false, readOnlyReason = "none")
        val writes = mutableListOf<Triple<String, String?, List<String>?>>()

        override suspend fun installed(): List<InstalledExtensionUi> = installedList.toList()

        override suspend fun install(filePath: String): ExtensionInstallUiResult =
            ExtensionInstallUiResult(ok = false, code = "UNSUPPORTED", message = "unused")

        override suspend fun uninstall(packageName: String): ExtensionUninstallUiResult =
            ExtensionUninstallUiResult(ok = false, code = "UNSUPPORTED", message = "unused", packageName = packageName)

        override suspend fun preferences(sourceId: String): ExtensionSettingsUi = state

        override suspend fun setPreference(
            sourceId: String,
            key: String,
            value: String?,
            values: List<String>?,
        ): ExtensionSettingsUpdateUi {
            writes += Triple(key, value, values)
            state = applyWrite(state, key, value, values)
            return ExtensionSettingsUpdateUi(ok = true, code = "UPDATED", message = "已保存 $key", screen = state)
        }
    }

    private fun applyWrite(
        screen: ExtensionSettingsUi,
        key: String,
        value: String?,
        values: List<String>?,
    ): ExtensionSettingsUi = screen.copy(
        items = screen.items.map { item ->
            when {
                item.key == key && item.kind == ExtensionPreferenceKind.BOOLEAN -> item.copy(value = value)
                item.key == key && item.kind == ExtensionPreferenceKind.LIST -> item.copy(value = value)
                item.key == key && item.kind == ExtensionPreferenceKind.TEXT -> item.copy(value = value)
                item.key == key && item.kind == ExtensionPreferenceKind.MULTI_SELECT -> item.copy(values = values.orEmpty())
                else -> item.copy(
                    children = item.children.map { child ->
                        when {
                            child.key == key && child.kind == ExtensionPreferenceKind.BOOLEAN -> child.copy(value = value)
                            child.key == key && child.kind == ExtensionPreferenceKind.LIST -> child.copy(value = value)
                            else -> child
                        }
                    },
                )
            }
        },
    )

    @Composable
    private fun SettingsPage(manager: ExtensionManager) {
        ShioriTheme {
            ExtensionSettingsScreen(
                manager = manager,
                sourceId = "42",
                sourceName = "拷贝漫画",
                onBack = {},
            )
        }
    }

    private fun ComposeUiTest.waitForScreen() {
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.EXTENSION_SETTINGS_SCREEN).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun rendersGroupsBooleanListTextAndMultiSelect() = runComposeUiTest {
        val manager = FakeExtensionManager().apply { state = screenState() }
        setContent { SettingsPage(manager) }
        waitForScreen()

        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.EXTENSION_SETTINGS_LIST).fetchSemanticsNodes().isNotEmpty()
        }
        // group header + boolean/list/text/multi rows
        onNodeWithText("网络").assertExists()
        onNodeWithTag(ShioriTestTags.extensionPreferenceRow("enabled")).assertExists()
        onNodeWithTag(ShioriTestTags.extensionPreferenceRow("domain")).assertExists()
        onNodeWithTag(ShioriTestTags.extensionPreferenceRow("token")).assertExists()
        onNodeWithTag(ShioriTestTags.extensionPreferenceRow("tags")).assertExists()
        onNodeWithText("大陸專線4", substring = true).assertExists()
    }

    @Test
    fun togglingBooleanWritesImmediately() = runComposeUiTest {
        val manager = FakeExtensionManager().apply { state = screenState(enabled = "true") }
        setContent { SettingsPage(manager) }
        waitForScreen()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.extensionPreferenceToggle("enabled")).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag(ShioriTestTags.extensionPreferenceToggle("enabled")).performClick()
        waitUntil(timeoutMillis = 5_000) { manager.writes.isNotEmpty() }
        assertEquals(Triple("enabled", "false", null), manager.writes.first())
    }

    @Test
    fun choosingAnotherListOptionWritesIt() = runComposeUiTest {
        val manager = FakeExtensionManager().apply { state = screenState() }
        setContent { SettingsPage(manager) }
        waitForScreen()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.extensionPreferenceRow("domain")).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag(ShioriTestTags.extensionPreferenceRow("domain")).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(
                ShioriTestTags.extensionPreferenceOption("domain", "www.mangacopy.com"),
            ).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag(ShioriTestTags.extensionPreferenceOption("domain", "www.mangacopy.com")).performClick()
        waitUntil(timeoutMillis = 5_000) { manager.writes.isNotEmpty() }
        assertEquals(Triple("domain", "www.mangacopy.com", null), manager.writes.first())
        // The row now shows the new choice's label.
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithText("國際服", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun editingTextOpensDialogAndWrites() = runComposeUiTest {
        val manager = FakeExtensionManager().apply { state = screenState(token = "old") }
        setContent { SettingsPage(manager) }
        waitForScreen()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.extensionPreferenceEdit("token")).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag(ShioriTestTags.extensionPreferenceEdit("token")).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.EXTENSION_SETTINGS_TEXT_FIELD).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag(ShioriTestTags.EXTENSION_SETTINGS_TEXT_FIELD).performTextReplacement("new-token")
        onNodeWithTag(ShioriTestTags.EXTENSION_SETTINGS_TEXT_SAVE).performClick()
        waitUntil(timeoutMillis = 5_000) { manager.writes.isNotEmpty() }
        assertEquals(Triple("token", "new-token", null), manager.writes.first())
    }

    @Test
    fun togglingMultiSelectWritesTheWholeSet() = runComposeUiTest {
        val manager = FakeExtensionManager().apply { state = screenState(tags = listOf("action")) }
        setContent { SettingsPage(manager) }
        waitForScreen()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.extensionPreferenceRow("tags")).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag(ShioriTestTags.extensionPreferenceRow("tags")).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(
                ShioriTestTags.extensionPreferenceMultiOption("tags", "romance"),
            ).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag(ShioriTestTags.extensionPreferenceMultiOption("tags", "romance")).performClick()
        waitUntil(timeoutMillis = 5_000) { manager.writes.isNotEmpty() }
        val write = manager.writes.first()
        assertEquals("tags", write.first)
        assertEquals(listOf("action", "romance"), write.third)
    }

    @Test
    fun invisibleDependentPreferenceIsNotRendered() = runComposeUiTest {
        val manager = FakeExtensionManager().apply { state = screenState(domainVisible = false) }
        setContent { SettingsPage(manager) }
        waitForScreen()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.extensionPreferenceRow("enabled")).fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(
            onAllNodesWithTag(ShioriTestTags.extensionPreferenceRow("domain")).fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun unsupportedExtensionShowsTheReasonInsteadOfControls() = runComposeUiTest {
        val manager = FakeExtensionManager().apply { state = screenState(supported = false) }
        setContent { SettingsPage(manager) }
        waitForScreen()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithText("扩展没有可编辑的设置项").fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(
            onAllNodesWithTag(ShioriTestTags.EXTENSION_SETTINGS_LIST).fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun mappingDiagnosticsAreVisible() = runComposeUiTest {
        val manager = FakeExtensionManager().apply {
            state = screenState(diagnostics = listOf("跳过不支持的偏好类型：com.example.X key=custom"))
        }
        setContent { SettingsPage(manager) }
        waitForScreen()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithText("跳过不支持的偏好类型", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithText("1 个设置项无法映射，已跳过（详见诊断）").assertExists()
    }

    @Test
    fun nonConfigurableExtensionHasNoSettingsButtonButConfigurableOneDoes() = runComposeUiTest {
        val manager = FakeExtensionManager(
            installedList = mutableListOf(
                InstalledExtensionUi(
                    packageName = "eu.kanade.tachiyomi.extension.zh.copymanga",
                    versionName = "1.4.79",
                    fileName = "copymanga.jar",
                    displayName = "CopyManga",
                    lang = "zh",
                    sourceNames = listOf("拷贝漫画"),
                    sourceIds = listOf("42"),
                    isConfigurable = true,
                    loaded = true,
                    loadError = null,
                ),
                InstalledExtensionUi(
                    packageName = "eu.kanade.tachiyomi.extension.all.plain",
                    versionName = "1.0.0",
                    fileName = "plain.jar",
                    displayName = "Plain",
                    lang = "all",
                    sourceNames = listOf("纯源"),
                    sourceIds = listOf("43"),
                    isConfigurable = false,
                    loaded = true,
                    loadError = null,
                ),
            ),
        )
        setContent {
            ShioriTheme {
                ShioriApp(
                    catalogue = DemoCatalogue(latencyMillis = 0),
                    libraryStore = DemoLibraryStore(),
                    buildInfo = buildInfo,
                    extensions = manager,
                    pickExtensionFile = { null },
                )
            }
        }
        onNodeWithTag(ShioriTestTags.railItem("more")).performClick()
        onNodeWithTag(ShioriTestTags.MORE_SETTINGS_ENTRY).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.SETTINGS_SCREEN).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag(ShioriTestTags.SETTINGS_ROW_BROWSE).performScrollTo().performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(
                ShioriTestTags.extensionRow("eu.kanade.tachiyomi.extension.zh.copymanga"),
            ).fetchSemanticsNodes().isNotEmpty()
        }

        onNodeWithTag(
            ShioriTestTags.extensionSettingsButton("eu.kanade.tachiyomi.extension.zh.copymanga"),
        ).assertExists()
        assertTrue(
            onAllNodesWithTag(
                ShioriTestTags.extensionSettingsButton("eu.kanade.tachiyomi.extension.all.plain"),
            ).fetchSemanticsNodes().isEmpty(),
        )

        // Opening it navigates to the settings page of the first source.
        onNodeWithTag(
            ShioriTestTags.extensionSettingsButton("eu.kanade.tachiyomi.extension.zh.copymanga"),
        ).performClick()
        waitUtilSettingsScreen()
    }

    private fun ComposeUiTest.waitUtilSettingsScreen() {
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.EXTENSION_SETTINGS_SCREEN).fetchSemanticsNodes().isNotEmpty()
        }
    }
}

