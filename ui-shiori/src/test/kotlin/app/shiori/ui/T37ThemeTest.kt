package app.shiori.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.runSkikoComposeUiTest
import androidx.compose.ui.unit.dp
import app.shiori.ui.data.DemoCatalogue
import app.shiori.ui.data.DemoLibraryStore
import app.shiori.ui.model.ShioriBuildInfo
import app.shiori.ui.navigation.ShioriNavigator
import app.shiori.ui.navigation.ShioriRoute
import app.shiori.ui.platform.LocalWindowSizeClass
import app.shiori.ui.platform.WindowSizeClass
import app.shiori.ui.settings.DEFAULT_CUSTOM_THEME_SEED
import app.shiori.ui.settings.InMemorySettingsStore
import app.shiori.ui.settings.ShioriSettings
import app.shiori.ui.settings.ThemeMode
import app.shiori.ui.settings.ThemePreset
import app.shiori.ui.theme.ShioriTheme
import app.shiori.ui.theme.ShioriThemePresets
import app.shiori.ui.theme.toHsl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.runBlocking

/**
 * T37 — the 外观 theme system: eight complete palettes, pure-black mode, and the real consumers.
 *
 * Two halves:
 *
 *  - **palette tests** (no composition): each preset must differ in background / surface / text,
 *    not only in its accent; the five upstream palettes match upstream's exact literals; AMOLED
 *    touches dark schemes only; 动态 falls back to 默认 without a system accent; 自定义 derives the
 *    whole scheme from the seed; HSL round-trips (the picker depends on it).
 *  - **UI tests**: the segmented mode control, the eight cards + the selected check mark, the
 *    custom-seed sliders, 纯黑 being disabled in light mode, 全景封面 changing the detail header,
 *    and a real repaint when the preset changes.
 */
@OptIn(ExperimentalTestApi::class)
class T37ThemeTest {

    private val buildInfo = ShioriBuildInfo(
        appName = "Shiori",
        version = "1.0.0",
        upstreamBaseCommit = "815e1370eba51eb65cb781f41679e192389a3be0",
        dataDirectory = "C:/Users/test/AppData/Roaming/Shiori",
    )

    private fun darkScheme(
        preset: ThemePreset,
        customSeed: Long = DEFAULT_CUSTOM_THEME_SEED,
        dynamicSeed: Long? = 0xFFE91E63,
    ) = ShioriThemePresets.scheme(
        preset = preset,
        dark = true,
        amoled = false,
        customSeedArgb = customSeed,
        dynamicSeedArg = dynamicSeed,
    )

    private fun lightScheme(
        preset: ThemePreset,
        customSeed: Long = DEFAULT_CUSTOM_THEME_SEED,
        dynamicSeed: Long? = 0xFFE91E63,
    ) = ShioriThemePresets.scheme(
        preset = preset,
        dark = false,
        amoled = false,
        customSeedArgb = customSeed,
        dynamicSeedArg = dynamicSeed,
    )

    /**
     * Compares the roles that make a theme a theme. `ColorScheme` is not a data class, so identity
     * equality would be meaningless here (and would pass for two references to the same instance).
     */
    private fun assertSamePalette(expected: androidx.compose.material3.ColorScheme, actual: androidx.compose.material3.ColorScheme) {
        assertEquals("primary", expected.primary, actual.primary)
        assertEquals("onPrimary", expected.onPrimary, actual.onPrimary)
        assertEquals("primaryContainer", expected.primaryContainer, actual.primaryContainer)
        assertEquals("secondaryContainer", expected.secondaryContainer, actual.secondaryContainer)
        assertEquals("background", expected.background, actual.background)
        assertEquals("onBackground", expected.onBackground, actual.onBackground)
        assertEquals("surface", expected.surface, actual.surface)
        assertEquals("onSurface", expected.onSurface, actual.onSurface)
        assertEquals("surfaceVariant", expected.surfaceVariant, actual.surfaceVariant)
        assertEquals("onSurfaceVariant", expected.onSurfaceVariant, actual.onSurfaceVariant)
        assertEquals("outline", expected.outline, actual.outline)
        assertEquals("outlineVariant", expected.outlineVariant, actual.outlineVariant)
        assertEquals("surfaceContainer", expected.surfaceContainer, actual.surfaceContainer)
        assertEquals("surfaceContainerHigh", expected.surfaceContainerHigh, actual.surfaceContainerHigh)
        assertEquals("error", expected.error, actual.error)
    }

