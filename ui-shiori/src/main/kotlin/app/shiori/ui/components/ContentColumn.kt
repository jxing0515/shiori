package app.shiori.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.shiori.ui.platform.LibraryGrid
import app.shiori.ui.platform.WindowSizeClass

/**
 * T41 — the content column: one optional width limit for the screens that otherwise stretch a
 * list row (or a grid) all the way across a wide desktop window.
 *
 * The screens in this module are laid out inside the shell's `Box(weight(1f))` next to the
 * navigation rail, so a 2560dp window gives a list row 2480dp — a label on the left and its value
 * 2400dp away on the right. The fix is not a per-screen padding: every screen would have to invent
 * its own number and the widths would drift apart. Instead a screen publishes one [ContentColumnSpec]
 * through [LocalContentColumn] and wraps its scrolling body in [ContentColumn]; the top bar reads the
 * same local and indents its content by the same gutter.
 *
 * Why a composition local rather than parameters: `ShioriTopBar` has 19 call sites. Passing a width
 * through all of them would touch 19 call sites for a value none of them can decide — the local keeps
 * the call sites unchanged and makes the scope of the limit explicit (the provider is the screen).
 *
 * The limit is **off by default** (`null`): a screen that does not provide a spec behaves exactly as
 * before, so the reader (which must use the whole window) and the dialogs are unaffected.
 *
 * @see ContentColumnWidth for the two caps and their derivation
 * @see ContentColumn for the layout wrapper
 */
object ContentColumnWidth {
    /**
     * Lists, forms, settings pages and the onboarding body: **840dp**.
     *
     * It is not a new magic number: 840dp is [WindowSizeClass.MEDIUM_MIN_WIDTH_DP], the breakpoint
     * this module already uses, so "a row is at most as wide as the medium tier" needs no second
     * scale. It is also wider than the settings detail pane's minimum width (800dp at the 1201dp
     * EXPANDED threshold), so entering the two-pane layout never crops anything.
     */
    val Lists: Dp = WindowSizeClass.MEDIUM_MIN_WIDTH_DP.dp

    /**
     * The library and source grids: **1440dp** = 7 columns of the 180dp minimum cover
     * ([LibraryGrid.MinCoverWidth]) + 6 × 20dp EXPANDED gap + 2 × 24dp EXPANDED padding = 1428dp,
     * rounded up to 1440dp (also a multiple of 240dp, so the math stays mental).
     *
     * The point is the *number of columns*, not the cover size: today's shelf adds a column for every
     * 200dp of window and reaches 12+ columns on a 2560dp window, which is a wall of covers to scan.
     * With the cap the shelf stops at 7 columns × 181.7dp.
     */
    val Grid: Dp = 1440.dp
}

/** How the bounded column sits inside the available width. */
enum class ContentColumnAlign {
    /** Centred: the list screens (the content is the page). */
    Center,

    /** Flush left: the settings detail pane, which stays glued to the 1dp split rule. */
    Start,
}

/**
 * @param maxWidth the cap **including** the column's own [horizontalPadding]
 * @param align where the column sits inside the available width
 * @param horizontalPadding padding inside the column; `0.dp` by default because the existing pages
 *   already apply their own horizontal padding — adding a second layer here would move pixels on
 *   narrow windows, which must stay identical (T41 §G1). Only a new page may pass a non-zero value.
 */
data class ContentColumnSpec(
    val maxWidth: Dp,
    val align: ContentColumnAlign = ContentColumnAlign.Center,
    val horizontalPadding: Dp = 0.dp,
)

/**
 * The active content column, or `null` when the screen does not constrain its width.
 *
 * `staticCompositionLocalOf` on purpose: the value is decided once by the screen (it changes only
 * when the screen changes), and every reader of a static local re-composes when the provider does.
 */
val LocalContentColumn = staticCompositionLocalOf<ContentColumnSpec?> { null }

/**
 * Pure measurement of the column, shared by [ContentColumn], [ShioriTopBar]'s gutter and the tests.
 *
 * Keeping the arithmetic here (instead of only inline in the modifiers) is what lets
 * `ResponsiveLayoutTest` prove the narrow-window no-op without a Compose scene.
 */
object ContentColumnMath {
    /** Width the column takes inside a parent that offers [parentMax]. Never wider than the parent. */
    fun width(parentMax: Dp, spec: ContentColumnSpec?): Dp {
        val available = parentMax.coerceAtLeast(0.dp)
        return if (spec == null) available else minOf(available, spec.maxWidth)
    }

    /** Empty space left of the column: `0.dp` when there is no spec, and for [ContentColumnAlign.Start]. */
    fun gutter(parentMax: Dp, spec: ContentColumnSpec?): Dp {
        if (spec == null || spec.align != ContentColumnAlign.Center) return 0.dp
        return ((parentMax.coerceAtLeast(0.dp) - width(parentMax, spec)) / 2).coerceAtLeast(0.dp)
    }
}

/**
 * Publishes [spec] to the screens below (typically the root of one screen).
 *
 * `null` restores the old behaviour for that subtree — that is the whole rollback switch: remove the
 * provider (or pass `null`) and every [ContentColumn] below degrades to a plain, non-drawing `Box`.
 */
@Composable
fun ProvideContentColumn(spec: ContentColumnSpec?, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalContentColumn provides spec, content = content)
}

/**
 * Wraps [content] in the current content column (or in nothing when the spec is `null`/absent).
 *
 * The open branch is `Box(fillMaxWidth, alignment) { Box(widthIn(max).fillMaxWidth()) { … } }`:
 *
 *  - `widthIn(max = cap)` only *lowers* the incoming maximum, so when the parent is already narrower
 *    than the cap the constraint is unchanged (`min(parentMax, cap) == parentMax`);
 *  - `fillMaxWidth()` then resolves to that same `parentMax`, i.e. exactly what the content got
 *    before this wrapper existed;
 *  - the centring offset is `(parentMax − parentMax) / 2 = 0`.
 *
 * Only a non-drawing `Box` node is added, so narrow windows are pixel-identical. Do **not** rewrite
 * this as `wrapContentWidth(...).widthIn(max = cap)`: `wrapContentWidth` measures its child with
 * `minWidth = 0`, and a child that is sized by `minWidth` rather than by `fillMaxWidth()` would then
 * shrink to its content width — the exact opposite of "unchanged".
 */
@Composable
fun ContentColumn(
    modifier: Modifier = Modifier,
    spec: ContentColumnSpec? = LocalContentColumn.current,
    content: @Composable BoxScope.() -> Unit,
) {
    if (spec == null) {
        Box(modifier) { content() }
        return
    }
    Box(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = when (spec.align) {
            ContentColumnAlign.Center -> Alignment.TopCenter
            ContentColumnAlign.Start -> Alignment.TopStart
        },
    ) {
        Box(
            modifier = Modifier
                .widthIn(max = spec.maxWidth)
                .fillMaxWidth()
                .then(
                    if (spec.horizontalPadding > 0.dp) {
                        Modifier.padding(horizontal = spec.horizontalPadding)
                    } else {
                        Modifier
                    },
                ),
            content = content,
        )
    }
}
