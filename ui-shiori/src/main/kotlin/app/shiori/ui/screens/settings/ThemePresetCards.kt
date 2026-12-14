package app.shiori.ui.screens.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.shiori.ui.ShioriTestTags
import app.shiori.ui.platform.LocalShioriStrings
import app.shiori.ui.platform.ShioriStrings
import app.shiori.ui.settings.ThemePreset
import app.shiori.ui.theme.ShioriThemePresets
import app.shiori.ui.theme.toHsl
import tachiyomi.presentation.core.components.material.padding
import kotlin.math.roundToInt

/**
 * T37 — 主题预设 cards (the richest part of upstream's 外观 page).
 *
 * Visual port of upstream `AppThemePreferenceWidget.AppThemePreviewItem`: a 9:16 mini screen per
 * theme — app bar, cover block with two accent squares, and a bottom bar — rendered **inside that
 * preset's own `MaterialTheme`**, so the card really shows the palette it would apply (upstream
 * does `TachiyomiTheme(appTheme) { AppThemePreviewItem() }`). The selected card gets a primary
 * border and the check mark; the label below is drawn with the page's theme so it stays readable.
 *
 * The row scrolls horizontally at narrow widths (upstream uses `LazyRow`); all eight cards are
 * composed, which keeps them in the semantics tree so the UI tests can click any preset.
 */
