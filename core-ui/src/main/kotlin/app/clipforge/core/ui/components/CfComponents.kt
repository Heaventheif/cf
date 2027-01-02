package app.clipforge.core.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.clipforge.core.ui.theme.TimecodeFormat
import app.clipforge.core.ui.theme.TimecodeMicro

/** ClipForge UI kit: the shared surfaces, actions and badges every screen is assembled from. */

// ───────────────────────────────── Containers ─────────────────────────────────

/**
 * One grouped section (a Settings group, an export option group, a relink header): a raised
 * card with a hairline border, an optional [title] and [icon] header, and a 14dp radius.
 */
@Composable
fun CfSectionCard(
    modifier: Modifier = Modifier,
    title: String? = null,
    icon: ImageVector? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.medium)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (title != null || icon != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (icon != null) CfIconBadge(icon, size = 30.dp)
                if (title != null) {
                    Text(
                        title,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
        content()
    }
}

/**
 * A settings-style row: a [leading] slot (an icon badge or a switch), [title] with an optional
 * [description] beneath it, and a [trailing] slot (a switch, a value, a chevron).
 */
@Composable
fun CfSettingsRow(
    title: String,
    modifier: Modifier = Modifier,
    description: String? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = modifier.fillMaxWidth().heightIn(min = 56.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        leading?.invoke()
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
            if (description != null) {
                Text(
                    description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        trailing?.invoke()
    }
}

/** Hairline separator inside a card or between list rows. */
@Composable
fun CfDivider(modifier: Modifier = Modifier) {
    HorizontalDivider(
        modifier = modifier,
        color = MaterialTheme.colorScheme.outlineVariant,
        thickness = Dp.Hairline,
    )
}

/** A rounded square badge holding an icon: the leading element of options, rows and empty states. */
@Composable
fun CfIconBadge(
    icon: ImageVector,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
    tint: Color = MaterialTheme.colorScheme.primary,
    container: Color = MaterialTheme.colorScheme.primaryContainer,
) {
    Box(
        modifier = modifier
            .size(size)
            .clip(MaterialTheme.shapes.small)
            .background(container),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(size * 0.5f))
    }
}

// ───────────────────────────────── Actions ─────────────────────────────────

/** The one primary action of a surface: filled, 48dp, label-large, 10dp radius. */
@Composable
fun CfPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    destructive: Boolean = false,
) {
    val colors = if (destructive) {
        ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.error,
            contentColor = MaterialTheme.colorScheme.onError,
        )
    } else {
        ButtonDefaults.buttonColors()
    }
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = MaterialTheme.shapes.small,
        colors = colors,
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
        modifier = modifier.heightIn(min = 48.dp),
    ) {
        CfButtonContent(text, icon)
    }
}

/** A secondary action on the same surface: tonal container, accent-tinted label. */
@Composable
fun CfTonalButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
) {
    FilledTonalButton(
        onClick = onClick,
        enabled = enabled,
        shape = MaterialTheme.shapes.small,
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
        modifier = modifier.heightIn(min = 44.dp),
    ) {
        CfButtonContent(text, icon)
    }
}

/** An outlined action: lower emphasis than [CfTonalButton]. */
@Composable
fun CfOutlinedButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    destructive: Boolean = false,
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = MaterialTheme.shapes.small,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
        modifier = modifier.heightIn(min = 44.dp),
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text,
            style = MaterialTheme.typography.labelLarge,
            color = if (destructive) MaterialTheme.colorScheme.error else Color.Unspecified,
        )
    }
}

@Composable
private fun RowScope.CfButtonContent(text: String, icon: ImageVector?) {
    if (icon != null) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
    }
    Text(text, style = MaterialTheme.typography.labelLarge)
}

// ───────────────────────────────── Dialog ─────────────────────────────────

/**
 * The app dialog: a 24dp radius, a filled error-colored confirm for destructive actions and
 * accent-tinted text buttons otherwise. Every confirmation in the app goes through it.
 */
