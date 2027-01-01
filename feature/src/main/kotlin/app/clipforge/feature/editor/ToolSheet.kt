package app.clipforge.feature.editor

import androidx.compose.material.icons.outlined.Check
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.clipforge.feature.R

/**
 * Studio tool sheet: a structured bottom dock, not a modal. A grabber, a header row (the tool
 * switcher or the title + a check to apply and close) and the panel body.
 */
@Composable
internal fun ToolSheet(
    title: String,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    toolKey: Any? = null,
    scrollable: Boolean = true,
    /** Compact tool-pill switcher strip under the header (one-tap panel hopping, no re-open). */
    toolSwitcher: (@Composable () -> Unit)? = null,
    maxHeight: Dp = 340.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = androidx.compose.foundation.shape.RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 180.dp, max = maxHeight),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding(),
        ) {
            // Grabber: the same affordance as every other sheet in the app.
            Box(
                Modifier
                    .padding(top = 10.dp, bottom = 4.dp)
                    .width(36.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(MaterialTheme.colorScheme.outline)
                    .align(Alignment.CenterHorizontally),
            )
            // Header: switcher or title, then the check.
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .padding(start = 16.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // The switcher doubles as the title.
                if (toolSwitcher != null) {
                    Box(Modifier.weight(1f)) { toolSwitcher() }
                } else {
                    Text(
                        title,
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.weight(1f),
                    )
                }
                IconButton(
                    onClick = onClose,
                    modifier = Modifier
                        .clip(CircleShape)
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
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false),
            ) {
                AnimatedContent(
                    modifier = Modifier.fillMaxWidth(),
                    targetState = toolKey,
                    transitionSpec = {
                        (slideInVertically(initialOffsetY = { it / 4 }) + fadeIn())
                            .togetherWith(slideOutVertically(targetOffsetY = { -it / 4 }) + fadeOut())
                    },
                    label = "toolsheet",
                ) { targetToolKey ->
                    // Low #2: CONSUME the target state. key(targetToolKey) resets the panel's own
                    // remembered UI state per tool and stops the outgoing content from flashing the
                    // incoming panel's state during the transition.
                    androidx.compose.runtime.key(targetToolKey) {
                    if (scrollable) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(scroll)
                                .padding(horizontal = 16.dp)
                                .padding(top = 12.dp, bottom = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            content()
                        }
                    } else {
                        // Panels that own their scrolling (one LazyColumn list) must not sit inside
                        // verticalScroll (infinite max height crashes); they fill the sheet's bounded body.
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 16.dp)
                                .padding(bottom = 12.dp),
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
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .height(14.dp)
                            .background(
                                Brush.verticalGradient(
                                    0f to androidx.compose.ui.graphics.Color.Transparent,
                                    1f to MaterialTheme.colorScheme.surfaceContainerLow,
                                ),
                            ),
                    )
                }
            }
        }
    }
}
