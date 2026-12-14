package app.shiori.ui.components

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import kotlinx.collections.immutable.persistentListOf
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.screens.EmptyScreen
import tachiyomi.presentation.core.screens.EmptyScreenAction

/**
 * T26 — the one empty state every screen uses.
 *
 * Upstream already has `EmptyScreen` (ported verbatim, with an adapted `String` API); what was
 * inconsistent was how each Shiori screen called it: the hint line used different horizontal/
 * vertical padding, different alignment and sometimes different text styles. This wrapper fixes
 * the hint's typography/alignment/padding once, keeps the optional primary action (upstream's
 * `EmptyScreenAction`), and lets a caller attach a screen-specific test tag through [modifier].
 *
 * Screens must not build their own hint `Text` any more — buttons and hints then look the same on
 * every empty page (书架 / 历史 / 更新 / 搜索 / 下载 / 更新失败), which is what the T26 screenshot
 * comparison checks.
 */
@Composable
fun ShioriEmptyState(
    message: String,
    modifier: Modifier = Modifier,
    hint: String? = null,
    actionLabel: String? = null,
    actionIcon: ImageVector = Icons.AutoMirrored.Outlined.ArrowForward,
    onAction: (() -> Unit)? = null,
) {
    val helpText = hint
    EmptyScreen(
        message = message,
        modifier = modifier,
        actions = if (actionLabel != null && onAction != null) {
            persistentListOf(
                EmptyScreenAction(
                    label = actionLabel,
                    icon = actionIcon,
                    onClick = onAction,
                ),
            )
        } else {
            null
        },
        help = if (helpText == null) {
            null
        } else {
            {
                Text(
                    text = helpText,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            horizontal = MaterialTheme.padding.large,
                            vertical = MaterialTheme.padding.small,
                        ),
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
    )
}
