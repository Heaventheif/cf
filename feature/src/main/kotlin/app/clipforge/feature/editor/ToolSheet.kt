package app.clipforge.feature.editor

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.clipforge.feature.R

/**
 * Studio tool sheet: a structured bottom dock, not a modal. A grabber, a header row (what is being
 * edited, the tool's title and a check to apply and close) and the panel body. The sheet takes the
 * height its parent gives it (the editor's bottom zone), so opening a tool never resizes the
 * preview; the body scrolls inside whatever is left.
 */
@Composable
internal fun ToolSheet(
    title: String,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    toolKey: Any? = null,
    /**
     * Kind of the clip being edited; shows as a leading chip in the header (null = project tool).
     */
    kind: String? = null,
    scrollable: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape =
            androidx.compose.foundation.shape.RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Grabber: the same affordance as every other sheet in the app.
            Box(
                Modifier.padding(top = 10.dp, bottom = 4.dp)
                    .width(36.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(MaterialTheme.colorScheme.outline)
                    .align(Alignment.CenterHorizontally)
            )
            // Header: the edited kind, the title, then the check.
            Row(
                modifier = Modifier.fillMaxWidth().height(48.dp).padding(start = 16.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (kind != null) {
                    KindChip(kind)
                    Spacer(Modifier.width(10.dp))
                }
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                IconButton(
                    onClick = onClose,
                    modifier =
                        Modifier.clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primaryContainer),
                ) {
                    Icon(
                        Icons.Outlined.Check,
                        contentDescription = stringResource(R.string.close),
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 1.dp)
            // Body: animated when switching tools. The scroll state lives OUTSIDE
            // AnimatedContent so the overflow fade below tracks the CURRENT panel's scroll.
            val scroll = rememberScrollState()
            // Subtle overflow hint: a gradient fade at the bottom edge while (and only while)
            // the panel's content can still scroll down — invisible once fully scrolled.
            val canScrollDown by remember { derivedStateOf { scroll.value < scroll.maxValue } }
            Box(modifier = Modifier.fillMaxWidth().weight(1f, fill = false)) {
                AnimatedContent(
                    modifier = Modifier.fillMaxWidth(),
                    targetState = toolKey,
                    transitionSpec = {
                        (slideInVertically(initialOffsetY = { it / 4 }) + fadeIn()).togetherWith(
                            slideOutVertically(targetOffsetY = { -it / 4 }) + fadeOut()
                        )
                    },
                    label = "toolsheet",
                ) { targetToolKey ->
                    // CONSUME the target state. key(targetToolKey) resets the panel's own
                    // remembered UI state per tool and stops the outgoing content from flashing the
                    // incoming panel's state during the transition.
                    androidx.compose.runtime.key(targetToolKey) {
                        if (scrollable) {
                            Column(
                                modifier =
                                    Modifier.fillMaxWidth()
                                        .verticalScroll(scroll)
                                        .padding(horizontal = 16.dp)
                                        .padding(top = 12.dp, bottom = 16.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                content()
                            }
                        } else {
                            // Panels that own their scrolling (one LazyColumn list) must not sit
                            // inside
                            // verticalScroll (infinite max height crashes); they fill the sheet's
                            // bounded body.
                            Box(
                                modifier =
                                    Modifier.fillMaxSize()
                                        .padding(horizontal = 16.dp)
                                        .padding(bottom = 12.dp)
                            ) {
                                // content is a ColumnScope extension — invoke it with
                                // an explicit receiver outside a Column lambda.
                                with(this@Column) { content() }
                            }
                        }
                    }
                }
                if (scrollable && canScrollDown) {
                    Box(
                        modifier =
                            Modifier.align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .height(14.dp)
                                .background(
                                    Brush.verticalGradient(
                                        0f to androidx.compose.ui.graphics.Color.Transparent,
                                        1f to MaterialTheme.colorScheme.surfaceContainerLow,
                                    )
                                )
                    )
                }
            }
        }
    }
}

/** A small rounded badge with the kind's icon: what the open tool edits. */
@Composable
private fun KindChip(kind: String) {
    Box(
        modifier =
            Modifier.size(32.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            kindIcon(kind),
            contentDescription = stringResource(kindLabelOf(kind)),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
    }
}
