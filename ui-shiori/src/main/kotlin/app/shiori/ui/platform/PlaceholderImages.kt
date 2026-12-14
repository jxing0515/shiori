package app.shiori.ui.platform

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import app.shiori.ui.ShioriTestTags
import kotlin.math.absoluteValue

/**
 * M1 image loader: a deterministic gradient cover with the first glyph of the title.
 * No network, no Coil, no Context — but the same call site the M2 Coil implementation uses.
 */
object PlaceholderImages : ShioriImages {
    @Composable
    override fun Cover(model: ShioriCoverModel, modifier: Modifier) {
        val hue = (model.seed.absoluteValue % 360).toFloat()
        val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
        val saturation = if (dark) 0.45f else 0.35f
        val start = Color.hsl(hue, saturation, if (dark) 0.32f else 0.78f)
        val end = Color.hsl((hue + 42f) % 360f, saturation, if (dark) 0.18f else 0.62f)
        Box(
            modifier = modifier
                .testTag(ShioriTestTags.coverPlaceholder(model.title))
                .background(Brush.linearGradient(listOf(start, end))),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = model.title.take(2),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                color = Color.White.copy(alpha = 0.92f),
            )
        }
    }
}

/**
 * `LocalContext` replacement for transient messages (upstream used Android Toasts). The app shell
 * wires this to its SnackbarHost; screens just call `LocalShioriNotifier.current.notify(...)`.
 */
fun interface ShioriNotifier {
    fun notify(message: String)
}

val LocalShioriNotifier = staticCompositionLocalOf<ShioriNotifier> { ShioriNotifier { } }

/** Convenience for `Modifier.fillMaxSize()` covers that should stay square-ish. */
internal fun Modifier.fillCoverBox(): Modifier = this.fillMaxSize()
