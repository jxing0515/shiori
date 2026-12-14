package app.shiori.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import app.shiori.ui.settings.DEFAULT_CUSTOM_THEME_SEED
import app.shiori.ui.settings.ThemePreset

/**
 * T37 — the colour half of the theme system: one **complete** `ColorScheme` per theme preset.
 *
 * The five named presets are copied 1:1 from upstream's theme colorscheme package
 * (`app/src/main/java/eu/kanade/presentation/theme/colorscheme`, one file per palette; Komikku is a
 * Tachiyomi fork, so these are the real thing, not an accent swap):
 *
 * | preset          | upstream object             |
 * |-----------------|-----------------------------|
 * | DEFAULT         | `TachiyomiColorScheme`      |
 * | COTTONCANDY     | `CottoncandyColorScheme`    |
 * | MOCHA           | `MochaColorScheme`          |
 * | CATPPUCCIN      | `CatppuccinColorScheme`     |
 * | GREEN_APPLE     | `GreenAppleColorScheme`     |
 * | LAVENDER        | `LavenderColorScheme`       |
 *
 * DYNAMIC and CUSTOM have no upstream table: they take a seed colour and derive a tonal palette
 * here ([schemeFromSeed]). Upstream uses `materialkolor` (Material You / HCT) for the same job; the
 * desktop port has no such dependency, so the derivation is an HSL tonal palette with the same
 * shape (tinted neutrals, primary containers, three accent families) — see §3 of
 * `docs/tasks/T37-appearance-theme-presets.md` for the exact roles and limits.
 *
 * All functions here are pure: no composition, no platform calls. `ShioriTheme` calls
 * [scheme] once per (preset, dark, amoled, seeds) change and hands the result to `MaterialTheme`.
 */
object ShioriThemePresets {

    /** Upstream's `MangaCover.Book` ratio, used by the preview cards. */
    const val BOOK_RATIO: Float = 2f / 3f

    /**
     * The palette for one preset.
     *
     * @param komikkuAccent upstream `ColorScheme.active` for the current dark state (the DEFAULT
     *   preset's primary); passed in so this object stays free of composition.
     * @param dynamicSeedArg argb of the system accent, or null when the platform cannot report one —
     *   [ThemePreset.DYNAMIC] then falls back to DEFAULT rather than painting an invented colour.
     */
    fun scheme(
        preset: ThemePreset,
        dark: Boolean,
        amoled: Boolean,
        customSeedArgb: Long = DEFAULT_CUSTOM_THEME_SEED,
        dynamicSeedArg: Long? = null,
        komikkuAccent: Color = if (dark) ACTIVE_DARK else ACTIVE_LIGHT,
    ): ColorScheme {
        val base = when (preset) {
            ThemePreset.DEFAULT -> defaultScheme(dark, komikkuAccent)
            ThemePreset.DYNAMIC -> dynamicSeedArg
                ?.let { schemeFromSeed(Color(it), dark) }
                ?: defaultScheme(dark, komikkuAccent)
            ThemePreset.CUSTOM -> schemeFromSeed(
                Color(customSeedArgb or 0xFF000000L),
                dark,
            )
            ThemePreset.COTTONCANDY -> if (dark) CottonCandyDark else CottonCandyLight
            ThemePreset.MOCHA -> if (dark) MochaDark else MochaLight
            ThemePreset.CATPPUCCIN -> if (dark) CatppuccinDark else CatppuccinLight
            ThemePreset.GREEN_APPLE -> if (dark) GreenAppleDark else GreenAppleLight
            ThemePreset.LAVENDER -> if (dark) LavenderDark else LavenderLight
        }
        return if (dark && amoled) amoled(base) else base
    }

    /**
     * Pure-black dark scheme (upstream `BaseColorScheme.getColorScheme(isAmoled = true)`).
     *
     * Background/surface go to `#000000` and the surface containers are pinned to upstream's
     * near-black steps, because a pure-black navigation bar scrolling over pure-black content has
     * no visible edge (upstream carries the same comment).
     */
    fun amoled(scheme: ColorScheme): ColorScheme = scheme.copy(
        background = Color.Black,
        onBackground = Color.White,
        surface = Color.Black,
        onSurface = Color.White,
        surfaceVariant = AMOLED_CONTAINER,
        surfaceContainerLowest = AMOLED_CONTAINER,
        surfaceContainerLow = AMOLED_CONTAINER,
        surfaceContainer = AMOLED_CONTAINER,
        surfaceContainerHigh = AMOLED_CONTAINER_HIGH,
        surfaceContainerHighest = AMOLED_CONTAINER_HIGHEST,
    )

