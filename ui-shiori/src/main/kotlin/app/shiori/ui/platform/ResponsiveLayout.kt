package app.shiori.ui.platform

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.shiori.ui.components.ContentColumnWidth

/**
 * T28 — window width tiers, defined in **one** place.
 *
 * Downstream code must not measure the window itself and re-derive a breakpoint: the shell
 * (`Main.kt`) computes the tier from the real window size and publishes it through
 * [LocalWindowSizeClass]. A screen that needs to adapt reads that local (or, for a purely layout
 * calculation, calls a helper from this file), so the thresholds exist once.
 *
 * Thresholds follow the Material 3 window-size classes the task settled on:
 *  - `COMPACT`:  width < 840dp
 *  - `MEDIUM`:   840dp <= width <= 1200dp
 *  - `EXPANDED`: width > 1200dp
 *
 * The minimum window (see [MIN_WINDOW_WIDTH]/[MIN_WINDOW_HEIGHT]) is deliberately below the
 * compact threshold so the app opens on small laptops, and the library still fits 2 columns there.
 */
enum class WindowSizeClass {
    COMPACT,
    MEDIUM,
    EXPANDED,
    ;

    companion object {
        /** Inclusive lower bound of [MEDIUM]. */
        const val MEDIUM_MIN_WIDTH_DP: Float = 840f

        /** Inclusive lower bound of [EXPANDED]; [MEDIUM] is `840..1200`. */
        const val EXPANDED_MIN_WIDTH_DP: Float = 1200f

        /** Smallest window the layout is designed for (enforced by `Main.kt`). */
        val MIN_WINDOW_WIDTH: Dp = 640.dp
        val MIN_WINDOW_HEIGHT: Dp = 480.dp

        /** Single source of truth for the window-width breakpoints. */
        fun fromWidth(width: Dp): WindowSizeClass = when {
            width < MEDIUM_MIN_WIDTH_DP.dp -> COMPACT
            width <= EXPANDED_MIN_WIDTH_DP.dp -> MEDIUM
            else -> EXPANDED
        }
    }
}

/** The current window tier. Defaults to [WindowSizeClass.EXPANDED] (desktop-first). */
val LocalWindowSizeClass = staticCompositionLocalOf { WindowSizeClass.EXPANDED }

/**
 * Page padding per tier. Screens use it instead of hard-coded numbers, so widening the window
 * gives the content more breathing room without each screen inventing its own scale.
 */
val WindowSizeClass.pagePadding: Dp
    get() = when (this) {
        WindowSizeClass.COMPACT -> 12.dp
        WindowSizeClass.MEDIUM -> 16.dp
        WindowSizeClass.EXPANDED -> 24.dp
    }

/** Grid gap per tier (tight on small windows, roomier on large ones). */
val WindowSizeClass.gridSpacing: Dp
    get() = when (this) {
        WindowSizeClass.COMPACT -> 12.dp
        WindowSizeClass.MEDIUM -> 16.dp
        WindowSizeClass.EXPANDED -> 20.dp
    }

/**
 * T28 — library grid columns: `floor(availableWidth / minCoverWidth)`, spacing aware.
 *
 * `n` columns fit when `n * minCoverWidth + (n - 1) * spacing <= availableWidth`, i.e.
 * `n = floor((availableWidth + spacing) / (minCoverWidth + spacing))`. Keeping the spacing in the
 * formula is what makes the result survive a resize without a horizontal overflow: the grid never
 * asks for more width than it has.
 *
 * Always at least one column (a window narrower than a cover still renders something).
 */
object LibraryGrid {
    /** A cover never shrinks below this; wider windows add columns instead of stretching covers. */
    val MinCoverWidth: Dp = 180.dp

    fun columnCount(
        availableWidth: Dp,
        spacing: Dp = 0.dp,
        minCoverWidth: Dp = MinCoverWidth,
    ): Int {
        if (availableWidth <= 0.dp || minCoverWidth <= 0.dp) return 1
        val columns = ((availableWidth + spacing) / (minCoverWidth + spacing)).toInt()
        return columns.coerceAtLeast(1)
    }

    /**
     * The card area for a whole window: the navigation rail and the content-column cap come off
     * first, then the tier's page padding. This is the number [columnCount] and the card-width
     * arithmetic both use, so a test can assert the rendered card width without a UI scene.
     */
    fun contentWidthForWindow(
        windowWidth: Dp,
        railWidth: Dp,
        tier: WindowSizeClass,
        cap: Dp = ContentColumnWidth.Grid,
    ): Dp {
        val columnWidth = minOf(windowWidth - railWidth, cap)
        return (columnWidth - tier.pagePadding * 2).coerceAtLeast(0.dp)
    }

    /**
     * Columns for a whole window width: subtracts the navigation rail, applies the content-column
     * cap ([cap]) and the tier's page padding, then applies [columnCount].
     *
     * The cap is what stops a wide window from turning the shelf into a wall of covers: without it
     * the count keeps growing (2000dp → 9 columns, 3440dp → 16), with it the count stops at
     * `floor((1440 − 48 + 20) / 200) = 7` for every window from ~1708dp upwards. Below that the
     * result is identical to the uncapped formula, which is why the narrow-window layout does not
     * change. Exposed so tests can assert the 800 → 3, 1200 → 5, 2000 → 7 progression without a UI
     * scene; the screen itself feeds this with its measured width (which [ContentColumn] has already
     * capped, so screen and formula agree).
     */
    fun columnCountForWindow(
        windowWidth: Dp,
        railWidth: Dp,
        tier: WindowSizeClass,
        cap: Dp = ContentColumnWidth.Grid,
    ): Int = columnCount(contentWidthForWindow(windowWidth, railWidth, tier, cap), tier.gridSpacing)

    /** Desktop `NavigationRail` width; used by [columnCountForWindow] and its tests. */
    val NavigationRailWidth: Dp = 80.dp
}
