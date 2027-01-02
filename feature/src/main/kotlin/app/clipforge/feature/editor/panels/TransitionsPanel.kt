package app.clipforge.feature.editor.panels

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.clipforge.core.model.rendering.TransientOverride
import app.clipforge.core.ui.components.StudioDropdown
import app.clipforge.core.ui.components.StudioSegmentedControl
import app.clipforge.core.ui.components.StudioSliderRow
import app.clipforge.feature.R
import app.clipforge.feature.editor.EditorViewModel
import app.clipforge.feature.editor.TransitionLabels
import app.clipforge.feature.editor.Hint
import app.clipforge.feature.editor.ThinSlider
import app.clipforge.feature.editor.UiState

/** Transitions panel. */
@Composable
internal fun TransitionsPanel(state: UiState, viewModel: EditorViewModel) {
    val sel = state.selectedClip
    if (sel == null) {
        Hint(stringResource(R.string.select_clip_first))
        return
    }
    // M27: audio/text/subtitle clips have no picture transition — show a hint instead of a
    // chip that silently does nothing but still pushes an undo entry.
    if (sel.kind !in listOf("video", "image", "overlay")) {
        Hint(stringResource(R.string.transition_needs_visual_clip))
        return
    }
    // Open on the in edge ONLY when it alone carries a transition (so the chips reflect it);
    // every other case defaults to the out edge — setTransition's own default.
    var isIncoming by remember(sel.id) {
        mutableStateOf(sel.hasTransitionIn && !sel.hasTransitionOut)
    }
    // The list follows the one catalog definition; labels are localized by TransitionLabels.
    val transitions = app.clipforge.core.model.transition.TransitionCatalog.all.map { spec ->
        spec.typeId to (TransitionLabels.labelResOf(spec.typeId)?.let { stringResource(it) } ?: spec.displayName)
    }
    val current = viewModel.selectedTransitionOnEdge(isIncoming)

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // Incoming | Outgoing edge selector. Keys follow the ViewModel's convention:
        // isIncoming=true → transitionInId, false → transitionOutId.
        StudioSegmentedControl(
            options = listOf(
                true to stringResource(R.string.transition_incoming),
                false to stringResource(R.string.transition_outgoing),
            ),
            selected = isIncoming,
            onSelect = { isIncoming = it },
        )

        // Transition chips reflecting the LIVE state of the selected edge.
        StudioDropdown(
            label = stringResource(R.string.transition),
            options = transitions,
            selected = current?.typeId,
            onSelect = { viewModel.setTransition(it, isIncoming = isIncoming) },
        )
        if (current != null) {
            androidx.compose.material3.TextButton(onClick = {
                viewModel.setTransition(null, isIncoming = isIncoming)
            }) { Text(stringResource(R.string.remove_transition)) }

            // Duration editing: one undoable command per release.
            var duration by remember(current.id, current.durationUs) {
                mutableStateOf(current.durationUs / 1_000_000f)
            }
            StudioSliderRow(
                label = stringResource(R.string.transition_duration_short),
                value = duration,
                onValueChange = {
                    // NO-BLIND-CONTROLS: the live duration streams to the preview
                    // (TransientOverride.transitionDurationUs) while dragged — the dissolve/
                    // wipe window follows the finger; release lands ONE SetTransitionDuration.
                    duration = it
                    viewModel.beginTransient(sel.id)
                    viewModel.updateTransient(
                        app.clipforge.core.model.rendering.TransientOverride(
                            clipId = sel.id,
                            transitionDurationUs = (duration * 1_000_000f).toLong(),
                            transitionIsIncoming = isIncoming,
                        ),
                    )
                },
                onValueChangeFinished = { viewModel.commitTransient() },
                valueRange = 0.1f..2f,
                defaultValue = 0.5f,
                formatValue = { "%.2f s".format(it) },
            ) { v, onChange, onFinish ->
                ThinSlider(
                    value = v,
                    onValueChange = onChange,
                    onValueChangeFinished = onFinish,
                    valueRange = 0.1f..2f,
                )
            }
        }
    }
}
