package app.shiori.ui.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier

/** What a cover needs, independent of the loader (Coil 3 lands in M2, ADR-0001 R4). */
data class ShioriCoverModel(
    val url: String?,
    val seed: Int,
    val title: String,
)

/**
 * ADR-0001 D6 — `LocalContext` replacement #3 (upstream: Coil's `context.imageLoader`).
 *
 * M1 draws a deterministic gradient placeholder. M2 swaps in a Coil3 implementation of
 * [Cover] (`AsyncImage`) without touching the screens.
 */
interface ShioriImages {
    @Composable
    fun Cover(model: ShioriCoverModel, modifier: Modifier)

    companion object {
        val Placeholder: ShioriImages = PlaceholderImages
    }
}

val LocalShioriImages = staticCompositionLocalOf<ShioriImages> { ShioriImages.Placeholder }