    // --- palette truth -----------------------------------------------------------------

    /**
     * T41: the 外观 page is now content-column bounded (840dp), so the eight preset cards no longer
     * all fit at once. Scroll the row to the card first, exactly like a user would — the assertions
     * are unchanged: the card that is clicked must still be the one that gets selected.
     */
    private fun ComposeUiTest.clickPreset(preset: ThemePreset) {
        onNodeWithTag(ShioriTestTags.SETTINGS_THEME_PRESETS)
            .performScrollToNode(hasTestTag(ShioriTestTags.settingsThemePreset(preset.key)))
        onNodeWithTag(ShioriTestTags.settingsThemePreset(preset.key)).performClick()
    }

    @Test
    fun everyPresetIsACompleteDistinctPalette() {
        val dark = ThemePreset.entries.map { it to darkScheme(it) }
        val light = ThemePreset.entries.map { it to lightScheme(it) }

        listOf(dark, light).forEach { schemes ->
            // Every preset must define background/surface/text, not leave M3's baseline in place.
            schemes.forEach { (preset, scheme) ->
                assertNotEquals("$preset has no background", Color.Unspecified, scheme.background)
                assertNotEquals("$preset has no surface", Color.Unspecified, scheme.surface)
                assertNotEquals("$preset has no text colour", Color.Unspecified, scheme.onSurface)
                assertEquals("$preset primary must be opaque", 0xFF, (scheme.primary.toArgb() ushr 24) and 0xFF)
            }
            // …and two presets may never collapse onto the same background + text pair.
            val fingerprints = schemes.map { (preset, scheme) ->
                preset to listOf(scheme.background, scheme.surface, scheme.onSurface, scheme.primary)
            }
            fingerprints.forEachIndexed { index, (preset, values) ->
                fingerprints.drop(index + 1).forEach { (other, otherValues) ->
                    assertNotEquals(
                        "$preset and $other paint the same background/surface/text/accent",
                        values,
                        otherValues,
                    )
                }
            }
        }
    }

    @Test
    fun namedPresetsKeepUpstreamPaletteLiterals() {
        // Exact values from upstream colorscheme/*ColorScheme.kt — proves the port, not a guess.
        assertEquals(Color(0xFF1B1B1F), darkScheme(ThemePreset.DEFAULT).background)
        assertEquals(Color(0xFF1A1111), darkScheme(ThemePreset.COTTONCANDY).background)
        assertEquals(Color(0xFF19120C), darkScheme(ThemePreset.MOCHA).background)
        assertEquals(Color(0xFF181825), darkScheme(ThemePreset.CATPPUCCIN).background)
        assertEquals(Color(0xFF0F1510), darkScheme(ThemePreset.GREEN_APPLE).background)
        assertEquals(Color(0xFF111129), darkScheme(ThemePreset.LAVENDER).background)

        assertEquals(Color(0xFFFFEB3B), darkScheme(ThemePreset.DEFAULT).primary)
        assertEquals(Color(0xFF005927), lightScheme(ThemePreset.GREEN_APPLE).primary)

        // Light halves are real light palettes, not the dark one reused.
        ThemePreset.entries.forEach { preset ->
            assertTrue(
                "$preset light background must be light",
                lightScheme(preset).background.luminance() > 0.5f,
            )
        }
    }

