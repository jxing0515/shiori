package app.shiori.ui.platform

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import app.shiori.ui.ShioriTestTags
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.CachePolicy
import coil3.request.ImageRequest

/**
 * Real covers through the app's Coil 3 JVM pipeline (T19).
 *
 * The same [ImageLoader] the reader uses ([app.shiori.ui.reader.LocalShioriImageLoader]) is
 * passed in, so covers share its memory cache and its on-disk cache
 * (`<data dir>/cache/images`) with reader pages. Cover requests are plain HTTP(S) GETs executed
 * by Coil on its own dispatchers — the UI thread only composes — and they never go through the
 * extension host IPC: a cover URL the source returned is a public image URL, and paying one host
 * round-trip per row for it would make scrolling slower, not faster. Sources whose covers need
 * per-request auth/cookies therefore fall back to the placeholder (documented in ADR-0009); the
 * reader's page images still use the host fetcher where bytes must be authenticated.
 *
 * Degradation contract:
 *  - no URL / blank URL        -> the gradient placeholder (as before T19);
 *  - loading                   -> placeholder (no blank cells while books decode);
 *  - load failure / offline    -> placeholder again; the failure is left to Coil's cache policy.
 */
class CoilShioriImages(
    private val loader: ImageLoader,
) : ShioriImages {

    @Composable
    override fun Cover(model: ShioriCoverModel, modifier: Modifier) {
        val url = model.url?.trim()?.takeIf { it.isNotEmpty() }
        if (url == null) {
            PlaceholderImages.Cover(model, modifier)
            return
        }

        val context = LocalPlatformContext.current
        val request = remember(url) {
            ImageRequest.Builder(context)
                .data(url)
                .memoryCachePolicy(CachePolicy.ENABLED)
                .diskCachePolicy(CachePolicy.ENABLED)
                .build()
        }
        var loaded by remember(url) { mutableStateOf(false) }
        var failed by remember(url) { mutableStateOf(false) }

        Box(modifier = modifier) {
            if (!loaded) {
                PlaceholderImages.Cover(model, Modifier.fillMaxSize())
            }
            if (!failed) {
                AsyncImage(
                    model = request,
                    imageLoader = loader,
                    contentDescription = "封面：${model.title}",
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag(ShioriTestTags.coverImage(model.title)),
                    contentScale = ContentScale.Crop,
                    onSuccess = {
                        loaded = true
                        failed = false
                    },
                    onError = {
                        loaded = false
                        failed = true
                    },
                )
            }
        }
    }
}
