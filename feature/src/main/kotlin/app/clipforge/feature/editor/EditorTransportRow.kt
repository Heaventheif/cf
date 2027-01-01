package app.clipforge.feature.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Redo
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.SettingsOverscan
import androidx.compose.material.icons.outlined.ZoomIn
import androidx.compose.material.icons.outlined.ZoomOut
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.clipforge.core.ui.theme.TimecodeDisplay
import app.clipforge.core.ui.theme.TimecodeFormat
import app.clipforge.feature.R

/**
 * The transport strip between the preview and the tools: the live timecode (position over
 * duration) on the start side, play at the centre, undo / redo and the view menu on the end side.
 * The clock is its OWN live-position observer so the editor tree around it stays quiet.
 */
@Composable
internal fun EditorTransportRow(
    uiState: UiState,
    viewModel: EditorViewModel,
    snapEnabled: Boolean,
    onToggleSnap: () -> Unit,
    onZoomBy: (Float) -> Unit,
    onZoomFit: () -> Unit,
    onFullscreen: () -> Unit,
) {
    // Resolved once here: the semantics lambdas below are not composable.
    val playLabel = stringResource(if (uiState.isPlaying) R.string.pause else R.string.play)
    val redoLabel = stringResource(R.string.redo)
    val undoLabel = stringResource(R.string.undo)
    TimeDirection {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TransportTimecode(viewModel.livePositionUs, uiState.durationUs)
            Box {
                var viewMenu by remember { mutableStateOf(false) }
                TransportIconButton(
                    onClick = { viewMenu = true },
                    contentDescription = stringResource(R.string.view_options),
                ) {
                    Icon(
                        Icons.Default.MoreVert,
                        contentDescription = null,
                        modifier = Modifier.size(22.dp),
                    )
                }
                DropdownMenu(
                    expanded = viewMenu,
                    onDismissRequest = { viewMenu = false },
                ) {
                    // Frame stepping keeps the menu open on purpose: a tap is one frame.
                    TimeDirection {
                        Row {
                            FrameStepButton(forward = false, onStep = { viewModel.stepFramesPrecise(it) })
                            FrameStepButton(forward = true, onStep = { viewModel.stepFramesPrecise(it) })
                        }
                    }
                    DropdownMenuItem(
                        text = {
                            Text(
                                stringResource(
                                    if (snapEnabled) R.string.snap_on else R.string.snap_off,
                                ),
                            )
                        },
                        leadingIcon = {
                            Icon(
                                if (snapEnabled) Icons.Default.Link else Icons.Default.LinkOff,
                                contentDescription = null,
                            )
                        },
                        onClick = {
                            viewMenu = false
                            onToggleSnap()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.zoom_in_timeline)) },
                        leadingIcon = { Icon(Icons.Outlined.ZoomIn, contentDescription = null) },
                        onClick = {
                            viewMenu = false
                            onZoomBy(1.6f)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.zoom_out_timeline)) },
                        leadingIcon = { Icon(Icons.Outlined.ZoomOut, contentDescription = null) },
                        onClick = {
                            viewMenu = false
                            onZoomBy(1f / 1.6f)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.zoom_fit_project)) },
                        leadingIcon = {
                            Icon(Icons.Outlined.SettingsOverscan, contentDescription = null)
                        },
                        onClick = {
                            viewMenu = false
                            onZoomFit()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.fullscreen_preview)) },
                        leadingIcon = {
                            Icon(Icons.Outlined.Fullscreen, contentDescription = null)
                        },
                        onClick = {
                            viewMenu = false
                            onFullscreen()
                        },
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            // Play / pause: the one filled circle in the strip.
            IconButton(
                onClick = { viewModel.togglePlay() },
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary)
                    .semantics { contentDescription = playLabel },
            ) {
                Icon(
                    if (uiState.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(26.dp),
                )
            }
            Spacer(Modifier.weight(1f))
            IconButton(
                onClick = { viewModel.redo() },
                enabled = uiState.canRedo,
                modifier = Modifier.semantics { contentDescription = redoLabel },
            ) {
                Icon(Icons.AutoMirrored.Outlined.Redo, contentDescription = null)
            }
            IconButton(
                onClick = { viewModel.undo() },
                enabled = uiState.canUndo,
                modifier = Modifier.semantics { contentDescription = undoLabel },
            ) {
                Icon(Icons.AutoMirrored.Outlined.Undo, contentDescription = null)
            }
        }
    }
}

/**
 * Position / duration in tabular monospace; recomposes alone at the playhead rate. LTR in every
 * language: the clock reads with the timeline, which is always left-to-right.
 */
@Composable
private fun TransportTimecode(position: kotlinx.coroutines.flow.StateFlow<Long>, durationUs: Long) {
    val pos by position.collectAsState()
    androidx.compose.runtime.CompositionLocalProvider(
        androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr,
    ) {
        Text(
            text = TimecodeFormat.usRange(pos, durationUs),
            style = TimecodeDisplay,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Clip,
            modifier = Modifier.padding(start = 8.dp, end = 4.dp),
        )
    }
}
