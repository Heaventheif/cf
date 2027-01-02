package app.clipforge.feature.editor

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.outlined.ZoomIn
import androidx.compose.material.icons.outlined.ZoomOut
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.clipforge.core.ui.theme.TimecodeDisplay
import app.clipforge.feature.R

/**
 * The slim row above the timeline: a `− 100% +` zoom stepper (the percentage itself is the "fit
 * whole project" button), then the snap toggle and frame stepping at the end. It replaces the zoom
 * items that used to hide in the transport menu, so zooming needs no slider and no menu.
 */
@Composable
internal fun TimelineHeader(
    zoomControl: TimelineZoomControl,
    snapEnabled: Boolean,
    onToggleSnap: () -> Unit,
    onStepFrames: (frames: Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val zoom = zoomControl.zoom
    val onZoomStep = zoomControl.onStep
    val onZoomFit = zoomControl.onFit
    val fitLabel = stringResource(R.string.zoom_fit_project)
    val percent = EditorLayout.zoomPercent(zoom)
    val zoomLevelLabel = stringResource(R.string.timeline_zoom_level, percent)
    val zoomOutLabel = stringResource(R.string.zoom_out_timeline)
    val zoomInLabel = stringResource(R.string.zoom_in_timeline)
    val snapLabel = stringResource(if (snapEnabled) R.string.snap_on else R.string.snap_off)
    TimeDirection {
        Row(
            modifier =
                modifier
                    .fillMaxWidth()
                    .height(EditorLayout.timelineHeaderHeight)
                    .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TransportIconButton(
                onClick = { onZoomStep(false) },
                contentDescription = zoomOutLabel,
            ) {
                Icon(
                    Icons.Outlined.ZoomOut,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                )
            }
            Text(
                text = "$percent%",
                style = TimecodeDisplay,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
                maxLines = 1,
                modifier =
                    Modifier.sizeIn(minWidth = 56.dp, minHeight = 48.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onZoomFit)
                        .semantics { contentDescription = "$zoomLevelLabel. $fitLabel" }
                        .padding(horizontal = 6.dp, vertical = 12.dp),
            )
            TransportIconButton(onClick = { onZoomStep(true) }, contentDescription = zoomInLabel) {
                Icon(
                    Icons.Outlined.ZoomIn,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                )
            }
            Spacer(Modifier.weight(1f))
            val snapTint =
                if (snapEnabled) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant
            TransportIconButton(onClick = onToggleSnap, contentDescription = snapLabel) {
                Icon(
                    if (snapEnabled) Icons.Default.Link else Icons.Default.LinkOff,
                    contentDescription = null,
                    tint = snapTint,
                    modifier = Modifier.size(20.dp),
                )
            }
            FrameStepButton(forward = false, onStep = onStepFrames)
            FrameStepButton(forward = true, onStep = onStepFrames)
        }
    }
}
