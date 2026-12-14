package app.shiori.ui.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import app.shiori.ui.ShioriTestTags

/**
 * The ImageLoader the reader draws with.
 *
 * The desktop host builds it explicitly ([app.shiori.desktop.reader.ShioriImageLoaders]) with a
 * memory cache and an on-disk cache under the app data directory — ADR-0001 R4/M2 says the UI
 * layer must not rely on an implicit Android-style singleton. The local defaults here keep
 * previews and UI tests working when no host loader is provided.
 */
val LocalShioriImageLoader = staticCompositionLocalOf<ImageLoader?> { null }

/** Render state of a single page, also used by tests to wait for decoded pixels. */
enum class ReaderPageLoadState { LOADING, READY, FAILED }

/**
 * One page image, loaded through Coil 3's JVM pipeline (`FileUriFetcher` + `SkiaImageDecoder`).
 *
 * Failure is rendered inline (page number + reason) exactly like upstream's error page holder,
 * and never crash the reader.
 */
@Composable
fun ReaderPageImage(
    page: ReaderPage,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Fit,
    onStateChange: ((ReaderPageLoadState) -> Unit)? = null,
) {
    val platformContext = LocalPlatformContext.current
    // Host-provided loader (desktop: memory + disk cache) wins; otherwise a minimal JVM loader
    // that can still read local `file:` pages (Coil's FileUriFetcher is not a default component
    // on the JVM variant) keeps previews and UI tests working.
    val loader = LocalShioriImageLoader.current
        ?: remember(platformContext) {
            ImageLoader.Builder(platformContext)
                .components { add(LocalFileUriFetcher.Factory(), coil3.Uri::class) }
                .build()
        }
    val request = remember(page.url, loader) {
        ImageRequest.Builder(platformContext)
            .data(page.url)
            .build()
    }

    var state by remember(page.url) { mutableStateOf(ReaderPageLoadState.LOADING) }
    // T13: failures carry a reason (e.g. "第 3 页未下载，且当前无法连接扩展宿主（离线）" from the
    // offline reader), so a partially downloaded chapter explains its gaps instead of showing a
    // bare internal URL.
    var errorMessage by remember(page.url) { mutableStateOf<String?>(null) }

    fun update(next: ReaderPageLoadState) {
        if (state != next) {
            state = next
            onStateChange?.invoke(next)
        }
    }

    Box(
        modifier = modifier
            .background(Color(0xFF121212))
            .testTag(ShioriTestTags.readerPage(page.index)),
        contentAlignment = Alignment.Center,
    ) {
        AsyncImage(
            model = request,
            imageLoader = loader,
            contentDescription = "第 ${page.number} 页",
            modifier = Modifier.fillMaxSize(),
            contentScale = contentScale,
            onLoading = { update(ReaderPageLoadState.LOADING) },
            onSuccess = {
                errorMessage = null
                update(ReaderPageLoadState.READY)
            },
            onError = { error ->
                errorMessage = error.result.throwable.message
                    ?: error.result.throwable::class.simpleName
                update(ReaderPageLoadState.FAILED)
            },
        )

        when (state) {
            ReaderPageLoadState.LOADING -> CircularProgressIndicator(
                modifier = Modifier.testTag(ShioriTestTags.READER_PAGE_LOADING),
                color = MaterialTheme.colorScheme.primary,
            )

            ReaderPageLoadState.FAILED -> Text(
                text = buildString {
                    append("第 ${page.number} 页加载失败")
                    append("\n")
                    append(errorMessage?.takeIf { it.isNotBlank() } ?: page.url)
                },
                modifier = Modifier
                    .padding(24.dp)
                    .testTag(ShioriTestTags.READER_PAGE_ERROR),
                color = MaterialTheme.colorScheme.error,
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodyMedium,
            )

            ReaderPageLoadState.READY -> Unit
        }
    }
}