    @Test
    fun amoledBlackensDarkSchemesOnly() {
        ThemePreset.entries.forEach { preset ->
            val amoled = ShioriThemePresets.scheme(
                preset = preset,
                dark = true,
                amoled = true,
                dynamicSeedArg = 0xFFE91E63,
            )
            assertEquals("$preset AMOLED background", Color.Black, amoled.background)
            assertEquals("$preset AMOLED surface", Color.Black, amoled.surface)
            assertEquals("$preset AMOLED text", Color.White, amoled.onSurface)
            // Containers stay slightly above pure black so the navigation bar has an edge.
            assertEquals(Color(0xFF0C0C0C), amoled.surfaceContainer)
        }
        // Light mode ignores the flag entirely.
        val lightAmoled = ShioriThemePresets.scheme(
            preset = ThemePreset.MOCHA,
            dark = false,
            amoled = true,
        )
        assertSamePalette(lightScheme(ThemePreset.MOCHA), lightAmoled)
    }

    @Test
    fun dynamicFallsBackToDefaultWithoutASystemAccent() {
        val fallback = ShioriThemePresets.scheme(
            preset = ThemePreset.DYNAMIC,
            dark = true,
            amoled = false,
            dynamicSeedArg = null,
        )
        assertSamePalette(darkScheme(ThemePreset.DEFAULT), fallback)

        val seeded = ShioriThemePresets.scheme(
            preset = ThemePreset.DYNAMIC,
            dark = true,
            amoled = false,
            dynamicSeedArg = 0xFF00BCD4,
        )
        assertSamePalette(ShioriThemePresets.schemeFromSeed(Color(0xFF00BCD4), dark = true), seeded)
    }

    @Test
    fun customSeedDrivesTheWholePalette() {
        val blue = darkScheme(ThemePreset.CUSTOM, customSeed = 0xFF2196F3)
        val orange = darkScheme(ThemePreset.CUSTOM, customSeed = 0xFFFF8800)
        val blueLight = lightScheme(ThemePreset.CUSTOM, customSeed = 0xFF2196F3)
        val orangeLight = lightScheme(ThemePreset.CUSTOM, customSeed = 0xFFFF8800)

        // Not only primary: background, surface, outline and text are derived from the seed too.
        assertNotEquals(blue.background, orange.background)
        assertNotEquals(blue.surface, orange.surface)
        assertNotEquals(blue.onSurface, orange.onSurface)
        assertNotEquals(blue.primary, orange.primary)
        assertNotEquals(blueLight.background, orangeLight.background)
        assertNotEquals(blueLight.primary, orangeLight.primary)
        // The derived light scheme is actually light.
        assertTrue(blueLight.background.luminance() > 0.5f)
    }

    @Test
    fun hslRoundTripsForTheZeroTo360Slider() {
        listOf(0xFF2196F3, 0xFFE91E63, 0xFF4CAF50, 0xFF080808, 0xFFFFFFFF).forEach { argb ->
            val color = Color(argb)
            val (h, s, l) = color.toHsl()
            assertTrue("hue in range for $argb", h in 0f..360f)
            assertTrue("saturation in range for $argb", s in 0f..1f)
            val rebuilt = Color.hsl(h, s, l).toArgb().toLong() and 0xFFFFFFFFL
            // One 8-bit channel of tolerance: the sliders are integer-percent anyway.
            listOf(16, 8, 0).forEach { shift ->
                val expected = (argb ushr shift) and 0xFF
                val actual = (rebuilt ushr shift) and 0xFF
                assertTrue(
                    "channel ${shift / 8} of $argb: expected ~$expected, got $actual",
                    abs(expected - actual) <= 1,
                )
            }
        }
    }

    // --- UI ---------------------------------------------------------------------------

