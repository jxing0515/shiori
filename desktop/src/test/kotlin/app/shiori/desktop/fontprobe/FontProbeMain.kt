@file:OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)

package app.shiori.desktop.fontprobe

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import app.shiori.ui.theme.ShioriFonts
import app.shiori.ui.theme.shioriTypography
import kotlinx.coroutines.delay
import java.awt.Rectangle
import java.awt.Robot
import java.io.File
import javax.imageio.ImageIO

/**
 * T31 — font rendering probe. **Not** part of the shipped application: it lives in the test
 * source set, renders one fixed bilingual sample per variant into a fixed-size undecorated
 * window, and screenshots that window from inside the same DPI-aware process.
 *
 * Why a probe instead of the real app: the comparison has to be *controlled*. Every screenshot is
 * the same physical size (default 1440×1080 px), the same density, the same palette and the same
 * text; only the one parameter under test changes. The real app brings a real library, a real
 * window size and real scrolling, which makes pixel comparison impossible.
 *
 * Run it through `:desktop:fontProbe` (see `desktop/build.gradle.kts`), which forwards:
 *
 *  - `-PprobeMode=render|metrics|family`
 *  - `-PprobeDensity=1.0|1.25|1.5`   (dp→px factor; the window stays the same pixel size)
 *  - `-PprobeOut=<png>`             (output path)
 *  - `-PprobeRenderApi=SOFTWARE|OPENGL|DIRECT3D` (skiko backend; omit for the default)
 *
 * `-Dsun.java2d.uiScale=1` is set by the task so AWT user space == physical pixels: the window is
 * exactly [WIDTH]×[HEIGHT] device pixels and Robot's screenshot rectangle is exact.
 */
private const val DEFAULT_WIDTH = 1440
private const val DEFAULT_HEIGHT = 1080

/** The fixed bilingual sample. Same string in every panel; only the style changes. */
private const val SAMPLE_HEADING = "书架 · Shiori Library"
private const val SAMPLE_BODY =
    "中英混排正文：漫画更新检查已完成，共 128 章未读。All synced on 2026-11-25 — 第 42 话。"
private const val SAMPLE_BUTTON = "开始阅读 / Start reading"
private const val SAMPLE_CAPTION =
    "最后更新：刚刚 · 来源：Komikku / MangaDex · 已下载 3 章 · Last read 2026-11-25"

private fun property(key: String, default: String): String =
    System.getProperty(key)?.takeIf { it.isNotBlank() } ?: default

private val outFile: File = File(property("shiori.fontprobe.out", "build/t31-probe.png")).absoluteFile
private val mode: String = property("shiori.fontprobe.mode", "render")
private val densityValue: Float = property("shiori.fontprobe.density", "1.5").toFloat()
private val widthPx: Int = property("shiori.fontprobe.width", DEFAULT_WIDTH.toString()).toInt()
private val heightPx: Int = property("shiori.fontprobe.height", DEFAULT_HEIGHT.toString()).toInt()

fun main() {
    application {
        val windowState = rememberWindowState(
            size = DpSize((widthPx / densityValue).dp, (heightPx / densityValue).dp),
            position = WindowPosition(0.dp, 0.dp),
        )
        var captured = false
        Window(
            onCloseRequest = { exitApplication() },
            state = windowState,
            title = "Shiori T31 font probe",
            undecorated = true,
            resizable = false,
            alwaysOnTop = true,
        ) {
            LaunchedEffect(Unit) {
                window.setLocation(0, 0)
                window.setSize(widthPx, heightPx)
                window.toFront()
                window.requestFocus()
                // Font manager lookup + first frame + Material color animation settle.
                delay(1500)
                if (!captured) {
                    captured = true
                    capture()
                    exitApplication()
                }
            }
            // The density under test is *ours*, not AWT's: `sun.java2d.uiScale=1` keeps the
            // window at device pixels, so this composition local alone decides dp→px.
            CompositionLocalProvider(LocalDensity provides Density(densityValue, 1f)) {
                ProbeContent()
            }
        }
    }
}

private fun capture() {
    outFile.parentFile?.mkdirs()
    runCatching {
        val image = Robot().createScreenCapture(Rectangle(0, 0, widthPx, heightPx))
        ImageIO.write(image, "png", outFile)
        println(
            "FONTPROBE_OK out=${outFile.absolutePath} mode=$mode density=$densityValue " +
                "size=${widthPx}x${heightPx} renderApi=${System.getProperty("skiko.renderApi") ?: "default"} " +
                "java2dUiScale=${System.getProperty("sun.java2d.uiScale")}",
        )
    }.onFailure {
        println("FONTPROBE_FAIL ${it::class.java.simpleName}: ${it.message}")
        it.printStackTrace()
    }
}

// ---------------------------------------------------------------------------------------------
// Composition
// ---------------------------------------------------------------------------------------------

