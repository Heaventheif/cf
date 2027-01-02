package app.clipforge.core.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.clipforge.core.ui.R

/** Studio UI kit: the four shared controls every tool panel is rebuilt on. */

// StudioSliderRow

/**
 * Label on the left, LIVE tabular value pill on the right (tap the pill to reset to
 * [defaultValue]), thin slider below.
 */
@Composable
fun StudioSliderRow(
    label: String,
    value: Float,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: (() -> Unit)? = null,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    defaultValue: Float? = null,
    /** Draws a tick at this range position (e.g. the 0 of −1..+1 controls). */
    centerValue: Float? = null,
    formatValue: (Float) -> String = { "%.0f%%".format(it * 100) },
    enabled: Boolean = true,
    slider: @Composable (
        value: Float,
        onValueChange: (Float) -> Unit,
        onValueChangeFinished: (() -> Unit)?,
    ) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().alpha(if (enabled) 1f else 0.45f)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            // Live value pill — tap to reset to the default. A filled pill on the highest
            // surface: the number reads as a value you can tap, not as running text.
            // 48dp touch target + TalkBack hint (the pill used to be ~24dp tall with no
            // reset description).
            val resetHint = stringResource(R.string.slider_reset_hint)
            Box(
                modifier = Modifier
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .clickable(enabled = enabled && defaultValue != null) {
                        defaultValue?.let(onValueChange)
                        defaultValue?.let { onValueChangeFinished?.invoke() }
                    }
                    .semantics {
                        if (defaultValue != null) contentDescription = resetHint
                    },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .clip(MaterialTheme.shapes.extraSmall)
                        .background(
                            if (enabled) MaterialTheme.colorScheme.surfaceContainerHighest
                            else MaterialTheme.colorScheme.surfaceContainerHigh,
                        )
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        formatValue(value),
                        style = MaterialTheme.typography.labelLarge,
                        color = if (enabled) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.End,
                    )
                }
            }
        }
        Box(modifier = Modifier.fillMaxWidth()) {
            slider(
                value.coerceIn(valueRange.start, valueRange.endInclusive),
                onValueChange,
                onValueChangeFinished,
            )
            // Center-zero tick (e.g. the neutral point of a −1..+1 control).
            centerValue?.let { center ->
                val span = valueRange.endInclusive - valueRange.start
                if (span > 0f) {
                    val frac = ((center - valueRange.start) / span).coerceIn(0f, 1f)
                    val tickColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
                    Canvas(
                        modifier = Modifier
                            .matchParentSize()
                            .padding(top = 9.dp, bottom = 9.dp),
                    ) {
                        val x = size.width * frac
                        drawLine(
                            color = tickColor,
                            start = Offset(x, 0f),
                            end = Offset(x, size.height),
                            strokeWidth = 2f,
                        )
                    }
                }
            }
        }
    }
}

// StudioSegmentedControl

/**
 * Crisp 4dp-radius bordered segmented bar for 2–4 MUTUALLY EXCLUSIVE modes (Fit / Fill / Crop,
 * Place / Insert / Overwrite, H.264 / H.265, …).
 */
