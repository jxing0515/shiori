package app.shiori.ui

import androidx.compose.ui.unit.dp
import app.shiori.ui.components.ContentColumnAlign
import app.shiori.ui.components.ContentColumnMath
import app.shiori.ui.components.ContentColumnSpec
import app.shiori.ui.components.ContentColumnWidth
import app.shiori.ui.platform.LibraryGrid
import app.shiori.ui.platform.WindowSizeClass
import app.shiori.ui.platform.gridSpacing
import app.shiori.ui.platform.pagePadding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T28 — the window tiers and the library column formula, pure (no Compose scene).
 *
 * Two acceptance items live here:
 *  - the tier boundaries (Compact < 840 ≤ Medium ≤ 1200 < Expanded);
 *  - `floor(可用宽度 / 最小封面宽度)` for many widths, including the 800 / 1200 / 2000 window
 *    progression and the minimum window.
 */
class ResponsiveLayoutTest {

    private val rail = LibraryGrid.NavigationRailWidth

    @Test
    fun `window tiers use the 840 and 1200 breakpoints`() {
        // Compact: anything below 840.
        assertEquals(WindowSizeClass.COMPACT, WindowSizeClass.fromWidth(0.dp))
        assertEquals(WindowSizeClass.COMPACT, WindowSizeClass.fromWidth(640.dp))
        assertEquals(WindowSizeClass.COMPACT, WindowSizeClass.fromWidth(839.dp))

        // Medium: 840..1200 inclusive.
        assertEquals(WindowSizeClass.MEDIUM, WindowSizeClass.fromWidth(840.dp))
        assertEquals(WindowSizeClass.MEDIUM, WindowSizeClass.fromWidth(1024.dp))
        assertEquals(WindowSizeClass.MEDIUM, WindowSizeClass.fromWidth(1200.dp))

        // Expanded: strictly above 1200.
        assertEquals(WindowSizeClass.EXPANDED, WindowSizeClass.fromWidth(1201.dp))
        assertEquals(WindowSizeClass.EXPANDED, WindowSizeClass.fromWidth(2000.dp))
    }

    @Test
    fun `tier metrics grow with the tier`() {
        assertTrue(WindowSizeClass.COMPACT.pagePadding < WindowSizeClass.MEDIUM.pagePadding)
        assertTrue(WindowSizeClass.MEDIUM.pagePadding < WindowSizeClass.EXPANDED.pagePadding)
        assertTrue(WindowSizeClass.COMPACT.gridSpacing < WindowSizeClass.MEDIUM.gridSpacing)
        assertTrue(WindowSizeClass.MEDIUM.gridSpacing < WindowSizeClass.EXPANDED.gridSpacing)
    }

    @Test
    fun `column count is floor of width over minimum cover, spacing aware`() {
        val spacing = 16.dp
        val min = LibraryGrid.MinCoverWidth

        // n columns fit when n*min + (n-1)*spacing <= width.
        assertEquals(1, LibraryGrid.columnCount(0.dp, spacing))
        assertEquals(1, LibraryGrid.columnCount(100.dp, spacing))
        assertEquals(1, LibraryGrid.columnCount(min, spacing))
        assertEquals(2, LibraryGrid.columnCount(min * 2 + spacing, spacing))
        assertEquals(2, LibraryGrid.columnCount(min * 3 + spacing - 1.dp, spacing))
        assertEquals(3, LibraryGrid.columnCount(min * 3 + spacing * 2, spacing))
        assertEquals(5, LibraryGrid.columnCount(1088.dp, spacing))
        assertEquals(9, LibraryGrid.columnCount(1872.dp, 20.dp))
    }

    @Test
    fun `the 800 1200 2000 window progression gives 3 5 7 columns`() {
        // The shell puts the 80dp navigation rail next to the screen; the screen then subtracts
        // its tier padding before calling the formula. This is the exact pipeline LibraryScreen
        // uses (measured width -> LibraryGrid.columnCount).
        assertEquals(WindowSizeClass.COMPACT, WindowSizeClass.fromWidth(800.dp))
        assertEquals(3, LibraryGrid.columnCountForWindow(800.dp, rail, WindowSizeClass.COMPACT))

        assertEquals(WindowSizeClass.MEDIUM, WindowSizeClass.fromWidth(1200.dp))
        assertEquals(5, LibraryGrid.columnCountForWindow(1200.dp, rail, WindowSizeClass.MEDIUM))

        // T41: 2000dp used to give 9 columns; the grid content column (1440dp) now caps the count.
        assertEquals(WindowSizeClass.EXPANDED, WindowSizeClass.fromWidth(2000.dp))
        assertEquals(7, LibraryGrid.columnCountForWindow(2000.dp, rail, WindowSizeClass.EXPANDED))
    }