    /**
     * Derive a full scheme from one seed colour (DYNAMIC / CUSTOM).
     *
     * The seed's hue drives every role; its saturation is tamed for large surfaces (a fully
     * saturated background is unreadable) and the neutral roles are tinted with the same hue, so
     * switching seed changes background / surface / outline / text too — not only the accent.
     */
    fun schemeFromSeed(seed: Color, dark: Boolean): ColorScheme {
        val (h, s, _) = seed.toHsl()
        val chroma = s.coerceIn(0.15f, 1f)
        fun tonal(sat: Float, light: Float): Color = Color.hsl(h, sat.coerceIn(0f, 1f), light.coerceIn(0f, 1f))

        return if (dark) {
            darkColorScheme(
                primary = tonal(minOf(chroma, 0.85f), 0.78f),
                onPrimary = tonal(minOf(chroma, 0.85f), 0.14f),
                primaryContainer = tonal(chroma * 0.85f, 0.30f),
                onPrimaryContainer = tonal(chroma * 0.55f, 0.92f),
                inversePrimary = tonal(minOf(chroma, 0.9f), 0.40f),
                secondary = tonal(chroma * 0.55f, 0.80f),
                onSecondary = tonal(chroma * 0.5f, 0.14f),
                secondaryContainer = tonal(chroma * 0.6f, 0.26f),
                onSecondaryContainer = tonal(chroma * 0.4f, 0.92f),
                tertiary = tonal(chroma * 0.6f, 0.82f),
                onTertiary = tonal(chroma * 0.5f, 0.16f),
                tertiaryContainer = tonal(chroma * 0.6f, 0.30f),
                onTertiaryContainer = tonal(chroma * 0.45f, 0.92f),
                error = ERROR_DARK,
                onError = ON_ERROR_DARK,
                errorContainer = ERROR_CONTAINER_DARK,
                onErrorContainer = ON_ERROR_CONTAINER_DARK,
                background = tonal(chroma * 0.18f, 0.06f),
                onBackground = tonal(chroma * 0.12f, 0.93f),
                surface = tonal(chroma * 0.18f, 0.07f),
                onSurface = tonal(chroma * 0.12f, 0.94f),
                surfaceVariant = tonal(chroma * 0.22f, 0.20f),
                onSurfaceVariant = tonal(chroma * 0.16f, 0.80f),
                surfaceTint = tonal(minOf(chroma, 0.85f), 0.78f),
                inverseSurface = tonal(chroma * 0.12f, 0.92f),
                inverseOnSurface = tonal(chroma * 0.18f, 0.12f),
                outline = tonal(chroma * 0.18f, 0.60f),
                outlineVariant = tonal(chroma * 0.22f, 0.28f),
                scrim = Color.Black,
                surfaceDim = tonal(chroma * 0.18f, 0.07f),
                surfaceBright = tonal(chroma * 0.20f, 0.24f),
                surfaceContainerLowest = tonal(chroma * 0.18f, 0.04f),
                surfaceContainerLow = tonal(chroma * 0.18f, 0.09f),
                surfaceContainer = tonal(chroma * 0.20f, 0.11f),
                surfaceContainerHigh = tonal(chroma * 0.20f, 0.14f),
                surfaceContainerHighest = tonal(chroma * 0.22f, 0.17f),
            )
        } else {
            lightColorScheme(
                primary = tonal(maxOf(chroma, 0.45f), 0.38f),
                onPrimary = Color.White,
                primaryContainer = tonal(chroma * 0.55f, 0.88f),
                onPrimaryContainer = tonal(chroma * 0.8f, 0.16f),
                inversePrimary = tonal(minOf(chroma, 0.85f), 0.78f),
                secondary = tonal(chroma * 0.55f, 0.38f),
                onSecondary = Color.White,
                secondaryContainer = tonal(chroma * 0.45f, 0.90f),
                onSecondaryContainer = tonal(chroma * 0.6f, 0.16f),
                tertiary = tonal(chroma * 0.6f, 0.36f),
                onTertiary = Color.White,
                tertiaryContainer = tonal(chroma * 0.5f, 0.90f),
                onTertiaryContainer = tonal(chroma * 0.6f, 0.16f),
                error = ERROR_LIGHT,
                onError = Color.White,
                errorContainer = ERROR_CONTAINER_LIGHT,
                onErrorContainer = ON_ERROR_CONTAINER_LIGHT,
                background = tonal(chroma * 0.30f, 0.975f),
                onBackground = tonal(chroma * 0.28f, 0.11f),
                surface = tonal(chroma * 0.30f, 0.975f),
                onSurface = tonal(chroma * 0.28f, 0.11f),
                surfaceVariant = tonal(chroma * 0.30f, 0.90f),
                onSurfaceVariant = tonal(chroma * 0.24f, 0.32f),
                surfaceTint = tonal(maxOf(chroma, 0.45f), 0.38f),
                inverseSurface = tonal(chroma * 0.28f, 0.18f),
                inverseOnSurface = tonal(chroma * 0.18f, 0.95f),
                outline = tonal(chroma * 0.20f, 0.47f),
                outlineVariant = tonal(chroma * 0.24f, 0.80f),
                scrim = Color.Black,
                surfaceDim = tonal(chroma * 0.24f, 0.87f),
                surfaceBright = tonal(chroma * 0.20f, 0.99f),
                surfaceContainerLowest = Color.White,
                surfaceContainerLow = tonal(chroma * 0.26f, 0.96f),
                surfaceContainer = tonal(chroma * 0.26f, 0.945f),
                surfaceContainerHigh = tonal(chroma * 0.28f, 0.93f),
                surfaceContainerHighest = tonal(chroma * 0.30f, 0.915f),
            )
        }
    }