@Composable
private fun ProbeContent() {
    val groups = variants(mode)
    val columns = when {
        groups.size >= 4 -> 2
        else -> 1
    }
    val d = LocalDensity.current
    val gutter = (6 / d.density).dp

    Column(Modifier.fillMaxSize().background(Color(0xFFE8EAED))) {
        Text(
            text = "T31 font probe · mode=$mode · density=$densityValue · ${widthPx}×${heightPx}px · " +
                "renderApi=${System.getProperty("skiko.renderApi") ?: "default"}",
            style = annotationStyle(),
            modifier = Modifier.padding(start = 10.dp, top = 6.dp, bottom = 2.dp),
        )
        Column(
            Modifier.padding(6.dp),
            verticalArrangement = Arrangement.spacedBy(gutter),
        ) {
            groups.chunked(columns).forEach { rowGroups ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gutter)) {
                    rowGroups.forEach { group ->
                        Panel(
                            label = group.label,
                            typography = group.typography,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    // Keep the last row's single panel the same width as the others.
                    repeat(columns - rowGroups.size) {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun Panel(label: String, typography: Typography, modifier: Modifier) {
    MaterialTheme(colorScheme = lightColorScheme(), typography = typography) {
        Box(modifier.background(Color.White)) {
            Column(Modifier.padding(12.dp)) {
                // The label is deliberately independent of the variant so the annotation itself
                // never becomes the thing being compared.
                Text(label, style = annotationStyle(), color = Color(0xFF0B6E4F))
                Spacer(Modifier.height(6.dp))
                Text(
                    SAMPLE_HEADING,
                    style = MaterialTheme.typography.titleLarge,
                    color = Color(0xFF15181C),
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    SAMPLE_BODY,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color(0xFF15181C),
                )
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Button(onClick = {}) { Text(SAMPLE_BUTTON) }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    SAMPLE_CAPTION,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFF4A4F55),
                )
            }
        }
    }
}

/** 11sp, normal weight, green-grey: a ruler that does not move between panels. */
private fun annotationStyle(): TextStyle = TextStyle(
    fontFamily = ShioriFonts.family,
    fontSize = 11.sp,
    lineHeight = 15.sp,
    fontWeight = FontWeight.Normal,
    color = Color(0xFF5F6368),
)

private data class Variant(val label: String, val typography: Typography)

private fun variants(mode: String): List<Variant> = when (mode) {
    "metrics" -> metricsVariants()
    "weight" -> weightVariants()
    "family" -> familyVariants()
    "density" -> listOf(Variant("T28 typography (density 由窗口参数决定)", shioriTypography()))
    else -> listOf(Variant("Shiori T28 typography (renderApi 对比)", shioriTypography()))
}

/**
 * Which weights the installed CJK face actually has. Microsoft YaHei ships Regular (400) and
 * Bold (700) only, so a `Medium` (500) request has to be mapped by Skia — and the T31 measurement
 * showed the result is pixel-identical to Regular. Bold is the only weight that changes anything.
 */
private fun weightVariants(): List<Variant> {
    val base = shioriTypography()
    val combos = listOf(
        14f to FontWeight.Normal,
        14f to FontWeight.SemiBold,
        14f to FontWeight.Bold,
        15f to FontWeight.Bold,
    )
    return combos.map { (size, weight) ->
        val lineHeight = 20f * size / 14f
        Variant(
            label = "body ${size.toInt()}sp · ${weightLabel(weight)} (w${weight.weight})",
            typography = base.copy(
                bodyMedium = base.bodyMedium.copy(
                    fontSize = size.sp,
                    lineHeight = lineHeight.sp,
                    fontWeight = weight,
                ),
                labelLarge = base.labelLarge.copy(
                    fontSize = size.sp,
                    lineHeight = lineHeight.sp,
                    fontWeight = weight,
                ),
            ),
        )
    }
}

/**
 * Size/weight compensation for grayscale antialiasing: body text and the button label are the two
 * roles the user reads all day, so they move together. Line height is scaled with the font size
 * (M3 default is 14/20), keeping the same text density per line.
 */
private fun metricsVariants(): List<Variant> {
    val base = shioriTypography()
    val combos = listOf(
        14f to FontWeight.Normal,
        15f to FontWeight.Normal,
        16f to FontWeight.Normal,
        14f to FontWeight.Medium,
        15f to FontWeight.Medium,
        16f to FontWeight.Medium,
    )
    return combos.map { (size, weight) ->
        val lineHeight = 20f * size / 14f
        Variant(
            label = "body/label ${size.toInt()}sp · ${weightLabel(weight)}" +
                if (size == 14f && weight == FontWeight.Normal) " (T28 status quo)" else "",
            typography = base.copy(
                bodyMedium = base.bodyMedium.copy(
                    fontSize = size.sp,
                    lineHeight = lineHeight.sp,
                    fontWeight = weight,
                ),
                labelLarge = base.labelLarge.copy(
                    fontSize = size.sp,
                    lineHeight = lineHeight.sp,
                    fontWeight = weight,
                ),
            ),
        )
    }
}

private fun weightLabel(weight: FontWeight): String = when (weight.weight) {
    400 -> "Normal"
    500 -> "Medium"
    600 -> "SemiBold"
    700 -> "Bold"
    else -> "w${weight.weight}"
}

private class FamilySpec(val label: String, val family: FontFamily, val probeName: String?)

private fun familyVariants(): List<Variant> = listOf(
    FamilySpec("Microsoft YaHei UI (T28 explicit)", FontFamily("Microsoft YaHei UI"), "Microsoft YaHei UI"),
    FamilySpec("FontFamily.Default (system fallback)", FontFamily.Default, null),
    FamilySpec("Microsoft YaHei", FontFamily("Microsoft YaHei"), "Microsoft YaHei"),
    FamilySpec("Segoe UI (Latin face)", FontFamily("Segoe UI"), "Segoe UI"),
).map { spec ->
    // The annotation reports what the OS font manager says, so the screenshot itself proves the
    // family really exists instead of silently falling back.
    val installed = spec.probeName
        ?.let { name -> if (ShioriFonts.isInstalled(name)) "yes" else "no" }
        ?: "platform default"
    Variant("${spec.label} — installed=$installed", shioriTypography(spec.family))
}
