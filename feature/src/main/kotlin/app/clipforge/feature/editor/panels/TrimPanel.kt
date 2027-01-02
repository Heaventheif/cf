package app.clipforge.feature.editor.panels

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.clipforge.core.ui.components.StudioCollapsibleSection
import app.clipforge.core.ui.theme.TimecodeMicro
import app.clipforge.feature.R
import app.clipforge.feature.editor.TimeDirection
import app.clipforge.feature.editor.EditorViewModel
import app.clipforge.feature.editor.Hint
import app.clipforge.feature.editor.ThinSlider
import app.clipforge.feature.editor.formatTimeUs
import app.clipforge.feature.editor.UiState

/** Adds one-tap "Trim to Playhead" buttons and compact frame nudges alongside the sliders. */
@Composable
internal fun TrimPanel(state: UiState, viewModel: EditorViewModel) {
    val sel = state.selectedClip
    if (sel == null || sel.kind !in listOf("video", "image", "overlay", "audio", "text", "subtitle")) {
        Hint(stringResource(R.string.select_clip_on_timeline))
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            stringResource(R.string.trim_start, formatTimeUs(state.trimInUs)),
            style = MaterialTheme.typography.labelMedium,
        )
        TimeDirection {
            ThinSlider(
                value = state.trimInFraction,
                // The drag already scrubs (updateTrimIn seeks to the would-be in-point — fast
                // seek via scrubbing(true)); release commits the undoable TrimClipCommand.
                onValueChange = { viewModel.scrubbing(true); viewModel.updateTrimIn(it) },
                onValueChangeFinished = { viewModel.applyTrimIn(); viewModel.scrubbing(false) },
                valueRange = 0f..1f,
            )
        }
        Text(
            stringResource(R.string.trim_end, formatTimeUs(state.trimOutUs)),
            style = MaterialTheme.typography.labelMedium,
        )
        TimeDirection {
            ThinSlider(
                value = state.trimOutFraction,
                // NO-BLIND-CONTROLS: the out-handle drag now scrubs too — the preview seeks to
                // the would-be out-point (fast seek) so the release is never a surprise.
                onValueChange = { viewModel.scrubbing(true); viewModel.updateTrimOut(it) },
                onValueChangeFinished = { viewModel.applyTrimOut(); viewModel.scrubbing(false) },
                valueRange = 0f..1f,
            )
        }

        // One-tap snap to the playhead.
        TimeDirection {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = { viewModel.trimStartToPlayhead() }) {
                    Text(stringResource(R.string.trim_start_to_playhead), maxLines = 1)
                }
                OutlinedButton(onClick = { viewModel.trimEndToPlayhead() }) {
                    Text(stringResource(R.string.trim_end_to_playhead), maxLines = 1)
                }
            }
        }

        // Frame-level nudges: one row per edge, folded away until wanted.
        StudioCollapsibleSection(title = stringResource(R.string.frame_level_trim)) {
            TimeDirection {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = { viewModel.trimStartByFrames(-10) }) { Text("−10f", style = TimecodeMicro) }
                    OutlinedButton(onClick = { viewModel.trimStartByFrames(-1) }) { Text("−1f", style = TimecodeMicro) }
                    OutlinedButton(onClick = { viewModel.trimStartByFrames(1) }) { Text("+1f", style = TimecodeMicro) }
                    OutlinedButton(onClick = { viewModel.trimStartByFrames(10) }) { Text("+10f", style = TimecodeMicro) }
                }
            }
            TimeDirection {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = { viewModel.trimEndByFrames(-10) }) { Text("−10f", style = TimecodeMicro) }
                    OutlinedButton(onClick = { viewModel.trimEndByFrames(-1) }) { Text("−1f", style = TimecodeMicro) }
                    OutlinedButton(onClick = { viewModel.trimEndByFrames(1) }) { Text("+1f", style = TimecodeMicro) }
                    OutlinedButton(onClick = { viewModel.trimEndByFrames(10) }) { Text("+10f", style = TimecodeMicro) }
                }
            }
        }
    }
}
