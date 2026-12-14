package app.shiori.ui.screens.settings

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import app.shiori.ui.ShioriTestTags
import app.shiori.ui.platform.LocalShioriStrings
import app.shiori.ui.reader.ReaderDisplayMode
import app.shiori.ui.settings.LocalShioriSettingsStore
import app.shiori.ui.settings.TapZoneMode

/**
 * 阅读器 — defaults the reader actually uses.
 *
 * Consumers:
 *  - mode / direction / max zoom / tap zone are the *same* preferences `ReaderDataBridge` reads
 *    when a chapter opens, and the reader's own toggles write back to them;
 *  - max zoom clamps `ReaderZoomState` and the persisted zoom;
 *  - tap zone changes `SinglePageViewer`'s hit regions.
 *
 * Brightness is not offered: desktops control brightness outside the app, so an in-app slider
 * would be a dead control (stated on the page).
 */
@Composable
fun ReaderSettingsScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalShioriStrings.current
    SettingsScaffold(
        title = strings.settingsReader,
        onBack = onBack,
        modifier = modifier,
        screenTag = ShioriTestTags.SETTINGS_READER_SCREEN,
    ) {
        ReaderSettingsContent()
    }
}

/** T36: the page body, embeddable in the two-pane right pane. */
@Composable
fun ColumnScope.ReaderSettingsContent() {
    val strings = LocalShioriStrings.current
    val store = LocalShioriSettingsStore.current
    val settings by store.settings.collectAsState()

    SettingsSection(title = strings.settingsReader)
    // T79: 默认阅读模式 is the six upstream values (`ReaderDisplayMode`). The direction is part of
    // the mode now (left-to-right / right-to-left), exactly like upstream, so the old separate
    // direction row is gone — two knobs for one axis would let the page contradict itself.
    SettingsChoiceRow(
        title = strings.defaultReaderMode,
        options = listOf(
            ReaderDisplayMode.DEFAULT to strings.readingModeDefault,
            ReaderDisplayMode.LEFT_TO_RIGHT to strings.readingModeLtr,
            ReaderDisplayMode.RIGHT_TO_LEFT to strings.readingModeRtl,
            ReaderDisplayMode.VERTICAL to strings.readingModeVertical,
            ReaderDisplayMode.WEBTOON to strings.readingModeWebtoon,
            ReaderDisplayMode.CONTINUOUS_VERTICAL to strings.readingModeContinuousVertical,
        ),
        selected = settings.readerMode,
        onSelect = store::setReaderMode,
        testPrefix = "reader-mode",
    )

    SettingsChoiceRow(
        title = strings.readerMaxZoom,
        options = listOf(2, 3, 4, 5, 6).map { it.toFloat() to strings.readerZoomOption(it) },
        selected = settings.readerMaxZoom,
        onSelect = store::setReaderMaxZoom,
        testPrefix = "reader-zoom",
    )

    SettingsChoiceRow(
        title = strings.readerTapZone,
        options = listOf(
            TapZoneMode.THIRDS to strings.tapZoneThirds,
            TapZoneMode.HALVES to strings.tapZoneHalves,
            TapZoneMode.DISABLED to strings.tapZoneDisabled,
        ),
        selected = settings.tapZoneMode,
        onSelect = store::setTapZoneMode,
        testPrefix = "reader-tap-zone",
    )

    SettingsNote(text = strings.readerSettingsAppliedOnOpen)
    SettingsNote(text = strings.readerBrightnessNote)
}