@Composable
fun <T> StudioSegmentedControl(
    options: List<Pair<T, String>>,
    selected: T?,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    /** Options the caller must block (e.g. H.265 without a HEVC encoder). */
    disabledKeys: Set<T> = emptySet(),
) {
    // More than three segments get cramped on a phone: use a menu instead.
    if (options.size > 3) {
        StudioDropdown(options, selected, onSelect, modifier, enabled = enabled, disabledKeys = disabledKeys)
        return
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .clip(MaterialTheme.shapes.small)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .border(
                1.dp,
                if (enabled) MaterialTheme.colorScheme.outline
                else MaterialTheme.colorScheme.outlineVariant,
                MaterialTheme.shapes.small,
            )
            .alpha(if (enabled) 1f else 0.45f),
    ) {
        options.forEachIndexed { index, (key, label) ->
            val active = key == selected
            val optionEnabled = enabled && key !in disabledKeys
            Box(
                modifier = Modifier
                    .weight(1f)
                    // A 2dp inset keeps the active segment reading as a pill INSIDE the track.
                    .padding(2.dp)
                    .clip(MaterialTheme.shapes.extraSmall)
                    .background(
                        if (active) MaterialTheme.colorScheme.primary
                        else Color.Transparent,
                    )
                    .clickable(enabled = optionEnabled) { onSelect(key) }
                    .padding(horizontal = 6.dp, vertical = 10.dp)
                    // TalkBack: a TAB with a selected state — previously each segment was an
                    // anonymous, stateless button. `this.` qualifier: the bare name would
                    // resolve to the composable's own `val selected` parameter (not
                    // reassignable) instead of SemanticsPropertyReceiver.selected.
                    .semantics {
                        role = Role.Tab
                        this.selected = active
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    style = MaterialTheme.typography.labelMedium,
                    color = when {
                        active -> MaterialTheme.colorScheme.onPrimary
                        !optionEnabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
                        else -> MaterialTheme.colorScheme.onSurface
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

// StudioColorSwatches

/**
 * Compact horizontal swatch row: an optional "none/transparent" swatch, the preset colors, and
 * an accent ring on the ACTIVE color. Replaces raw hex-picking chips. Each swatch is a 48dp
 * touch target wrapping the 30dp visible ring, and exposes a color NAME for TalkBack.
 */
@Composable
fun StudioColorSwatches(
    colors: List<String>,
    selectedHex: String?,
    onSelect: (String?) -> Unit,
    modifier: Modifier = Modifier,
    allowNone: Boolean = false,
) {
    Row(
        modifier = modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (allowNone) {
            Swatch(
                selected = selectedHex == null,
                none = true,
                onClick = { onSelect(null) },
            )
        }
        colors.forEach { hex ->
            Swatch(
                color = runCatching { Color(android.graphics.Color.parseColor(hex)) }
                    .getOrDefault(Color.White),
                selected = selectedHex.equals(hex, ignoreCase = true),
                none = false,
                label = swatchName(hex),
                onClick = { onSelect(hex) },
            )
        }
    }
}

/** TalkBack-friendly swatch name: a common-color match, else the hex code. */
@Composable
private fun swatchName(hex: String): String {
    val c = runCatching { android.graphics.Color.parseColor(hex) }.getOrNull() ?: return hex
    val r = android.graphics.Color.red(c)
    val g = android.graphics.Color.green(c)
    val b = android.graphics.Color.blue(c)
    val max = maxOf(r, g, b)
    val min = minOf(r, g, b)
    return when {
        max - min < 24 && max > 200 -> stringResource(R.string.color_white)
        max - min < 24 && max < 64 -> stringResource(R.string.color_black)
        max - min < 24 -> stringResource(R.string.color_gray)
        g > r && g > b -> if (max > 200) stringResource(R.string.color_lime)
            else stringResource(R.string.color_green)   // dark green stays green (was "cyan")
        r > g && r > b -> if (g in 91..155 && r > 200) stringResource(R.string.color_orange)
            else if (g > 155) stringResource(R.string.color_yellow)
            else if (b > 90) stringResource(R.string.color_pink) else stringResource(R.string.color_red)
        else -> when {
            g > 150 && b > 200 && r < 100 -> stringResource(R.string.color_cyan)
            // Low #6: purple/magenta (high R and B, low G) is purple, not "blue".
            r > 150 && b > 150 && g < 120 -> stringResource(R.string.color_purple)
            else -> stringResource(R.string.color_blue)
        }
    }
}

@Composable
private fun Swatch(
    color: Color = Color.Transparent,
    selected: Boolean,
    none: Boolean,
    label: String = "",
    onClick: () -> Unit,
) {
    val noneLabel = stringResource(R.string.color_none)
    Box(
        modifier = Modifier
            // 48dp TOUCH TARGET (a11y) around the 30dp visible ring — the 30dp swatch was a
            // sub-minimum target for thumbs and screen readers.
            .size(48.dp)
            .clickable(onClick = onClick)
            .semantics {
                contentDescription = if (none) noneLabel else label
                role = Role.Button
                this.selected = selected
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                .border(
                    width = if (selected) 2.dp else 1.dp,
                    color = if (selected) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.outline,
                    shape = CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (none) {
                // Diagonal slash = "no color". Color resolved OUTSIDE Canvas:
                // the DrawScope lambda is not composable context.
                val slashColor = MaterialTheme.colorScheme.onSurface
                Canvas(Modifier.size(14.dp)) {
                    drawLine(
                        color = slashColor,
                        start = Offset(0f, size.height),
                        end = Offset(size.width, 0f),
                        strokeWidth = 2.5f,
                    )
                }
            } else {
                Box(
                    Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(color),
                )
                if (selected) {
                    // A check mark over the color: the ring alone was hard to see on a
                    // swatch whose color is close to the accent.
                    Icon(
                        Icons.Filled.Check,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier
                            .size(18.dp)
                            .background(Color.Black.copy(alpha = 0.35f), CircleShape)
                            .padding(2.dp),
                    )
                }
            }
        }
    }
}

// StudioCollapsibleSection

/**
 * A titled group that folds: the 48dp header (title, an accent dot while something inside is
 * set but the group is folded, a trailing slot for a one-tap action) toggles the content. Long
 * tool panels show one or two open groups at a time instead of every control at once.
 */
@Composable
fun StudioCollapsibleSection(
    title: String,
    modifier: Modifier = Modifier,
    initiallyExpanded: Boolean = false,
    /** True when the group has a non-default effect; draws the accent dot while folded. */
    active: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(initiallyExpanded) }
    val expandedText = stringResource(R.string.section_expanded)
    val collapsedText = stringResource(R.string.section_collapsed)
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(MaterialTheme.shapes.small)
                .clickable { expanded = !expanded }
                .semantics {
                    role = Role.Button
                    stateDescription = if (expanded) expandedText else collapsedText
                }
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (active && !expanded) {
                Box(
                    Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary),
                )
                Spacer(Modifier.width(10.dp))
            }
            Text(
                title,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            trailing?.invoke()
            Icon(
                if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (expanded) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) { content() }
        }
    }
}
