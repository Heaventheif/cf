package app.clipforge.feature.editor.panels

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.clipforge.core.model.audio.FadeShape
import app.clipforge.core.model.rendering.TransientOverride
import app.clipforge.core.ui.components.StudioCollapsibleSection
import app.clipforge.core.ui.components.StudioDropdown
import app.clipforge.core.ui.components.StudioSliderRow
import app.clipforge.feature.R
import app.clipforge.feature.editor.EditorViewModel
import app.clipforge.feature.editor.Hint
import app.clipforge.feature.editor.ThinSlider
import app.clipforge.feature.editor.UiState

/**
 * Audio panel of the selected audio-bearing clip: volume first, then the two rarer groups
 * (fades, audio effects) folded away until they are used or opened. Adding music lives in the
 * editor's single add button, not here.
 */
@Composable
internal fun AudioPanel(state: UiState, viewModel: EditorViewModel) {
    val sel = state.selectedClip
    if (sel == null || (sel.kind != "video" && sel.kind != "audio")) {
        Hint(stringResource(R.string.select_clip_for_volume))
        return
    }
    val isMusic = sel.kind == "audio"
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        var volume by remember(sel.id, sel.volume) { mutableFloatStateOf(sel.volume.toFloat()) }
        StudioSliderRow(
            label = stringResource(R.string.volume),
            value = volume,
            // Live gain in the preview mixer; ONE SetVolumeCommand on release.
            onValueChange = {
                volume = it
                viewModel.updateTransient(TransientOverride(sel.id, volume = it))
            },
            onValueChangeFinished = { viewModel.commitTransient() },
            valueRange = 0f..2f,
            defaultValue = 1f,
            formatValue = { "${(it * 100).toInt()}%" },
        ) { v, onChange, onFinish ->
            ThinSlider(value = v, onValueChange = onChange, onValueChangeFinished = onFinish, valueRange = 0f..2f)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(0f to stringResource(R.string.mute), 0.5f to "50%", 1f to "100%", 1.5f to "150%").forEach { (v, label) ->
                androidx.compose.material3.FilterChip(
                    selected = kotlin.math.abs(volume - v) < 0.01f,
                    onClick = { volume = v; viewModel.setVolume(v.toDouble()) },
                    label = { Text(label) },
                )
            }
        }
        if (isMusic) {
            // The CLIP's own mute flag (AudioMixdown / AutoDuck honor it; the track-level toggle
            // is the Tracks panel's job).
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.clip_muted),
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    checked = sel.clipMuted,
                    onCheckedChange = { viewModel.setAudioClipMuted(it) },
                )
            }
            FadesSection(sel, viewModel)
        }

        // Audio effects ride the clip's own audio (a video clip's sound or a music clip alike).
        StudioCollapsibleSection(
            title = stringResource(R.string.audio_effects),
            initiallyExpanded = viewModel.selectedAudioEffects().isNotEmpty(),
            active = viewModel.selectedAudioEffects().isNotEmpty(),
        ) {
            AudioEffectsSection(sel, viewModel)
        }

        if (isMusic) {
            // Auto-duck: one tap generates the VOLUME-keyframe envelope; undo removes it again.
            OutlinedButton(
                onClick = { viewModel.autoDuckSelectedMusic() },
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.auto_duck_music)) }
            DuckingLevelIndicator()
        } else {
            OutlinedButton(
                onClick = { viewModel.detachAudio() },
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.detach_audio_from_video)) }
        }
    }
}

/** Fade in / curve / fade out of a music clip; open by default once a fade is set. */
@Composable
private fun FadesSection(sel: app.clipforge.feature.editor.ClipUi, viewModel: EditorViewModel) {
    var fadeIn by remember(sel.id, sel.fadeInUs) { mutableFloatStateOf(sel.fadeInUs / 1_000_000f) }
    var fadeOut by remember(sel.id, sel.fadeOutUs) { mutableFloatStateOf(sel.fadeOutUs / 1_000_000f) }
    fun commitFades() {
        viewModel.setFades((fadeIn * 1_000_000).toLong(), (fadeOut * 1_000_000).toLong())
    }
    StudioCollapsibleSection(
        title = stringResource(R.string.fades),
        initiallyExpanded = sel.fadeInUs > 0L || sel.fadeOutUs > 0L,
        active = sel.fadeInUs > 0L || sel.fadeOutUs > 0L,
    ) {
        StudioSliderRow(
            label = stringResource(R.string.fade_in),
            value = fadeIn,
            onValueChange = { fadeIn = it },
            onValueChangeFinished = { commitFades() },
            valueRange = 0f..5f,
            defaultValue = 0f,
            formatValue = { "%.1f s".format(it) },
        ) { v, onChange, onFinish ->
            ThinSlider(value = v, onValueChange = onChange, onValueChangeFinished = onFinish, valueRange = 0f..5f)
        }
        // Fade curve: linear (default), equal power, exponential, logarithmic - one undoable set.
        val shape = FadeShape.decode(sel.fadeShape)
        StudioDropdown(
            label = stringResource(R.string.fade_curve),
            options = FadeShape.entries.map { it to fadeShapeLabel(it) },
            selected = shape,
            onSelect = { viewModel.setFadeShape(if (it == FadeShape.LINEAR) null else it) },
        )
        StudioSliderRow(
            label = stringResource(R.string.fade_out),
            value = fadeOut,
            onValueChange = { fadeOut = it },
            onValueChangeFinished = { commitFades() },
            valueRange = 0f..5f,
            defaultValue = 0f,
            formatValue = { "%.1f s".format(it) },
        ) { v, onChange, onFinish ->
            ThinSlider(value = v, onValueChange = onChange, onValueChangeFinished = onFinish, valueRange = 0f..5f)
        }
    }
}

/** Visualizes the auto-duck envelope: full, dip, full. */
@Composable
private fun DuckingLevelIndicator() {
    Column {
        Row(
            Modifier
                .fillMaxWidth()
                .height(18.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        ) {
            // Full → dip (−12 dB ≈ 0.25) → full.
            Spacer(Modifier.weight(2f).height(18.dp).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.8f)))
            Spacer(Modifier.weight(1f).height(6.dp).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)))
            Spacer(Modifier.weight(2f).height(18.dp).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.8f)))
        }
        Text(
            stringResource(R.string.auto_duck_note),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Localized fade-curve name. */
@Composable
private fun fadeShapeLabel(shape: FadeShape): String = when (shape) {
    FadeShape.LINEAR -> stringResource(R.string.fade_shape_linear)
    FadeShape.EQUAL_POWER -> stringResource(R.string.fade_shape_equal_power)
    FadeShape.EXPONENTIAL -> stringResource(R.string.fade_shape_exponential)
    FadeShape.LOGARITHMIC -> stringResource(R.string.fade_shape_logarithmic)
}