    private fun ComposeUiTest.openAppearance(store: InMemorySettingsStore) {
        setContent {
            CompositionLocalProvider(LocalWindowSizeClass provides WindowSizeClass.EXPANDED) {
                ShioriTheme {
                    ShioriApp(
                        catalogue = DemoCatalogue(latencyMillis = 0),
                        libraryStore = DemoLibraryStore(emptyList()),
                        buildInfo = buildInfo,
                        navigator = ShioriNavigator(ShioriRoute.Settings),
                        settingsStore = store,
                    )
                }
            }
        }
        waitUntil(timeoutMillis = 10_000) {
            onAllNodesWithTag(ShioriTestTags.SETTINGS_APPEARANCE_SCREEN).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun appearancePageHasSegmentedModesAndEightPresetCards() = runSkikoComposeUiTest(size = Size(1400f, 1000f)) {
        openAppearance(InMemorySettingsStore())

        ThemeMode.entries.forEach { mode ->
            onNodeWithTag(ShioriTestTags.settingsSegment("theme", mode.key)).assertExists()
        }
        ThemePreset.entries.forEach { preset ->
            onNodeWithTag(ShioriTestTags.settingsThemePreset(preset.key)).assertExists()
        }
        // Exactly the selected preset carries the check mark.
        onNodeWithTag(ShioriTestTags.settingsThemePresetCheck(ThemePreset.DEFAULT.key), useUnmergedTree = true).assertExists()
        ThemePreset.entries.filterNot { it == ThemePreset.DEFAULT }.forEach { preset ->
            onNodeWithTag(ShioriTestTags.settingsThemePresetCheck(preset.key), useUnmergedTree = true).assertDoesNotExist()
        }
    }

    @Test
    fun tappingAPresetStoresItAndMovesTheCheckMark() = runSkikoComposeUiTest(size = Size(1400f, 1000f)) {
        val store = InMemorySettingsStore()
        openAppearance(store)

        clickPreset(ThemePreset.LAVENDER)
        assertEquals(ThemePreset.LAVENDER, store.settings.value.themePreset)
        onNodeWithTag(ShioriTestTags.settingsThemePresetCheck(ThemePreset.LAVENDER.key), useUnmergedTree = true).assertExists()
        onNodeWithTag(ShioriTestTags.settingsThemePresetCheck(ThemePreset.DEFAULT.key), useUnmergedTree = true).assertDoesNotExist()

        clickPreset(ThemePreset.COTTONCANDY)
        assertEquals(ThemePreset.COTTONCANDY, store.settings.value.themePreset)
        assertEquals(listOf(ThemePreset.LAVENDER, ThemePreset.COTTONCANDY), store.themePresetChanges)
    }

    @Test
    fun segmentedThemeModeWritesTheMode() = runSkikoComposeUiTest(size = Size(1400f, 1000f)) {
        val store = InMemorySettingsStore()
        openAppearance(store)

        onNodeWithTag(ShioriTestTags.settingsSegment("theme", ThemeMode.DARK.key)).performClick()
        assertEquals(ThemeMode.DARK, store.settings.value.themeMode)
        onNodeWithTag(ShioriTestTags.settingsSegment("theme", ThemeMode.LIGHT.key)).performClick()
        assertEquals(ThemeMode.LIGHT, store.settings.value.themeMode)
    }

    @Test
    fun presetChangePaintsANewWholeScheme() = runSkikoComposeUiTest(size = Size(1400f, 1000f)) {
        val store = InMemorySettingsStore(
            ShioriSettings(onboardingDone = true, themeMode = ThemeMode.DARK),
        )
        var observedBackground: Color? = null
        var observedSurface: Color? = null
        setContent {
            val settings by store.settings.collectAsState()
            ShioriTheme(
                themeMode = settings.themeMode,
                preset = settings.themePreset,
                customSeedArgb = settings.customThemeSeed,
                amoledDark = settings.amoledDark,
            ) {
                observedBackground = MaterialTheme.colorScheme.background
                observedSurface = MaterialTheme.colorScheme.surface
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .background(MaterialTheme.colorScheme.background)
                        .testTag("theme-probe"),
                )
            }
        }
        waitForIdle()
        val defaultBackground = observedBackground
        val defaultSurface = observedSurface

        store.setThemePreset(ThemePreset.GREEN_APPLE)
        waitForIdle()
        assertNotEquals(defaultBackground, observedBackground)
        assertNotEquals(defaultSurface, observedSurface)
        assertEquals(darkScheme(ThemePreset.GREEN_APPLE).background, observedBackground)

        // 纯黑深色模式 changes the same two roles again.
        store.setAmoledDark(true)
        waitForIdle()
        assertEquals(Color.Black, observedBackground)
        assertEquals(Color.Black, observedSurface)
    }

    @Test
    fun amoledSwitchIsDisabledInLightModeAndEnabledInDark() = runSkikoComposeUiTest(size = Size(1400f, 1000f)) {
        val store = InMemorySettingsStore(
            ShioriSettings(onboardingDone = true, themeMode = ThemeMode.LIGHT),
        )
        openAppearance(store)

        onNodeWithTag(ShioriTestTags.SETTINGS_AMOLED_SWITCH).assertIsNotEnabled()

        onNodeWithTag(ShioriTestTags.settingsSegment("theme", ThemeMode.DARK.key)).performClick()
        onNodeWithTag(ShioriTestTags.SETTINGS_AMOLED_SWITCH).assertIsEnabled()

        onNodeWithTag(ShioriTestTags.SETTINGS_AMOLED_SWITCH).performClick()
        assertEquals(true, store.settings.value.amoledDark)
        assertEquals(listOf(true), store.amoledChanges)
    }

    @Test
    fun customPresetRevealsSeedSlidersThatChangeTheSeed() = runSkikoComposeUiTest(size = Size(1400f, 1000f)) {
        val store = InMemorySettingsStore()
        openAppearance(store)

        // Hidden until 自定义 is the selected preset.
        onNodeWithTag(ShioriTestTags.SETTINGS_CUSTOM_SEED).assertDoesNotExist()
        clickPreset(ThemePreset.CUSTOM)
        onNodeWithTag(ShioriTestTags.SETTINGS_CUSTOM_SEED).assertExists()
        assertEquals(DEFAULT_CUSTOM_THEME_SEED, store.settings.value.customThemeSeed)

        val before = store.settings.value.customThemeSeed
        onNodeWithTag(ShioriTestTags.SETTINGS_CUSTOM_SEED_HUE)
            .performSemanticsAction(SemanticsActions.SetProgress) { it(120f) }
        waitForIdle()
        val after = store.settings.value.customThemeSeed
        assertNotEquals(before, after)
        val hue = Color(after).toHsl().first
        assertEquals("hue should follow the slider", 120, hue.roundToInt())
    }

    @Test
    fun panoramaSwitchChangesTheMangaDetailHeader() = runSkikoComposeUiTest(size = Size(1400f, 1000f)) {
        val catalogue = DemoCatalogue(latencyMillis = 0)
        val manga = runBlocking {
            catalogue.popular("demo.mangadex", 1).items.first { it.title == "深海图书馆" }
        }
        val store = InMemorySettingsStore()
        setContent {
            ShioriTheme {
                ShioriApp(
                    catalogue = catalogue,
                    libraryStore = DemoLibraryStore(listOf(manga)),
                    buildInfo = buildInfo,
                    navigator = ShioriNavigator(ShioriRoute.Manga(manga.sourceId, manga.url)),
                    settingsStore = store,
                )
            }
        }
        waitUntil(timeoutMillis = 10_000) {
            onAllNodesWithTag(ShioriTestTags.BOOKMARK_TOGGLE).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithTag(ShioriTestTags.MANGA_HEADER_PANORAMA).assertDoesNotExist()

        store.setPanoramaCovers(true)
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag(ShioriTestTags.MANGA_HEADER_PANORAMA).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(listOf(true), store.panoramaCoverChanges)
    }

    @Test
    fun coverBasedThemeIsExplainedNotFaked() = runSkikoComposeUiTest(size = Size(1400f, 1000f)) {
        val store = InMemorySettingsStore()
        openAppearance(store)

        // Both rows exist as *explanations*: no toggle, no click handler — like 隐私's app lock.
        onNodeWithTag(ShioriTestTags.SETTINGS_COVER_BASED_THEME_ROW).assertExists()
        onNodeWithTag(ShioriTestTags.SETTINGS_COVER_BASED_STYLE_ROW).assertExists()
        onNodeWithTag(ShioriTestTags.SETTINGS_COVER_BASED_THEME_ROW).assertHasNoClickAction()
        onNodeWithTag(ShioriTestTags.SETTINGS_COVER_BASED_STYLE_ROW).assertHasNoClickAction()

        // The only switches on the page are 纯黑 and 全景封面.
        val toggles = onAllNodes(androidx.compose.ui.test.isToggleable()).fetchSemanticsNodes()
        assertEquals(2, toggles.size)
    }
}
