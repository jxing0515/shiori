package app.shiori.ui.reader

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset

/**
 * Zoom / pan state for one page (desktop replacement for the SSIV scale state upstream keeps in
 * `ReaderPageImageView`).
 *
 * Scale 1.0 means "fit the screen". Panning is only meaningful while zoomed: the page is drawn
 * with a graphics layer, so [offset] is a pixel translation applied after scaling.
 */
@Stable
class ReaderZoomState(
    private val minScale: Float = 1f,
    private val maxScale: Float = 4f,
) {
    var scale by mutableFloatStateOf(1f)
        private set

    var offset by mutableStateOf(Offset.Zero)
        private set

    val isZoomed: Boolean get() = scale > 1.001f

    fun zoomBy(factor: Float) = zoomTo(scale * factor)

    fun zoomTo(value: Float) {
        scale = value.coerceIn(minScale, maxScale)
        if (!isZoomed) offset = Offset.Zero
    }

    fun pan(delta: Offset) {
        if (isZoomed) offset += delta
    }

    fun reset() {
        scale = 1f
        offset = Offset.Zero
    }
}

