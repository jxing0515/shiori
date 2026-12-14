package app.shiori.ui.screens.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import app.shiori.ui.ShioriTestTags
import app.shiori.ui.data.ExtensionManager
import app.shiori.ui.platform.LocalShioriStrings
import app.shiori.ui.settings.LocalShioriSettingsStore
import app.shiori.ui.settings.SettingsKeys

/**
 * 浏览 (T36) — upstream's browser/extension category: 图源 · 插件 · 全局搜索.
 *
 * The T15 "扩展" entry is promoted into this category (same page body, now embedded), and the
 * global-search setting lives beside it:
 *
 *  - 同时搜索的源数量 ([SettingsKeys.SEARCH_CONCURRENCY]) is a *real* control: `SearchScreen` runs
 *    every per-source search under a semaphore of this size, so the value bounds the fan-out on the
 *    next search. It is persisted, so it survives a restart.
 */
@Composable
fun BrowseSettingsScreen(
    manager: ExtensionManager,
    pickExtensionFile: () -> String?,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenSettings: ((sourceId: String, sourceName: String) -> Unit)? = null,
) {
    val strings = LocalShioriStrings.current
    SettingsScaffold(
        title = strings.settingsBrowse,
        onBack = onBack,
        modifier = modifier,
    ) {
        BrowseSettingsContent(
            manager = manager,
            pickExtensionFile = pickExtensionFile,
            onOpenSettings = onOpenSettings,
        )
    }
}

/** T36: the page body, embeddable in the two-pane right pane. */
@Composable
fun ColumnScope.BrowseSettingsContent(
    manager: ExtensionManager,
    pickExtensionFile: () -> String?,
    onOpenSettings: ((sourceId: String, sourceName: String) -> Unit)? = null,
) {
    val strings = LocalShioriStrings.current
    val store = LocalShioriSettingsStore.current
    val settings by store.settings.collectAsState()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(ShioriTestTags.SETTINGS_BROWSE_SCREEN),
    ) {
        SettingsSection(title = strings.browseSourcesSection)
        SettingsNote(text = strings.browseSourcesHint)

        // The T22 extension manager, unchanged, now living inside 浏览.
        ExtensionsContent(
            manager = manager,
            pickExtensionFile = pickExtensionFile,
            onOpenSettings = onOpenSettings,
        )

        SettingsSection(title = strings.browseGlobalSearchSection)
        SettingsChoiceRow(
            title = strings.searchConcurrency,
            summary = strings.searchConcurrencySummary,
            options = (SettingsKeys.MIN_SEARCH_CONCURRENCY..SettingsKeys.MAX_SEARCH_CONCURRENCY)
                .map { it to "$it" },
            selected = settings.searchConcurrency,
            onSelect = store::setSearchConcurrency,
            testPrefix = "search-concurrency",
        )
        SettingsNote(text = strings.searchConcurrencyHint)
        SettingsNote(text = strings.browseGlobalSearchNote)
    }
}
