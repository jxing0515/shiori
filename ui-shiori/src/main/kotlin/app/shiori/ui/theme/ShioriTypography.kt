package app.shiori.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.FontStyle

/**
 * T28 — explicit desktop typography.
 *
 * Why this exists: `MaterialTheme(...)` without a `typography` argument uses `Typography()`'s
 * default family, which is the platform *fallback* chain. On Windows that means CJK text can be
 * rendered with a synthetic weight/face picked by Skia's fallback instead of a real CJK face —
 * the "字体发虚" symptom. Here the CJK family is chosen explicitly per platform and every style
 * is pinned to that family, so:
 *
 *  - CJK glyphs use a real face (微软雅黑 / 苹方 / Noto Sans CJK) with real bold weights;
 *  - Latin glyphs get that family's Latin design instead of mixing two fallbacks in one word;
 *  - the weight hierarchy is stable: headings bold, body regular, labels medium.
 *
 * Sizes, line heights and letter spacing are copied from `Typography()` (M3 defaults) for every
 * role **except the three T32 compensations** below; a unit test pins both the new values and
 * the untouched defaults.
 *
 * T32 — size compensation (evidence: `docs/tasks/T31-font-rendering.md` §7.1). Skia on Windows uses
 * grayscale antialiasing and cannot reproduce ClearType; the measured experiment showed the only
 * positive lever is a one-step size increase. So `bodyMedium`/`labelLarge` go 14sp→15sp with line
 * height 20sp→21sp, and `bodySmall` goes 12sp→13sp with line height 16sp→18sp. Font weights and
 * the rendering backend stay exactly as T28/T31 left them (Medium measured identical to Normal,
 * alternate backends showed zero gain). Cost: ~7% less content per screen (T31 measured).
 *
 * No Android types: the family is resolved through Skia (`FontMgr`), which Compose Desktop uses
 * anyway, and falls back to `FontFamily.Default` when none of the candidates is installed
 * (e.g. a bare Linux CI container).
 */
@OptIn(ExperimentalTextApi::class)
object ShioriFonts {

    /** Families tried in order, per operating system. */
    val candidates: List<String> = when (osName()) {
        Os.WINDOWS -> listOf("Microsoft YaHei UI", "Microsoft YaHei", "Segoe UI")
        Os.MACOS -> listOf("PingFang SC", "Hiragino Sans GB", "Helvetica Neue")
        Os.LINUX -> listOf("Noto Sans CJK SC", "Noto Sans SC", "Source Han Sans SC", "Noto Sans", "DejaVu Sans")
        Os.OTHER -> listOf("Noto Sans CJK SC", "Noto Sans", "Arial")
    }

    /**
     * The first installed family from [candidates], or `null` when the platform has none of them.
     * Resolved once; the answer cannot change while the process runs.
     */
    val resolvedFamilyName: String? by lazy {
        candidates.firstOrNull(::isInstalled)
    }

    /** The family every Shiori text style uses. */
    val family: FontFamily by lazy {
        resolvedFamilyName?.let { FontFamily(it) } ?: FontFamily.Default
    }

    /** True when [familyName] is actually installed (so we never ask Skia for a missing face). */
    fun isInstalled(familyName: String): Boolean = runCatching {
        FontMgr.default.matchFamilyStyle(familyName, FontStyle.NORMAL) != null
    }.getOrDefault(false)

    private fun osName(): Os {
        val name = System.getProperty("os.name").orEmpty().lowercase()
        return when {
            name.contains("win") -> Os.WINDOWS
            name.contains("mac") || name.contains("darwin") -> Os.MACOS
            name.contains("linux") -> Os.LINUX
            else -> Os.OTHER
        }
    }

    private enum class Os { WINDOWS, MACOS, LINUX, OTHER }
}

/**
 * The M3 typography with Shiori's family/weight hierarchy.
 *
 * Metrics: M3 defaults everywhere, except the three T32 size compensations (bodyMedium /
 * bodySmall / labelLarge — see the file-level note and `docs/tasks/T31-font-rendering.md` §7.1).
 *
 * The three roles the task asks to verify:
 *  - 标题 (`titleLarge`/`titleMedium`): bold, so they read as headings and use a real bold face;
 *  - 正文 (`bodyLarge`/`bodyMedium`): regular;
 *  - 按钮/说明 (`labelLarge`/`labelMedium`/`labelSmall`): medium.
 *
 * `headline*`/`display*` are pinned too because the About/Onboarding screens use them.
 */
fun shioriTypography(family: FontFamily = ShioriFonts.family): Typography {
    val base = Typography()
    return base.copy(
        displayLarge = base.displayLarge.copy(fontFamily = family, fontWeight = FontWeight.Bold),
        displayMedium = base.displayMedium.copy(fontFamily = family, fontWeight = FontWeight.Bold),
        displaySmall = base.displaySmall.copy(fontFamily = family, fontWeight = FontWeight.Bold),
        headlineLarge = base.headlineLarge.copy(fontFamily = family, fontWeight = FontWeight.Bold),
        headlineMedium = base.headlineMedium.copy(fontFamily = family, fontWeight = FontWeight.Bold),
        headlineSmall = base.headlineSmall.copy(fontFamily = family, fontWeight = FontWeight.Bold),
        titleLarge = base.titleLarge.copy(fontFamily = family, fontWeight = FontWeight.Bold),
        titleMedium = base.titleMedium.copy(fontFamily = family, fontWeight = FontWeight.SemiBold),
        titleSmall = base.titleSmall.copy(fontFamily = family, fontWeight = FontWeight.SemiBold),
        bodyLarge = base.bodyLarge.copy(fontFamily = family),
        // T32: +1sp with a proportional line height — the only measured legibility gain.
        bodyMedium = base.bodyMedium.copy(
            fontFamily = family,
            fontSize = 15.sp,
            lineHeight = 21.sp,
        ),
        bodySmall = base.bodySmall.copy(
            fontFamily = family,
            fontSize = 13.sp,
            lineHeight = 18.sp,
        ),
        labelLarge = base.labelLarge.copy(
            fontFamily = family,
            fontWeight = FontWeight.Medium,
            fontSize = 15.sp,
            lineHeight = 21.sp,
        ),
        labelMedium = base.labelMedium.copy(fontFamily = family, fontWeight = FontWeight.Medium),
        labelSmall = base.labelSmall.copy(fontFamily = family, fontWeight = FontWeight.Medium),
    )
}
