package app.shiori.ui

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import app.shiori.ui.theme.ShioriFonts
import app.shiori.ui.theme.shioriTypography
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T28 — typography acceptance (extended by T32).
 *
 * The theme now passes an explicit `Typography`. These tests pin the three things that could
 * silently regress:
 *  1. the family is a **real installed CJK face** when the platform has one (a missing family must
 *     fall back to default instead of producing tofu);
 *  2. the metrics: M3 defaults for every role, except the T32 size compensation
 *     (`bodyMedium` 15sp/21sp, `bodySmall` 13sp/18sp, `labelLarge` 15sp/21sp) which is locked to
 *     its target values — deleting or loosening this test would let the compensation silently
 *     disappear;
 *  3. the weight hierarchy is headings > labels > body (the reason the text reads crisp instead of
 *     being fully synthetic-bold or all-regular).
 */
class ShioriTypographyTest {

    private val typography = shioriTypography()

    private val allStyles: List<Pair<String, TextStyle>> = listOf(
        "displayLarge" to typography.displayLarge,
        "displayMedium" to typography.displayMedium,
        "displaySmall" to typography.displaySmall,
        "headlineLarge" to typography.headlineLarge,
        "headlineMedium" to typography.headlineMedium,
        "headlineSmall" to typography.headlineSmall,
        "titleLarge" to typography.titleLarge,
        "titleMedium" to typography.titleMedium,
        "titleSmall" to typography.titleSmall,
        "bodyLarge" to typography.bodyLarge,
        "bodyMedium" to typography.bodyMedium,
        "bodySmall" to typography.bodySmall,
        "labelLarge" to typography.labelLarge,
        "labelMedium" to typography.labelMedium,
        "labelSmall" to typography.labelSmall,
    )

    @Test
    fun `resolves an installed platform family or falls back honestly`() {
        val resolved = ShioriFonts.resolvedFamilyName
        val os = System.getProperty("os.name").lowercase()
        if (resolved != null) {
            assertTrue(
                "resolved family '$resolved' must be one of ${ShioriFonts.candidates}",
                resolved in ShioriFonts.candidates,
            )
            assertTrue(ShioriFonts.isInstalled(resolved))
            assertTrue(
                "an installed family must not be the generic default",
                ShioriFonts.family != FontFamily.Default,
            )
        } else {
            // Headless CI without any CJK face: the theme must still work, with the default family.
            assertEquals(FontFamily.Default, ShioriFonts.family)
        }

        // On Windows the task asks specifically for 微软雅黑.
        if (os.contains("win")) {
            val family = ShioriFonts.resolvedFamilyName
            if (family != null) {
                assertTrue(
                    "Windows should resolve to a Microsoft YaHei family when installed, got '$family'",
                    family.startsWith("Microsoft YaHei") || family == "Segoe UI",
                )
            }
        }
        assertNotNull(ShioriFonts.candidates)
        assertTrue(ShioriFonts.candidates.isNotEmpty())
    }

    @Test
    fun `every role uses the same family`() {
        val expected = ShioriFonts.family
        allStyles.forEach { (name, style) ->
            assertEquals("$name must use the Shiori family", expected, style.fontFamily)
        }
    }

    @Test
    fun `T32 compensation sets bodyMedium bodySmall and labelLarge to the target sizes`() {
        val base = Typography()

        // Locked target values (docs/tasks/T31-font-rendering.md §7.1). Do not relax: these three
        // numbers are the whole T32 patch.
        assertEquals("bodyMedium fontSize", 15.sp, typography.bodyMedium.fontSize)
        assertEquals("bodyMedium lineHeight", 21.sp, typography.bodyMedium.lineHeight)
        assertEquals("bodySmall fontSize", 13.sp, typography.bodySmall.fontSize)
        assertEquals("bodySmall lineHeight", 18.sp, typography.bodySmall.lineHeight)
        assertEquals("labelLarge fontSize", 15.sp, typography.labelLarge.fontSize)
        assertEquals("labelLarge lineHeight", 21.sp, typography.labelLarge.lineHeight)

        // And the compensation is real: each value differs from the M3 default it replaced.
        assertNotEquals(base.bodyMedium.fontSize, typography.bodyMedium.fontSize)
        assertNotEquals(base.bodyMedium.lineHeight, typography.bodyMedium.lineHeight)
        assertNotEquals(base.bodySmall.fontSize, typography.bodySmall.fontSize)
        assertNotEquals(base.bodySmall.lineHeight, typography.bodySmall.lineHeight)
        assertNotEquals(base.labelLarge.fontSize, typography.labelLarge.fontSize)
        assertNotEquals(base.labelLarge.lineHeight, typography.labelLarge.lineHeight)

        // Letter spacing is not part of the compensation.
        assertEquals(base.bodyMedium.letterSpacing, typography.bodyMedium.letterSpacing)
        assertEquals(base.bodySmall.letterSpacing, typography.bodySmall.letterSpacing)
        assertEquals(base.labelLarge.letterSpacing, typography.labelLarge.letterSpacing)
    }

    @Test
    fun `every other role keeps the M3 metrics`() {
        val base = Typography()
        listOf(
            "titleLarge" to (base.titleLarge to typography.titleLarge),
            "titleMedium" to (base.titleMedium to typography.titleMedium),
            "titleSmall" to (base.titleSmall to typography.titleSmall),
            "bodyLarge" to (base.bodyLarge to typography.bodyLarge),
            "labelMedium" to (base.labelMedium to typography.labelMedium),
            "labelSmall" to (base.labelSmall to typography.labelSmall),
        ).forEach { (name, pair) ->
            val (expected, actual) = pair
            assertEquals("$name fontSize", expected.fontSize, actual.fontSize)
            assertEquals("$name lineHeight", expected.lineHeight, actual.lineHeight)
            assertEquals("$name letterSpacing", expected.letterSpacing, actual.letterSpacing)
        }
    }

    @Test
    fun `headings are bold, body is regular, labels are medium`() {
        assertEquals(FontWeight.Bold, typography.titleLarge.fontWeight)
        assertEquals(FontWeight.SemiBold, typography.titleMedium.fontWeight)
        assertEquals(FontWeight.Normal, typography.bodyLarge.fontWeight)
        assertEquals(FontWeight.Normal, typography.bodyMedium.fontWeight)
        assertEquals(FontWeight.Medium, typography.labelLarge.fontWeight)
        assertEquals(FontWeight.Medium, typography.labelMedium.fontWeight)
    }
}