    /**
     * The 自定义 preview swatch: the seed itself, in the tone the page's colour preview shows.
     * Kept here so the settings page and the tests use one definition of "the chosen colour".
     */
    fun customSeedColor(argb: Long): Color = Color(argb or 0xFF000000L)

    // ---------------------------------------------------------------------------------------
    // DEFAULT — upstream `TachiyomiColorScheme` with Komikku's `ColorScheme.active` accent.
    // The primary family is replaced by [accentFamily]; every other role stays upstream's.
    // ---------------------------------------------------------------------------------------

    private fun defaultScheme(dark: Boolean, accent: Color): ColorScheme {
        val base = if (dark) DefaultDark else DefaultLight
        val family = accentFamily(accent, dark)
        return base.copy(
            primary = family.primary,
            onPrimary = family.onPrimary,
            primaryContainer = family.primaryContainer,
            onPrimaryContainer = family.onPrimaryContainer,
            inversePrimary = family.inversePrimary,
            secondary = family.secondary,
            onSecondary = family.onSecondary,
            secondaryContainer = family.secondaryContainer,
            onSecondaryContainer = family.onSecondaryContainer,
            surfaceTint = family.primary,
        )
    }

    private data class AccentFamily(
        val primary: Color,
        val onPrimary: Color,
        val primaryContainer: Color,
        val onPrimaryContainer: Color,
        val inversePrimary: Color,
        val secondary: Color,
        val onSecondary: Color,
        val secondaryContainer: Color,
        val onSecondaryContainer: Color,
    )

    /** The accent is used verbatim as `primary` (T15 behaviour kept); containers are derived. */
    private fun accentFamily(seed: Color, dark: Boolean): AccentFamily {
        val (h, s, _) = seed.toHsl()
        val chroma = s.coerceIn(0.2f, 1f)
        fun tonal(sat: Float, light: Float): Color = Color.hsl(h, sat.coerceIn(0f, 1f), light)
        val onAccent = contrastOn(seed)
        return AccentFamily(
            primary = seed,
            onPrimary = onAccent,
            primaryContainer = if (dark) tonal(chroma * 0.9f, 0.30f) else tonal(chroma * 0.5f, 0.88f),
            onPrimaryContainer = if (dark) {
                tonal(chroma * 0.7f, 0.94f)
            } else {
                tonal(chroma * 0.8f, 0.16f)
            },
            inversePrimary = if (dark) tonal(minOf(chroma, 0.9f), 0.42f) else tonal(chroma * 0.9f, 0.80f),
            secondary = seed,
            onSecondary = onAccent,
            secondaryContainer = if (dark) tonal(chroma * 0.6f, 0.26f) else tonal(chroma * 0.45f, 0.90f),
            onSecondaryContainer = if (dark) tonal(chroma * 0.55f, 0.92f) else tonal(chroma * 0.7f, 0.16f),
        )
    }

    /** Black or white, whichever is readable on [color] (same rule T15 used for onPrimary). */
    fun contrastOn(color: Color): Color = if (color.luminance() > 0.45f) Color.Black else Color.White

    // Upstream `ColorScheme.active` values (presentation-core/theme/Color.kt): yellow on dark,
    // amber on light. `ShioriTheme` still reads the real extension per frame; these are the
    // non-composable defaults (previews, tests, preview cards).
    private val ACTIVE_DARK = Color(0xFFFFEB3B)
    private val ACTIVE_LIGHT = Color(0xFFFFC107)

    private val AMOLED_CONTAINER = Color(0xFF0C0C0C)
    private val AMOLED_CONTAINER_HIGH = Color(0xFF131313)
    private val AMOLED_CONTAINER_HIGHEST = Color(0xFF1B1B1B)

    private val ERROR_DARK = Color(0xFFFFB4AB)
    private val ON_ERROR_DARK = Color(0xFF690005)
    private val ERROR_CONTAINER_DARK = Color(0xFF93000A)
    private val ON_ERROR_CONTAINER_DARK = Color(0xFFFFDAD6)
    private val ERROR_LIGHT = Color(0xFFBA1A1A)
    private val ERROR_CONTAINER_LIGHT = Color(0xFFFFDAD6)
    private val ON_ERROR_CONTAINER_LIGHT = Color(0xFF410002)

    // --- Upstream TachiyomiColorScheme (DEFAULT) ---------------------------------------------

