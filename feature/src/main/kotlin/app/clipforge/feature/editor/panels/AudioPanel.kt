package app.clipforge.feature.editor.panels

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.Icon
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
import app.clipforge.core.ui.components.StudioDropdown
import app.clipforge.core.ui.components.StudioSliderRow
import app.clipforge.feature.R
import app.clipforge.feature.editor.EditorViewModel
import app.clipforge.feature.editor.Hint
import app.clipforge.feature.editor.ThinSlider
import app.clipforge.core.model.rendering.TransientOverride
import app.clipforge.core.model.audio.AutoDuck
import app.clipforge.feature.editor.UiState

/**
 * Audio panel: volume / audio effects / fades / auto-duck for the selected audio-bearing clip.
 */
@Composable
internal fun AudioPanel(
    state: UiState,
    viewModel: EditorViewModel,
    onPickVideoForAudio: () -> Unit,
    onPickAudio: () -> Unit,
) {
    val sel = state.selectedClip
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = onPickAudio, enabled = !state.importing, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Default.MusicNote, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(if (state.importing) stringResource(R.string.importing) else stringResource(R.string.add_music_from_device))
        }
        OutlinedButton(onClick = onPickVideoForAudio, enabled = !state.importing, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.extract_audio_from_video))
        }
        if (sel == null || (sel.kind != "video" && sel.kind != "audio")) {
            Hint(stringResource(R.string.select_clip_for_volume))
            return@Column
        }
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
        // Audio effects ride the clip's own audio (a video clip's sound or a music clip alike).
        AudioEffectsSection(sel, viewModel)
        // Clip-level mute toggle (redesign AudioClip.muted finally has UI).
        if (sel.kind == "audio") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.clip_muted),
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    // P4.18: the CLIP's own mute flag (AudioMixdown/AutoDuck honor it; the
                    // track-level toggle is the Tracks panel's job).
                    checked = sel.clipMuted,
                    onCheckedChange = { viewModel.setAudioClipMuted(it) },
                )
            }
            var fadeIn by remember(sel.id, sel.fadeInUs) { mutableFloatStateOf(sel.fadeInUs / 1_000_000f) }
            var fadeOut by remember(sel.id, sel.fadeOutUs) { mutableFloatStateOf(sel.fadeOutUs / 1_000_000f) }
            StudioSliderRow(
                label = stringResource(R.string.fade_in),
                value = fadeIn,
                onValueChange = { fadeIn = it },
                onValueChangeFinished = {
                    viewModel.setFades((fadeIn * 1_000_000).toLong(), (fadeOut * 1_000_000).toLong())
                },
                valueRange = 0f..5f,
                defaultValue = 0f,
                formatValue = { "%.1f s".format(it) },
            ) { v, onChange, onFinish ->
                ThinSlider(value = v, onValueChange = onChange, onValueChangeFinished = onFinish, valueRange = 0f..5f)
            }
            // Fade curve: linear (default), equal power, exponential, logarithmic - one undoable set.
            val shape = app.clipforge.core.model.audio.FadeShape.decode(sel.fadeShape)
            StudioDropdown(
                label = stringResource(R.string.fade_curve),
                options = app.clipforge.core.model.audio.FadeShape.entries.map { it to fadeShapeLabel(it) },
                selected = shape,
                onSelect = { viewModel.setFadeShape(if (it == app.clipforge.core.model.audio.FadeShape.LINEAR) null else it) },
            )
            StudioSliderRow(
                label = stringResource(R.string.fade_out),
                value = fadeOut,
                onValueChange = { fadeOut = it },
                onValueChangeFinished = {
                    viewModel.setFades((fadeIn * 1_000_000).toLong(), (fadeOut * 1_000_000).toLong())
                },
                valueRange = 0f..5f,
                defaultValue = 0f,
                formatValue = { "%.1f s".format(it) },
            ) { v, onChange, onFinish ->
                ThinSlider(value = v, onValueChange = onChange, onValueChangeFinished = onFinish, valueRange = 0f..5f)
            }
            // Auto-duck (3.7a): one tap generates the VOLUME-keyframe envelope; undo removes it again
            // (single command). The level indicator shows WHAT it does instead of a prose wall.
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
private fun fadeShapeLabel(shape: app.clipforge.core.model.audio.FadeShape): String = when (shape) {
    app.clipforge.core.model.audio.FadeShape.LINEAR -> stringResource(R.string.fade_shape_linear)
    app.clipforge.core.model.audio.FadeShape.EQUAL_POWER -> stringResource(R.string.fade_shape_equal_power)
    app.clipforge.core.model.audio.FadeShape.EXPONENTIAL -> stringResource(R.string.fade_shape_exponential)
    app.clipforge.core.model.audio.FadeShape.LOGARITHMIC -> stringResource(R.string.fade_shape_logarithmic)
}
