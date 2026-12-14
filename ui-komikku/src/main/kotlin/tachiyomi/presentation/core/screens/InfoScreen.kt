// SHIORI-ADAPTED (ADR-0001 D6 gate c): @PreviewLightDark preview function dropped;
// the annotation lives in Android tooling only (dev-only code, nothing else changed).
// SHIORI-ADAPTED (T41): added the nullable `contentMaxWidth` parameter (content column for the
// onboarding page); `null` — the default — keeps upstream's full-width behaviour exactly.
package tachiyomi.presentation.core.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Newspaper
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBarDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.util.secondaryItemAlpha

@Composable
fun InfoScreen(
    icon: ImageVector,
    headingText: String,
    subtitleText: String,
    acceptText: String,
    onAcceptClick: () -> Unit,
    canAccept: Boolean = true,
    rejectText: String? = null,
    onRejectClick: (() -> Unit)? = null,
    /**
     * SHIORI-ADAPTED (T41): width limit for the page body **and** the two bottom buttons.
     *
     * `null` (the upstream default) renders full width, unchanged. A caller that passes a value gets
     * a centred column of that width, with the padding of both the body and the bottom bar *inside*
     * the limit — so a 1400dp window shows an 808dp button (840 − 2 × 16dp padding) instead of a
     * 1340dp one. The bar keeps its full-width background and top rule: only its content is inset.
     */
    contentMaxWidth: Dp? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Scaffold(
        bottomBar = {
            val strokeWidth = Dp.Hairline
            val borderColor = MaterialTheme.colorScheme.outline
            Column(
                modifier = Modifier
                    .background(MaterialTheme.colorScheme.background)
                    .drawBehind {
                        drawLine(
                            borderColor,
                            Offset(0f, 0f),
                            Offset(size.width, 0f),
                            strokeWidth.value,
                        )
                    }
                    .windowInsetsPadding(NavigationBarDefaults.windowInsets),
            ) {
                InfoScreenBand(contentMaxWidth) {
                    Column(
                        modifier = Modifier.padding(
                            horizontal = MaterialTheme.padding.medium,
                            vertical = MaterialTheme.padding.small,
                        ),
                    ) {
                        Button(
                            modifier = Modifier.fillMaxWidth(),
                            enabled = canAccept,
                            onClick = onAcceptClick,
                        ) {
                            Text(text = acceptText)
                        }
                        if (rejectText != null && onRejectClick != null) {
                            OutlinedButton(
                                modifier = Modifier.fillMaxWidth(),
                                onClick = onRejectClick,
                            ) {
                                Text(text = rejectText)
                            }
                        }
                    }
                }
            }
        },
    ) { paddingValues ->
        // Status bar scrim
        Box(
            modifier = Modifier
                .zIndex(2f)
                .secondaryItemAlpha()
                .background(MaterialTheme.colorScheme.background)
                .fillMaxWidth()
                .height(paddingValues.calculateTopPadding()),
        )

        InfoScreenBand(contentMaxWidth) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .fillMaxWidth()
                    .padding(paddingValues)
                    .padding(top = 48.dp)
                    .padding(horizontal = MaterialTheme.padding.medium),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier
                        .padding(bottom = MaterialTheme.padding.small)
                        .size(48.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = headingText,
                    style = MaterialTheme.typography.headlineLarge,
                )
                Text(
                    text = subtitleText,
                    modifier = Modifier
                        .secondaryItemAlpha()
                        .padding(vertical = MaterialTheme.padding.small),
                    style = MaterialTheme.typography.titleSmall,
                )

                content()
            }
        }
    }
}

/**
 * SHIORI-ADAPTED (T41) — centres [content] in a column of at most [maxWidth].
 *
 * With `maxWidth == null` this is exactly `content()` (no extra layout node), which is what keeps
 * every other (future) caller of [InfoScreen] on the upstream rendering. Otherwise it is the same
 * `widthIn(max) + fillMaxWidth` pair the Shiori screens use: below the cap it is a no-op, above it
 * the content is centred and the surrounding background still spans the window.
 */
@Composable
private fun InfoScreenBand(maxWidth: Dp?, content: @Composable () -> Unit) {
    if (maxWidth == null) {
        content()
        return
    }
    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        Box(modifier = Modifier.widthIn(max = maxWidth).fillMaxWidth()) {
            content()
        }
    }
}