    private val DefaultDark = darkColorScheme(
        primary = Color(0xFFB0C6FF),
        onPrimary = Color(0xFF002D6E),
        primaryContainer = Color(0xFF00429B),
        onPrimaryContainer = Color(0xFFD9E2FF),
        inversePrimary = Color(0xFF0058CA),
        secondary = Color(0xFFB0C6FF),
        onSecondary = Color(0xFF002D6E),
        secondaryContainer = Color(0xFF00429B),
        onSecondaryContainer = Color(0xFFD9E2FF),
        tertiary = Color(0xFF7ADC77),
        onTertiary = Color(0xFF003909),
        tertiaryContainer = Color(0xFF005312),
        onTertiaryContainer = Color(0xFF95F990),
        background = Color(0xFF1B1B1F),
        onBackground = Color(0xFFE3E2E6),
        surface = Color(0xFF1B1B1F),
        onSurface = Color(0xFFE3E2E6),
        surfaceVariant = Color(0xFF211F26),
        onSurfaceVariant = Color(0xFFC5C6D0),
        surfaceTint = Color(0xFFB0C6FF),
        inverseSurface = Color(0xFFE3E2E6),
        inverseOnSurface = Color(0xFF1B1B1F),
        error = Color(0xFFFFB4AB),
        onError = Color(0xFF690005),
        errorContainer = Color(0xFF93000A),
        onErrorContainer = Color(0xFFFFDAD6),
        outline = Color(0xFF8F9099),
        outlineVariant = Color(0xFF44464F),
        surfaceContainerLowest = Color(0xFF1A181D),
        surfaceContainerLow = Color(0xFF1E1C22),
        surfaceContainer = Color(0xFF211F26),
        surfaceContainerHigh = Color(0xFF292730),
        surfaceContainerHighest = Color(0xFF302E38),
    )

    private val DefaultLight = lightColorScheme(
        primary = Color(0xFF0058CA),
        onPrimary = Color(0xFFFFFFFF),
        primaryContainer = Color(0xFFD9E2FF),
        onPrimaryContainer = Color(0xFF001945),
        inversePrimary = Color(0xFFB0C6FF),
        secondary = Color(0xFF0058CA),
        onSecondary = Color(0xFFFFFFFF),
        secondaryContainer = Color(0xFFD9E2FF),
        onSecondaryContainer = Color(0xFF001945),
        tertiary = Color(0xFF006E1B),
        onTertiary = Color(0xFFFFFFFF),
        tertiaryContainer = Color(0xFF95F990),
        onTertiaryContainer = Color(0xFF002203),
        background = Color(0xFFFEFBFF),
        onBackground = Color(0xFF1B1B1F),
        surface = Color(0xFFFEFBFF),
        onSurface = Color(0xFF1B1B1F),
        surfaceVariant = Color(0xFFF3EDF7),
        onSurfaceVariant = Color(0xFF44464F),
        surfaceTint = Color(0xFF0058CA),
        inverseSurface = Color(0xFF303034),
        inverseOnSurface = Color(0xFFF2F0F4),
        error = Color(0xFFBA1A1A),
        onError = Color(0xFFFFFFFF),
        errorContainer = Color(0xFFFFDAD6),
        onErrorContainer = Color(0xFF410002),
        outline = Color(0xFF757780),
        outlineVariant = Color(0xFFC5C6D0),
        surfaceContainerLowest = Color(0xFFF5F1F8),
        surfaceContainerLow = Color(0xFFF7F2FA),
        surfaceContainer = Color(0xFFF3EDF7),
        surfaceContainerHigh = Color(0xFFFCF7FF),
        surfaceContainerHighest = Color(0xFFFCF7FF),
    )

    // --- Upstream CottoncandyColorScheme ----------------------------------------------------

    private val CottonCandyDark = darkColorScheme(
        primary = Color(0xFFFFB3B4),
        onPrimary = Color(0xFF561D21),
        primaryContainer = Color(0xFF733336),
        onPrimaryContainer = Color(0xFFFFDAD9),
        secondary = Color(0xFF80D4D8),
        onSecondary = Color(0xFF003739),
        secondaryContainer = Color(0xFF004F52),
        onSecondaryContainer = Color(0xFF9CF1F4),
        tertiary = Color(0xFFEBB5ED),
        onTertiary = Color(0xFF48204E),
        tertiaryContainer = Color(0xFF613766),
        onTertiaryContainer = Color(0xFFFFD6FE),
        error = Color(0xFFFFB4AB),
        onError = Color(0xFF690005),
        errorContainer = Color(0xFF93000A),
        onErrorContainer = Color(0xFFFFDAD6),
        background = Color(0xFF1A1111),
        onBackground = Color(0xFFF0DEDE),
        surface = Color(0xFF1A1112),
        onSurface = Color(0xFFF0DEDF),
        surfaceVariant = Color(0xFF524343),
        onSurfaceVariant = Color(0xFFD7C1C1),
        outline = Color(0xFFA08C8C),
        outlineVariant = Color(0xFF524343),
        scrim = Color(0xFF000000),
        inverseSurface = Color(0xFFF0DEDF),
        inverseOnSurface = Color(0xFF382E2F),
        inversePrimary = Color(0xFF8F4A4C),
        surfaceDim = Color(0xFF1A1112),
        surfaceBright = Color(0xFF413738),
        surfaceContainerLowest = Color(0xFF140C0D),
        surfaceContainerLow = Color(0xFF22191A),
        surfaceContainer = Color(0xFF261D1E),
        surfaceContainerHigh = Color(0xFF312828),
        surfaceContainerHighest = Color(0xFF3D3233),
    )