@Composable
fun ThemePresetRow(
    selected: ThemePreset,
    dark: Boolean,
    amoled: Boolean,
    customSeedArgb: Long,
    dynamicSeedArgb: Long?,
    onSelect: (ThemePreset) -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalShioriStrings.current
    // One palette per card, rebuilt only when the inputs change — the page recomposes on every
    // slider tick while the 自定义 picker is open, and eight `ColorScheme` allocations per frame
    // are pointless.
    val previewSchemes = remember(dark, amoled, customSeedArgb, dynamicSeedArgb) {
        ThemePreset.entries.associateWith { preset ->
            ShioriThemePresets.scheme(
                preset = preset,
                dark = dark,
                amoled = amoled,
                customSeedArgb = customSeedArgb,
                dynamicSeedArg = dynamicSeedArgb,
            )
        }
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(
                horizontal = MaterialTheme.padding.medium,
                vertical = MaterialTheme.padding.extraSmall,
            )
            .testTag(ShioriTestTags.SETTINGS_THEME_PRESETS),
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
    ) {
        ThemePreset.entries.forEach { preset ->
            Column(
                modifier = Modifier
                    .width(114.dp)
                    .padding(top = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                MaterialTheme(colorScheme = previewSchemes.getValue(preset)) {
                    ThemePresetPreview(
                        selected = preset == selected,
                        onClick = { onSelect(preset) },
                        tag = ShioriTestTags.settingsThemePreset(preset.key),
                        checkTag = ShioriTestTags.settingsThemePresetCheck(preset.key),
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                Text(
                    text = themePresetLabel(preset, strings),
                    modifier = Modifier.fillMaxWidth(),
                    color = if (preset == selected) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    minLines = 2,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

@Composable
private fun themePresetLabel(preset: ThemePreset, strings: ShioriStrings): String = when (preset) {
    ThemePreset.DEFAULT -> strings.themePresetDefault
    ThemePreset.DYNAMIC -> strings.themePresetDynamic
    ThemePreset.CUSTOM -> strings.themePresetCustom
    ThemePreset.COTTONCANDY -> strings.themePresetCottonCandy
    ThemePreset.MOCHA -> strings.themePresetMocha
    ThemePreset.CATPPUCCIN -> strings.themePresetCatppuccin
    ThemePreset.GREEN_APPLE -> strings.themePresetGreenApple
    ThemePreset.LAVENDER -> strings.themePresetLavender
}

/** One mini screen. Everything here reads the surrounding (preset) `MaterialTheme`. */
@Composable
private fun ThemePresetPreview(
    selected: Boolean,
    onClick: () -> Unit,
    tag: String,
    checkTag: String,
) {
    val strings = LocalShioriStrings.current
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(9f / 16f)
            .border(
                width = 4.dp,
                color = if (selected) scheme.primary else scheme.outlineVariant,
                shape = RoundedCornerShape(17.dp),
            )
            .padding(4.dp)
            .clip(RoundedCornerShape(13.dp))
            .background(scheme.background)
            .testTag(tag)
            .clickable(onClick = onClick),
    ) {
        // App bar: title bar + check mark (same split as upstream's preview).
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(40.dp)
                .padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxHeight(0.8f)
                    .weight(0.7f)
                    .padding(end = 4.dp)
                    .background(color = scheme.onSurface, shape = MaterialTheme.shapes.small),
            )
            Box(
                modifier = Modifier.weight(0.3f),
                contentAlignment = Alignment.CenterEnd,
            ) {
                if (selected) {
                    Icon(
                        imageVector = Icons.Filled.CheckCircle,
                        contentDescription = strings.themePresetSelected,
                        modifier = Modifier.testTag(checkTag),
                        tint = scheme.primary,
                    )
                }
            }
        }

        // Cover: two accent squares on a book-ratio block.
        Box(
            modifier = Modifier
                .padding(start = 8.dp, top = 2.dp)
                .background(color = scheme.outlineVariant, shape = MaterialTheme.shapes.small)
                .fillMaxWidth(0.5f)
                .aspectRatio(ShioriThemePresets.BOOK_RATIO),
        ) {
            Row(
                modifier = Modifier
                    .padding(4.dp)
                    .size(width = 24.dp, height = 16.dp)
                    .clip(RoundedCornerShape(5.dp)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .width(12.dp)
                        .background(scheme.tertiary),
                )
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .width(12.dp)
                        .background(scheme.secondary),
                )
            }
        }

        // Bottom bar: a primary dot and the "label" bar.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentAlignment = Alignment.BottomCenter,
        ) {
            Surface(color = scheme.surfaceContainer) {
                Row(
                    modifier = Modifier
                        .height(32.dp)
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(17.dp)
                            .background(color = scheme.primary, shape = CircleShape),
                    )
                    Box(
                        modifier = Modifier
                            .padding(start = 8.dp)
                            .alpha(0.6f)
                            .height(17.dp)
                            .weight(1f)
                            .background(color = scheme.onSurface, shape = MaterialTheme.shapes.small),
                    )
                }
            }
        }
    }
}

/**
 * T37 — 自定义主色: three sliders (色相 / 饱和度 / 亮度) over the custom seed.
 *
 * Upstream opens `AppCustomThemeColorPickerScreen` (a full-page HSV picker) for the same job. The
 * desktop version keeps it inline under the cards: the seed is stored as ARGB and the whole scheme
 * is re-derived from it, so moving a slider repaints the application, not just the swatch.
 */
@Composable
fun CustomThemeSeedPicker(
    seedArgb: Long,
    onChange: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalShioriStrings.current
    val seed = ShioriThemePresets.customSeedColor(seedArgb)
    val (hue, saturation, lightness) = seed.toHsl()

    fun emit(h: Float, s: Float, l: Float) {
        val argb = Color.hsl(
            ((h % 360f) + 360f) % 360f,
            s.coerceIn(0f, 1f),
            l.coerceIn(0f, 1f),
        ).toArgb().toLong() and 0xFFFFFFFFL
        onChange(argb)
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = MaterialTheme.padding.medium, vertical = MaterialTheme.padding.small)
            .testTag(ShioriTestTags.SETTINGS_CUSTOM_SEED),
        verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.extraSmall),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
        ) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(seed)
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape)
                    .testTag(ShioriTestTags.SETTINGS_CUSTOM_SEED_SWATCH),
            )
            Text(
                text = strings.themeCustomPrimary,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                text = seedArgbHex(seed),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelMedium,
            )
        }

        SeedSlider(
            label = strings.themeCustomHue,
            value = hue,
            valueRange = 0f..360f,
            valueText = "${hue.roundToInt()}°",
            tag = ShioriTestTags.SETTINGS_CUSTOM_SEED_HUE,
        ) { emit(it, saturation, lightness) }
        SeedSlider(
            label = strings.themeCustomSaturation,
            value = saturation,
            valueRange = 0f..1f,
            valueText = "${(saturation * 100).roundToInt()}%",
            tag = ShioriTestTags.SETTINGS_CUSTOM_SEED_SATURATION,
        ) { emit(hue, it, lightness) }
        SeedSlider(
            label = strings.themeCustomLightness,
            value = lightness,
            valueRange = 0f..1f,
            valueText = "${(lightness * 100).roundToInt()}%",
            tag = ShioriTestTags.SETTINGS_CUSTOM_SEED_LIGHTNESS,
        ) { emit(hue, saturation, it) }
    }
}

@Composable
private fun SeedSlider(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    valueText: String,
    tag: String,
    onValueChange: (Float) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
    ) {
        Text(
            text = label,
            modifier = Modifier.width(56.dp),
            style = MaterialTheme.typography.bodyMedium,
        )
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = valueRange,
            modifier = Modifier
                .weight(1f)
                .testTag(tag),
        )
        Text(
            text = valueText,
            modifier = Modifier.width(48.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.labelMedium,
            textAlign = TextAlign.End,
        )
    }
}

/** `#RRGGBB` for the seed preview (alpha is always opaque; the store forces it). */
private fun seedArgbHex(color: Color): String =
    "#%06X".format(color.toArgb() and 0x00FFFFFF)
