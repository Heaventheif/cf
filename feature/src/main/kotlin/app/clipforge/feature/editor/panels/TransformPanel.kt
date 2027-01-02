package app.clipforge.feature.editor.panels

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.clipforge.core.model.project.Keyframe
import app.clipforge.core.ui.components.StudioSegmentedControl
import app.clipforge.core.ui.components.StudioSliderRow
import app.clipforge.feature.R
import app.clipforge.feature.editor.EditorViewModel
import app.clipforge.feature.editor.Hint
import app.clipforge.feature.editor.ThinSlider
import app.clipforge.core.model.rendering.TransientOverride
import app.clipforge.feature.editor.UiState

// Transform panel: position / scale / rotation / opacity of
// the selected clip with live preview and undoable commits.

private enum class TransformTab(val labelRes: Int) {
    ARRANGE(R.string.transform_arrange),
    STYLE(R.string.transform_style),
}

@Composable
internal fun TransformPanel(state: UiState, viewModel: EditorViewModel) {
    val sel = state.selectedClip
    if (sel == null ||
        !listOf("video", "image", "overlay", "text", "subtitle").contains(sel.kind)
    ) {
        Hint(stringResource(R.string.select_clip_on_timeline))
        return
    }
    var tab by remember(sel.id) { mutableStateOf(TransformTab.ARRANGE) }
    // RESET IS AN ACTION, NOT A TAB (Phase 3): "Reset" as a 3rd segmented tab wasted a
    // tab slot on a one-tap action — it is a compact header button now. The button is
    // composed AFTER the value locals below (Kotlin locals must be declared before use;
    // the old position referenced them from above their declarations and never compiled).

    // Start from the transform sampled at the playhead (keyframe-aware).
    val current = viewModel.sampledTransform()
        ?: app.clipforge.core.model.project.Transform()
    var positionX by remember(sel.id, current.positionX) { mutableFloatStateOf(current.positionX) }
    var positionY by remember(sel.id, current.positionY) { mutableFloatStateOf(current.positionY) }
    var scale by remember(sel.id, current.scale) { mutableFloatStateOf(current.scale) }
    var rotation by remember(sel.id, current.rotationDegrees) { mutableFloatStateOf(current.rotationDegrees) }
    var opacity by remember(sel.id, current.opacity) { mutableFloatStateOf(current.opacity) }
    var corner by remember(sel.id, current.cornerRadius) { mutableFloatStateOf(current.cornerRadius) }
    // re-seeds from the LIVE static fitMode so the segmented control always mirrors the project
    // state.
    val staticFit = viewModel.selectedTransform()?.fitMode
        ?: app.clipforge.core.model.project.Transform.FitMode.FIT
    var fitMode by remember(sel.id, staticFit) { mutableStateOf(staticFit) }
    // a clip with transform keyframes overrides every STATIC slider commit at the playhead — the
    // panel warns and the release path upserts keyframes instead (commitTransformWithKeyframes).
    val hasTransformKeyframes = viewModel.selectedClipKeyframes().any {
        it.property != Keyframe.KeyframeProperty.EFFECT_INTENSITY &&
            it.property != Keyframe.KeyframeProperty.VOLUME
    }

    // Built on the sampled transform so the fields this panel does not show (crop, flip)
    // survive a slider drag: a fresh Transform reset them to their defaults mid-gesture.
    fun live() = current.copy(
        positionX = positionX, positionY = positionY, scale = scale,
        rotationDegrees = rotation, opacity = opacity, fitMode = fitMode,
        cornerRadius = corner,
    )

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
    ) {
        StudioSegmentedControl(
            options = TransformTab.entries.map { it to stringResource(it.labelRes) },
            selected = tab,
            onSelect = { tab = it },
            modifier = Modifier.weight(1f),
        )
        androidx.compose.material3.TextButton(
            onClick = {
                viewModel.cancelTransient()
                positionX = 0.5f; positionY = 0.5f; scale = 1f; rotation = 0f
                opacity = 1f
                fitMode = app.clipforge.core.model.project.Transform.FitMode.FIT; corner = 0f
                // M28: reset also clears transform keyframes (otherwise the curve overrides it).
                viewModel.resetSelectedTransform(live())
            },
        ) { Text(stringResource(R.string.reset_transform)) }
    }

    // live-drag pattern: while the finger is down the PREVIEW renders the slider's live values
    // (updateTransient pushes to the preview ONLY); on release the whole gesture commits as
    // exactly ONE SetTransformCommand.
    fun livePreview() = viewModel.updateTransient(TransientOverride(sel.id, transform = live()))

    fun commit() = viewModel.commitTransformWithKeyframes(live())

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (hasTransformKeyframes) {
            KeyframeWarningPill()
        }
        when (tab) {
            TransformTab.ARRANGE -> {
                val pinned = sel.id == state.canvasClipId
                if (!pinned) {
                    Hint(stringResource(R.string.transform_drag_hint))
                    StudioSliderRow(
                        label = stringResource(R.string.position_x_short),
                        value = positionX,
                        onValueChange = { positionX = it; livePreview() },
                        onValueChangeFinished = { commit() },
                        valueRange = 0f..1f,
                        defaultValue = 0.5f,
                        formatValue = { "${(it * 100).toInt()}%" },
                    ) { v, onChange, onFinish ->
                        ThinSlider(value = v, onValueChange = onChange, onValueChangeFinished = onFinish, valueRange = 0f..1f)
                    }
                    StudioSliderRow(
                        label = stringResource(R.string.position_y_short),
                        value = positionY,
                        onValueChange = { positionY = it; livePreview() },
                        onValueChangeFinished = { commit() },
                        valueRange = 0f..1f,
                        defaultValue = 0.5f,
                        formatValue = { "${(it * 100).toInt()}%" },
                    ) { v, onChange, onFinish ->
                        ThinSlider(value = v, onValueChange = onChange, onValueChangeFinished = onFinish, valueRange = 0f..1f)
                    }
                }
                StudioSliderRow(
                    label = stringResource(R.string.scale),
                    value = scale,
                    onValueChange = { scale = it; livePreview() },
                    onValueChangeFinished = { commit() },
                    valueRange = 0.1f..3f,
                    defaultValue = 1f,
                    formatValue = { "%.2f×".format(it) },
                ) { v, onChange, onFinish ->
                    ThinSlider(value = v, onValueChange = onChange, onValueChangeFinished = onFinish, valueRange = 0.1f..3f)
                }
                if (sel.id != state.canvasClipId) {
                    StudioSliderRow(
                        label = stringResource(R.string.rotation),
                        value = rotation,
                        onValueChange = { rotation = it; livePreview() },
                        onValueChangeFinished = { commit() },
                        valueRange = -180f..180f,
                        defaultValue = 0f,
                        centerValue = 0f,
                        formatValue = { "${it.toInt()}°" },
                    ) { v, onChange, onFinish ->
                        ThinSlider(value = v, onValueChange = onChange, onValueChangeFinished = onFinish, valueRange = -180f..180f)
                    }
                }
                Text(stringResource(R.string.fit_mode), style = MaterialTheme.typography.labelMedium)
                StudioSegmentedControl(
                    options = listOf(
                        app.clipforge.core.model.project.Transform.FitMode.FIT to stringResource(R.string.fit),
                        app.clipforge.core.model.project.Transform.FitMode.FILL to stringResource(R.string.fill),
                        app.clipforge.core.model.project.Transform.FitMode.CROP to stringResource(R.string.crop),
                    ),
                    selected = fitMode,
                    onSelect = { mode ->
                        fitMode = mode
                        if (hasTransformKeyframes) {
                            // Keyframed clip: position/scale/rotation are KEYFRAMED — the
                            // playhead-sampled values in the local fields must never be baked
                            // into the static transform. Change the BASE transform's fitMode
                            // only; the keyframes (sampled live at the playhead) keep driving
                            // everything else.
                            viewModel.setTransform(
                                (viewModel.selectedTransform()
                                    ?: app.clipforge.core.model.project.Transform())
                                    .copy(fitMode = mode),
                            )
                        } else {
                            viewModel.setTransform(
                                (viewModel.selectedTransform() ?: app.clipforge.core.model.project.Transform()).copy(
                                    positionX = positionX, positionY = positionY, scale = scale,
                                    rotationDegrees = rotation, opacity = opacity, fitMode = mode,
                                    cornerRadius = corner,
                                ),
                            )
                        }
                    },
                )
            }
            TransformTab.STYLE -> {
                StudioSliderRow(
                    label = stringResource(R.string.opacity),
                    value = opacity,
                    onValueChange = { opacity = it; livePreview() },
                    onValueChangeFinished = { commit() },
                    valueRange = 0f..1f,
                    defaultValue = 1f,
                    formatValue = { "${(it * 100).toInt()}%" },
                ) { v, onChange, onFinish ->
                    ThinSlider(value = v, onValueChange = onChange, onValueChangeFinished = onFinish, valueRange = 0f..1f)
                }
                StudioSliderRow(
                    label = stringResource(R.string.corner_radius_short),
                    value = corner,
                    onValueChange = { corner = it; livePreview() },
                    onValueChangeFinished = { commit() },
                    valueRange = 0f..0.5f,
                    defaultValue = 0f,
                    formatValue = { "${(it * 100).toInt()}%" },
                ) { v, onChange, onFinish ->
                    ThinSlider(value = v, onValueChange = onChange, onValueChangeFinished = onFinish, valueRange = 0f..0.5f)
                }
                // Clip state ("Clip state" toggle): enabled toggle.
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        stringResource(R.string.clip_state),
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.weight(1f),
                    )
                    Switch(
                        checked = sel.enabled,
                        onCheckedChange = { viewModel.toggleSelectedClipEnabled(it) },
                    )
                }
            }
        }
    }
}

/** Compact "keyframed at playhead" warning pill (replaces the Hint wall). */
@Composable
internal fun KeyframeWarningPill() {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .background(
                MaterialTheme.colorScheme.surfaceContainerHighest,
                RoundedCornerShape(6.dp),
            )
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Text(
            stringResource(R.string.transform_keyframed_short),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