    private val CottonCandyLight = lightColorScheme(
        primary = Color(0xFF8F4A4C),
        onPrimary = Color(0xFFFFFFFF),
        primaryContainer = Color(0xFFFFDAD9),
        onPrimaryContainer = Color(0xFF3B080E),
        secondary = Color(0xFF00696D),
        onSecondary = Color(0xFFFFFFFF),
        secondaryContainer = Color(0xFF9CF1F4),
        onSecondaryContainer = Color(0xFF002021),
        tertiary = Color(0xFF7B4E7F),
        onTertiary = Color(0xFFFFFFFF),
        tertiaryContainer = Color(0xFFFFD6FE),
        onTertiaryContainer = Color(0xFF310938),
        error = Color(0xFFBA1A1A),
        onError = Color(0xFFFFFFFF),
        errorContainer = Color(0xFFFFDAD6),
        onErrorContainer = Color(0xFF410002),
        background = Color(0xFFFFF8F7),
        onBackground = Color(0xFF221919),
        surface = Color(0xFFFFF8F7),
        onSurface = Color(0xFF22191A),
        surfaceVariant = Color(0xFFF4DDDD),
        onSurfaceVariant = Color(0xFF524343),
        outline = Color(0xFF857373),
        outlineVariant = Color(0xFFD7C1C1),
        scrim = Color(0xFF000000),
        inverseSurface = Color(0xFF382E2F),
        inverseOnSurface = Color(0xFFFEEDED),
        inversePrimary = Color(0xFFFFB3B4),
        surfaceDim = Color(0xFFE7D6D7),
        surfaceBright = Color(0xFFFFF8F7),
        surfaceContainerLowest = Color(0xFFFFFFFF),
        surfaceContainerLow = Color(0xFFFFF0F1),
        surfaceContainer = Color(0xFFFBEAEB),
        surfaceContainerHigh = Color(0xFFF6E4E5),
        surfaceContainerHighest = Color(0xFFF0DEDF),
    )

    // --- Upstream MochaColorScheme ---------------------------------------------------------

    private val MochaDark = darkColorScheme(
        primary = Color(0xFFFFB77F),
        onPrimary = Color(0xFF4E2600),
        primaryContainer = Color(0xFF6C3A08),
        onPrimaryContainer = Color(0xFFFFDCC3),
        secondary = Color(0xFFF6BC70),
        onSecondary = Color(0xFF462B00),
        secondaryContainer = Color(0xFF643F00),
        onSecondaryContainer = Color(0xFFFFDDB6),
        tertiary = Color(0xFFAED18D),
        onTertiary = Color(0xFF1C3704),
        tertiaryContainer = Color(0xFF314E19),
        onTertiaryContainer = Color(0xFFC9EEA7),
        error = Color(0xFFFFB4AB),
        onError = Color(0xFF690005),
        errorContainer = Color(0xFF93000A),
        onErrorContainer = Color(0xFFFFDAD6),
        background = Color(0xFF19120C),
        onBackground = Color(0xFFEFDFD6),
        surface = Color(0xFF19120D),
        onSurface = Color(0xFFF0DFD6),
        surfaceVariant = Color(0xFF52443C),
        onSurfaceVariant = Color(0xFFD7C3B8),
        outline = Color(0xFF9F8D83),
        outlineVariant = Color(0xFF52443C),
        scrim = Color(0xFF000000),
        inverseSurface = Color(0xFFF0DFD6),
        inverseOnSurface = Color(0xFF382F28),
        inversePrimary = Color(0xFF89511F),
        surfaceDim = Color(0xFF19120D),
        surfaceBright = Color(0xFF413731),
        surfaceContainerLowest = Color(0xFF140D08),
        surfaceContainerLow = Color(0xFF221A14),
        surfaceContainer = Color(0xFF261E18),
        surfaceContainerHigh = Color(0xFF312822),
        surfaceContainerHighest = Color(0xFF3C332D),
    )