    /**
     * T41 — the content-column cap, row by row (`docs/design/BIGSCREEN-CONTENT-COLUMN.md` §4.2/§9.1).
     *
     * The three claims of the design are asserted here:
     *  - `>= 1708dp` the count stops at 7 (no window, however wide, shows more than 7 columns);
     *  - `<= 1520dp` the result is identical to the uncapped formula (pixel-level invariance);
     *  - `< 1708dp` the count equals the uncapped formula (the 8th column never appears early).
     */
    @Test
    fun `the grid cap stops the column count at seven`() {
        assertEquals(7, LibraryGrid.columnCountForWindow(1520.dp, rail, WindowSizeClass.EXPANDED))
        assertEquals(7, LibraryGrid.columnCountForWindow(1707.dp, rail, WindowSizeClass.EXPANDED))
        assertEquals(7, LibraryGrid.columnCountForWindow(1708.dp, rail, WindowSizeClass.EXPANDED))
        assertEquals(7, LibraryGrid.columnCountForWindow(2560.dp, rail, WindowSizeClass.EXPANDED))
        assertEquals(7, LibraryGrid.columnCountForWindow(3440.dp, rail, WindowSizeClass.EXPANDED))

        // The cap is the only difference: without it 2000dp/3440dp keep growing.
        assertEquals(9, LibraryGrid.columnCountForWindow(2000.dp, rail, WindowSizeClass.EXPANDED, cap = 10_000.dp))
        assertEquals(16, LibraryGrid.columnCountForWindow(3440.dp, rail, WindowSizeClass.EXPANDED, cap = 10_000.dp))

        // Card width at the cap: `(1392 - 6 * 20) / 7` = 181.71dp (§4.2).
        val columns = LibraryGrid.columnCountForWindow(2560.dp, rail, WindowSizeClass.EXPANDED)
        val cardArea = LibraryGrid.contentWidthForWindow(2560.dp, rail, WindowSizeClass.EXPANDED)
        val cardWidth = (cardArea - WindowSizeClass.EXPANDED.gridSpacing * (columns - 1)) / columns
        assertEquals(181.7f, cardWidth.value, 0.05f)
    }

    @Test
    fun `below the cap every window keeps today's column count`() {
        var width = 640.dp
        while (width < 1708.dp) {
            val tier = WindowSizeClass.fromWidth(width)
            val capped = LibraryGrid.columnCountForWindow(width, rail, tier)
            val uncapped = LibraryGrid.columnCountForWindow(width, rail, tier, cap = 10_000.dp)
            assertEquals("the cap must not change the count at $width", uncapped, capped)
            width += 12.dp
        }
    }

    /**
     * T41 — the pure arithmetic behind [ContentColumn] (`docs/design/BIGSCREEN-CONTENT-COLUMN.md`
     * §9.1 item 2).
     *
     * The design's table lists the offsets `{0, 0, 300, 820}` for parent widths `{560, 920, 1440,
     * 2480}` at a 840dp cap. The 920dp row is an arithmetic slip in that table: a centred 840dp
     * column inside 920dp starts at `(920 - 840) / 2 = 40dp`, not 0. The value asserted here is the
     * one the implementation produces; the "no gutter at the boundary" case is 840dp, which is the
     * width the screen actually gets from a 920dp *window* after the 80dp rail (`§9.3`).
     */
    @Test
    fun `content column width and gutter follow the cap`() {
        val lists = ContentColumnSpec(ContentColumnWidth.Lists)
        assertEquals(560.dp, ContentColumnMath.width(560.dp, lists))
        assertEquals(840.dp, ContentColumnMath.width(920.dp, lists))
        assertEquals(840.dp, ContentColumnMath.width(1440.dp, lists))
        assertEquals(840.dp, ContentColumnMath.width(2480.dp, lists))

        assertEquals(0.dp, ContentColumnMath.gutter(560.dp, lists))
        assertEquals(40.dp, ContentColumnMath.gutter(920.dp, lists))
        assertEquals(300.dp, ContentColumnMath.gutter(1440.dp, lists))
        assertEquals(820.dp, ContentColumnMath.gutter(2480.dp, lists))

        // 840dp is the "cap kicks in exactly now" boundary: a 920dp *window* minus the 80dp rail.
        assertEquals(840.dp, ContentColumnMath.width(840.dp, lists))
        assertEquals(0.dp, ContentColumnMath.gutter(840.dp, lists))

        // No spec == no cap, and Start == no gutter (the settings detail pane).
        assertEquals(2480.dp, ContentColumnMath.width(2480.dp, null))
        assertEquals(0.dp, ContentColumnMath.gutter(2480.dp, null))
        val start = ContentColumnSpec(ContentColumnWidth.Lists, ContentColumnAlign.Start)
        assertEquals(840.dp, ContentColumnMath.width(2480.dp, start))
        assertEquals(0.dp, ContentColumnMath.gutter(2480.dp, start))
    }

    @Test
    fun `the minimum window still fits two columns and is below the compact breakpoint`() {
        val min = WindowSizeClass.MIN_WINDOW_WIDTH
        assertTrue(
            "the enforced minimum must be smaller than the compact breakpoint",
            min < WindowSizeClass.MEDIUM_MIN_WIDTH_DP.dp,
        )
        assertEquals(
            2,
            LibraryGrid.columnCountForWindow(
                min,
                rail,
                WindowSizeClass.fromWidth(min),
            ),
        )
        assertTrue(WindowSizeClass.MIN_WINDOW_HEIGHT > 0.dp)
    }

    @Test
    fun `more width never means fewer columns`() {
        var previous = 0
        var width = 200.dp
        while (width <= 3000.dp) {
            val columns = LibraryGrid.columnCountForWindow(
                width,
                rail,
                WindowSizeClass.fromWidth(width),
            )
            assertTrue("columns shrank when width grew to $width", columns >= previous)
            previous = columns
            width += 40.dp
        }
    }
}