@Composable
fun CfAlertDialog(
    onDismissRequest: () -> Unit,
    title: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    text: String? = null,
    icon: ImageVector? = null,
    dismissLabel: String? = null,
    destructive: Boolean = false,
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        shape = MaterialTheme.shapes.extraLarge,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        icon = icon?.let { { Icon(it, contentDescription = null, tint = MaterialTheme.colorScheme.primary) } },
        title = { Text(title, style = MaterialTheme.typography.titleLarge) },
        text = text?.let {
            { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        },
        confirmButton = {
            if (destructive) {
                CfPrimaryButton(text = confirmLabel, onClick = onConfirm, destructive = true)
            } else {
                TextButton(onClick = onConfirm) { Text(confirmLabel, style = MaterialTheme.typography.labelLarge) }
            }
        },
        dismissButton = if (dismissLabel == null) {
            null
        } else {
            {
                TextButton(onClick = onDismissRequest) {
                    Text(
                        dismissLabel,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
    )
}

// ───────────────────────────────── Feedback ─────────────────────────────────

/** Severity of a [CfStatusPill] / [CfInlineNotice]. */
enum class CfNoticeKind { INFO, WARNING, ERROR, SUCCESS }

private data class NoticeColors(val container: Color, val content: Color, val dot: Color)

@Composable
private fun noticeColors(kind: CfNoticeKind): NoticeColors {
    val m = MaterialTheme.colorScheme
    return when (kind) {
        CfNoticeKind.INFO -> NoticeColors(m.surfaceContainerHigh, m.onSurfaceVariant, m.primary)
        CfNoticeKind.WARNING -> NoticeColors(m.tertiaryContainer, m.onTertiaryContainer, m.tertiary)
        CfNoticeKind.ERROR -> NoticeColors(m.errorContainer, m.onErrorContainer, m.error)
        CfNoticeKind.SUCCESS -> NoticeColors(m.primaryContainer, m.onPrimaryContainer, m.primary)
    }
}

/** A rounded pill with a colored dot: the floating status banner over the preview. */
@Composable
fun CfStatusPill(
    text: String,
    kind: CfNoticeKind,
    modifier: Modifier = Modifier,
    onDismiss: (() -> Unit)? = null,
    dismissLabel: String? = null,
) {
    val colors = noticeColors(kind)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .clip(MaterialTheme.shapes.extraLarge)
            .background(colors.container.copy(alpha = 0.94f))
            .padding(start = 12.dp, end = if (onDismiss != null) 4.dp else 12.dp, top = 6.dp, bottom = 6.dp),
    ) {
        Box(Modifier.size(7.dp).clip(CircleShape).background(colors.dot))
        Spacer(Modifier.width(8.dp))
        Text(
            text,
            style = MaterialTheme.typography.labelMedium,
            color = colors.content,
            maxLines = 2,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (onDismiss != null && dismissLabel != null) {
            TextButton(
                onClick = onDismiss,
                contentPadding = PaddingValues(horizontal = 8.dp),
                modifier = Modifier.heightIn(min = 32.dp),
            ) { Text(dismissLabel, style = MaterialTheme.typography.labelMedium, color = colors.content) }
        }
    }
}

/** An inline notice block inside a panel or sheet (an error under a form, a missing-permission hint). */
@Composable
fun CfInlineNotice(
    text: String,
    kind: CfNoticeKind,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    val colors = noticeColors(kind)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .background(colors.container)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Text(text, style = MaterialTheme.typography.bodySmall, color = colors.content, modifier = Modifier.weight(1f))
        trailing?.invoke()
    }
}

// ───────────────────────────────── Empty / hero states ─────────────────────────────────

/** Centered empty state: a large tinted badge, a title, a line of body copy and the actions. */
@Composable
fun CfEmptyState(
    icon: ImageVector,
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    actions: @Composable ColumnScope.() -> Unit = {},
) {
    Column(
        modifier = modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        CfIconBadge(icon, size = 72.dp, container = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f))
        Text(
            title,
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
        Text(
            body,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        actions()
    }
}

/** Duration pill over a thumbnail ("0:24"), Latin digits in every locale. */
@Composable
fun CfDurationPill(durationMs: Long, modifier: Modifier = Modifier) {
    if (durationMs <= 0L) return
    Text(
        text = TimecodeFormat.msToMinSec(durationMs),
        style = TimecodeMicro,
        color = Color.White,
        modifier = modifier
            .clip(MaterialTheme.shapes.extraSmall)
            .background(Color.Black.copy(alpha = 0.72f))
            .padding(horizontal = 5.dp, vertical = 1.dp),
    )
}