    private val MochaLight = lightColorScheme(
        primary = Color(0xFF89511F),
        onPrimary = Color(0xFFFFFFFF),
        primaryContainer = Color(0xFFFFDCC3),
        onPrimaryContainer = Color(0xFF2F1500),
        secondary = Color(0xFF815511),
        onSecondary = Color(0xFFFFFFFF),
        secondaryContainer = Color(0xFFFFDDB6),
        onSecondaryContainer = Color(0xFF2A1800),
        tertiary = Color(0xFF48672E),
        onTertiary = Color(0xFFFFFFFF),
        tertiaryContainer = Color(0xFFC9EEA7),
        onTertiaryContainer = Color(0xFF0C2000),
        error = Color(0xFFBA1A1A),
        onError = Color(0xFFFFFFFF),
        errorContainer = Color(0xFFFFDAD6),
        onErrorContainer = Color(0xFF410002),
        background = Color(0xFFFFF8F5),
        onBackground = Color(0xFF221A14),
        surface = Color(0xFFFFF8F5),
        onSurface = Color(0xFF221A14),
        surfaceVariant = Color(0xFFF4DED3),
        onSurfaceVariant = Color(0xFF52443C),
        outline = Color(0xFF84746A),
        outlineVariant = Color(0xFFD7C3B8),
        scrim = Color(0xFF000000),
        inverseSurface = Color(0xFF382F28),
        inverseOnSurface = Color(0xFFFEEEE4),
        inversePrimary = Color(0xFFFFB77F),
        surfaceDim = Color(0xFFE7D7CE),
        surfaceBright = Color(0xFFFFF8F5),
        surfaceContainerLowest = Color(0xFFFFFFFF),
        surfaceContainerLow = Color(0xFFFFF1E9),
        surfaceContainer = Color(0xFFFBEBE1),
        surfaceContainerHigh = Color(0xFFF5E5DC),
        surfaceContainerHighest = Color(0xFFF0DFD6),
    )

    // --- Upstream CatppuccinColorScheme ----------------------------------------------------

    private val CatppuccinDark = darkColorScheme(
        primary = Color(0xFFCBA6F7),
        onPrimary = Color(0xFF11111B),
        primaryContainer = Color(0xFFCBA6F7),
        onPrimaryContainer = Color(0xFF11111B),
        secondary = Color(0xFFCBA6F7),
        onSecondary = Color(0xFF11111B),
        secondaryContainer = Color(0xFF313244),
        onSecondaryContainer = Color(0xFFCBA6F7),
        tertiary = Color(0xFFCBA6F7),
        onTertiary = Color(0xFF11111B),
        tertiaryContainer = Color(0xFF1E1E2E),
        onTertiaryContainer = Color(0xFFCDD6F4),
        error = Color(0xFFF38BA8),
        onError = Color(0xFF11111B),
        errorContainer = Color(0xFFFF0558),
        onErrorContainer = Color(0xFFEF9FB4),
        background = Color(0xFF181825),
        onBackground = Color(0xFFCDD6F4),
        surface = Color(0xFF181825),
        onSurface = Color(0xFFCDD6F4),
        surfaceVariant = Color(0xFF1E1E2E),
        onSurfaceVariant = Color(0xFFCDD6F4),
        outline = Color(0xFFCBA6F7),
        outlineVariant = Color(0xFF585B70),
        scrim = Color(0xFF11111B),
        inverseSurface = Color(0xFFEFF1F5),
        inverseOnSurface = Color(0xFF4C4F69),
        inversePrimary = Color(0xFF8839EF),
        surfaceDim = Color(0xFF181825),
        surfaceBright = Color(0xFF313244),
        surfaceContainerLowest = Color(0xFF181825),
        surfaceContainerLow = Color(0xFF1E1E2E),
        surfaceContainer = Color(0xFF1E1E2E),
        surfaceContainerHigh = Color(0xFF1E1E2E),
        surfaceContainerHighest = Color(0xFF313244),
    )

    private val CatppuccinLight = lightColorScheme(
        primary = Color(0xFF8839EF),
        onPrimary = Color(0xFFDCE0E8),
        primaryContainer = Color(0xFF8839EF),
        onPrimaryContainer = Color(0xFFDCE0E8),
        secondary = Color(0xFF8839EF),
        onSecondary = Color(0xFFDCE0E8),
        secondaryContainer = Color(0xFFCDD0DA),
        onSecondaryContainer = Color(0xFF8839EF),
        tertiary = Color(0xFF8839EF),
        onTertiary = Color(0xFFDCE0E8),
        tertiaryContainer = Color(0xFFEFF1F5),
        onTertiaryContainer = Color(0xFF4C4F69),
        error = Color(0xFFD20F39),
        onError = Color(0xFFDCE0E8),
        errorContainer = Color(0xFF68001C),
        onErrorContainer = Color(0xFFD61C41),
        background = Color(0xFFE6E9EF),
        onBackground = Color(0xFF4C4F69),
        surface = Color(0xFFE6E9EF),
        onSurface = Color(0xFF4C4F69),
        surfaceVariant = Color(0xFFEFF1F5),
        onSurfaceVariant = Color(0xFF4C4F69),
        outline = Color(0xFF8839EF),
        outlineVariant = Color(0xFFACB0BE),
        scrim = Color(0xFFDCE0E8),
        inverseSurface = Color(0xFF1E1E2E),
        inverseOnSurface = Color(0xFFCDD6F4),
        inversePrimary = Color(0xFFCBA6F7),
        surfaceDim = Color(0xFFE6E9EF),
        surfaceBright = Color(0xFFCDD0DA),
        surfaceContainerLowest = Color(0xFFE6E9EF),
        surfaceContainerLow = Color(0xFFEFF1F5),
        surfaceContainer = Color(0xFFEFF1F5),
        surfaceContainerHigh = Color(0xFFEFF1F5),
        surfaceContainerHighest = Color(0xFFCDD0DA),
    )

    // --- Upstream GreenAppleColorScheme ----------------------------------------------------

    private val GreenAppleDark = darkColorScheme(
        primary = Color(0xFF7ADB8F),
        onPrimary = Color(0xFF003917),
        primaryContainer = Color(0xFF017737),
        onPrimaryContainer = Color(0xFFFFFFFF),
        secondary = Color(0xFF7ADB8F),
        onSecondary = Color(0xFF003917),
        secondaryContainer = Color(0xFF017737),
        onSecondaryContainer = Color(0xFFFFFFFF),
        tertiary = Color(0xFFFFB3AC),
        onTertiary = Color(0xFF680008),
        tertiaryContainer = Color(0xFFC7282A),
        onTertiaryContainer = Color(0xFFFFFFFF),
        error = Color(0xFFFFB4AB),
        onError = Color(0xFF690005),
        errorContainer = Color(0xFF93000A),
        onErrorContainer = Color(0xFFFFDAD6),
        background = Color(0xFF0F1510),
        onBackground = Color(0xFFDFE4DB),
        surface = Color(0xFF0F1510),
        onSurface = Color(0xFFDFE4DB),
        surfaceVariant = Color(0xFF3F493F),
        onSurfaceVariant = Color(0xFFBECABC),
        outline = Color(0xFF889487),
        outlineVariant = Color(0xFF3F493F),
        scrim = Color(0xFF000000),
        inverseSurface = Color(0xFFDFE4DB),
        inverseOnSurface = Color(0xFF2C322C),
        inversePrimary = Color(0xFF006D32),
        surfaceDim = Color(0xFF0F1510),
        surfaceBright = Color(0xFF353B35),
        surfaceContainerLowest = Color(0xFF0A0F0B),
        surfaceContainerLow = Color(0xFF181D18),
        surfaceContainer = Color(0xFF1C211C),
        surfaceContainerHigh = Color(0xFF262B26),
        surfaceContainerHighest = Color(0xFF313630),
    )

    private val GreenAppleLight = lightColorScheme(
        primary = Color(0xFF005927),
        onPrimary = Color(0xFFFFFFFF),
        primaryContainer = Color(0xFF188140),
        onPrimaryContainer = Color(0xFFFFFFFF),
        secondary = Color(0xFF005927),
        onSecondary = Color(0xFFFFFFFF),
        secondaryContainer = Color(0xFF97F7A9),
        onSecondaryContainer = Color(0xFF000000),
        tertiary = Color(0xFF9D0012),
        onTertiary = Color(0xFFFFFFFF),
        tertiaryContainer = Color(0xFFD33131),
        onTertiaryContainer = Color(0xFFFFFFFF),
        error = Color(0xFFBA1A1A),
        onError = Color(0xFFFFFFFF),
        errorContainer = Color(0xFFFFDAD6),
        onErrorContainer = Color(0xFF410002),
        background = Color(0xFFF6FBF2),
        onBackground = Color(0xFF181D18),
        surface = Color(0xFFF6FBF2),
        onSurface = Color(0xFF181D18),
        surfaceVariant = Color(0xFFDAE6D7),
        onSurfaceVariant = Color(0xFF3F493F),
        outline = Color(0xFF6F7A6E),
        outlineVariant = Color(0xFFBECABC),
        scrim = Color(0xFF000000),
        inverseSurface = Color(0xFF2C322C),
        inverseOnSurface = Color(0xFFEDF2E9),
        inversePrimary = Color(0xFF7ADB8F),
        surfaceDim = Color(0xFFD6DCD3),
        surfaceBright = Color(0xFFF6FBF2),
        surfaceContainerLowest = Color(0xFFFFFFFF),
        surfaceContainerLow = Color(0xFFF0F5EC),
        surfaceContainer = Color(0xFFEAEFE6),
        surfaceContainerHigh = Color(0xFFE4EAE1),
        surfaceContainerHighest = Color(0xFFDFE4DB),
    )

    // --- Upstream LavenderColorScheme ------------------------------------------------------

    private val LavenderDark = darkColorScheme(
        primary = Color(0xFFA177FF),
        onPrimary = Color(0xFF3D0090),
        primaryContainer = Color(0xFFA177FF),
        onPrimaryContainer = Color(0xFFFFFFFF),
        secondary = Color(0xFFA177FF),
        onSecondary = Color(0xFFFFFFFF),
        secondaryContainer = Color(0xFF423271),
        onSecondaryContainer = Color(0xFFA177FF),
        tertiary = Color(0xFFCDBDFF),
        onTertiary = Color(0xFF360096),
        tertiaryContainer = Color(0xFF5512D8),
        onTertiaryContainer = Color(0xFFEFE6FF),
        error = Color(0xFFFFB4AB),
        onError = Color(0xFF690005),
        errorContainer = Color(0xFF93000A),
        onErrorContainer = Color(0xFFFFDAD6),
        background = Color(0xFF111129),
        onBackground = Color(0xFFE7E0EC),
        surface = Color(0xFF111129),
        onSurface = Color(0xFFE7E0EC),
        surfaceVariant = Color(0xFF3D2F6B),
        onSurfaceVariant = Color(0xFFCBC3D6),
        outline = Color(0xFF958E9F),
        outlineVariant = Color(0xFF4A4453),
        scrim = Color(0xFF000000),
        inverseSurface = Color(0xFFE7E0EC),
        inverseOnSurface = Color(0xFF322F38),
        inversePrimary = Color(0xFF6D41C8),
        surfaceDim = Color(0xFF111129),
        surfaceBright = Color(0xFF3B3841),
        surfaceContainerLowest = Color(0xFF15132D),
        surfaceContainerLow = Color(0xFF171531),
        surfaceContainer = Color(0xFF1D193B),
        surfaceContainerHigh = Color(0xFF241F41),
        surfaceContainerHighest = Color(0xFF282446),
    )

    private val LavenderLight = lightColorScheme(
        primary = Color(0xFF6D41C8),
        onPrimary = Color(0xFFFFFFFF),
        primaryContainer = Color(0xFF7B46AF),
        onPrimaryContainer = Color(0xFF130038),
        secondary = Color(0xFF7B46AF),
        onSecondary = Color(0xFFEDE2FF),
        secondaryContainer = Color(0xFFC9B0E6),
        onSecondaryContainer = Color(0xFF7B46AF),
        tertiary = Color(0xFFEDE2FF),
        onTertiary = Color(0xFF7B46AF),
        tertiaryContainer = Color(0xFF6D3BF0),
        onTertiaryContainer = Color(0xFFFFFFFF),
        error = Color(0xFFBA1A1A),
        onError = Color(0xFFFFFFFF),
        errorContainer = Color(0xFFFFDAD6),
        onErrorContainer = Color(0xFF410002),
        background = Color(0xFFEDE2FF),
        onBackground = Color(0xFF1D1A22),
        surface = Color(0xFFEDE2FF),
        onSurface = Color(0xFF1D1A22),
        surfaceVariant = Color(0xFFE4D5F8),
        onSurfaceVariant = Color(0xFF4A4453),
        outline = Color(0xFF7B7485),
        outlineVariant = Color(0xFFCBC3D6),
        scrim = Color(0xFF000000),
        inverseSurface = Color(0xFF322F38),
        inverseOnSurface = Color(0xFFF5EEFA),
        inversePrimary = Color(0xFFA177FF),
        surfaceDim = Color(0xFFDED7E3),
        surfaceBright = Color(0xFFEDE2FF),
        surfaceContainerLowest = Color(0xFFDACCEC),
        surfaceContainerLow = Color(0xFFDED0F1),
        surfaceContainer = Color(0xFFE4D5F8),
        surfaceContainerHigh = Color(0xFFEADCFD),
        surfaceContainerHighest = Color(0xFFEEE2FF),
    )
}

/**
 * HSL of an sRGB colour: hue 0..360, saturation 0..1, lightness 0..1.
 *
 * Used by [ShioriThemePresets.schemeFromSeed] and by the 自定义 picker, which has to put the stored
 * ARGB seed back into slider positions. Pure and unit-tested (`T37ThemeTest` round-trips it).
 */
fun Color.toHsl(): Triple<Float, Float, Float> {
    val max = maxOf(red, green, blue)
    val min = minOf(red, green, blue)
    val lightness = (max + min) / 2f
    if (max == min) return Triple(0f, 0f, lightness)
    val delta = max - min
    val saturation = if (lightness > 0.5f) {
        delta / (2f - max - min)
    } else {
        delta / (max + min)
    }
    val hue = when (max) {
        red -> (green - blue) / delta + if (green < blue) 6f else 0f
        green -> (blue - red) / delta + 2f
        else -> (red - green) / delta + 4f
    } * 60f
    return Triple(hue % 360f, saturation.coerceIn(0f, 1f), lightness)
}
