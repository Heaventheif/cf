package app.clipforge.feature.editor.panels

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.clipforge.core.model.audio.AudioEffectSchema
import app.clipforge.core.ui.components.CfSectionCard
import app.clipforge.core.ui.components.StudioDropdown
import app.clipforge.core.ui.components.StudioSliderRow
import app.clipforge.feature.R
import app.clipforge.feature.editor.AudioEffectLabels
import app.clipforge.feature.editor.ClipUi
import app.clipforge.feature.editor.EditorViewModel
import app.clipforge.feature.editor.EffectUi
import app.clipforge.feature.editor.Hint
import app.clipforge.feature.editor.ThinSlider

/**
 * "Audio effects" section of the audio panel: the selected audio-bearing clip's audio effect
 * stack (same commands as the video Effects panel, its own schema). Video effects never appear
 * here, and audio effects never appear in the video panel — the two projections filter by
 * their own schema.
 */
@Composable
internal fun AudioEffectsSection(sel: ClipUi, viewModel: EditorViewModel) {
    CfSectionCard(title = stringResource(R.string.audio_effects)) {
        // A group chip narrows the add-effect dropdown so 40+ effects stay navigable.
        var group by remember(sel.id) { mutableStateOf<AudioEffectSchema.Group?>(null) }
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FilterChip(
                selected = group == null,
                onClick = { group = null },
                label = { Text(stringResource(R.string.effect_category_all)) },
            )
            for (g in AudioEffectSchema.Group.entries) {
                FilterChip(
                    selected = group == g,
                    onClick = { group = g },
                    label = { Text(audioGroupLabel(g)) },
                )
            }
        }
        val options = AudioEffectSchema.all
            .filter { group == null || it.group == group }
            .map { it.typeId to audioEffectLabel(it.typeId, it.displayName) }
        StudioDropdown(
            label = stringResource(R.string.audio_effects_add),
            options = options,
            selected = null,
            onSelect = { viewModel.addEffect(it) },
        )
        val applied = viewModel.selectedAudioEffects()
        if (applied.isEmpty()) {
            Hint(stringResource(R.string.audio_effects_none))
            return@CfSectionCard
        }
        applied.forEach { fx -> AudioEffectRow(fx, viewModel) }
    }
}

/** One applied effect: a pill that toggles it, a remove button and one slider per parameter. */
@Composable
private fun AudioEffectRow(fx: EffectUi, viewModel: EditorViewModel) {
    val label = audioEffectLabel(fx.typeId, fx.label)
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FilterChip(
                selected = fx.enabled,
                onClick = { viewModel.setEffectEnabled(fx.id, !fx.enabled) },
                label = {
                    Text(
                        if (fx.enabled) label else stringResource(R.string.effect_off, label),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
            )
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { viewModel.removeEffect(fx.id) }) {
                Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.remove_effect))
            }
        }
        fx.params.forEach { p ->
            var value by remember(fx.id, p.key, p.value) { mutableFloatStateOf(p.value.toFloat()) }
            val commit = {
                // ONE undoable command per gesture: the slider follows the finger locally and
                // the project (and the preview) update on release.
                viewModel.setEffectParameter(fx.id, p.key, value.toDouble())
            }
            StudioSliderRow(
                label = audioParamLabel(p.key, p.label),
                value = value,
                onValueChange = { value = it },
                onValueChangeFinished = commit,
                valueRange = p.min.toFloat()..p.max.toFloat(),
                defaultValue = audioParamDefault(fx.typeId, p.key),
                enabled = fx.enabled,
                formatValue = { formatAudioParamValue(p.key, it.toDouble()) },
            ) { v, onChange, onFinish ->
                ThinSlider(
                    value = v,
                    onValueChange = onChange,
                    onValueChangeFinished = onFinish,
                    valueRange = p.min.toFloat()..p.max.toFloat(),
                    enabled = fx.enabled,
                )
            }
        }
    }
}

/** Localized effect name; the schema's English display name is the fallback. */
@Composable
private fun audioEffectLabel(typeId: String, fallback: String): String =
    AudioEffectLabels.effectResOf(typeId)?.let { stringResource(it) } ?: fallback

/** Localized parameter label; the schema's English display name is the fallback. */
@Composable
private fun audioParamLabel(key: String, fallback: String): String =
    AudioEffectLabels.paramResOf(key)?.let { stringResource(it) } ?: fallback

/** Localized name of an audio effect group (the chips above the add-effect dropdown). */
@Composable
private fun audioGroupLabel(group: AudioEffectSchema.Group): String = when (group) {
    AudioEffectSchema.Group.EQ -> stringResource(R.string.audio_fx_group_eq)
    AudioEffectSchema.Group.FILTER -> stringResource(R.string.audio_fx_group_filter)
    AudioEffectSchema.Group.DYNAMICS -> stringResource(R.string.audio_fx_group_dynamics)
    AudioEffectSchema.Group.ENHANCE -> stringResource(R.string.audio_fx_group_enhance)
    AudioEffectSchema.Group.EFFECT -> stringResource(R.string.audio_fx_group_effect)
}

/** Schema default of one parameter (the value-pill reset target). */
private fun audioParamDefault(typeId: String, key: String): Float =
    AudioEffectSchema.specFor(typeId)?.params?.firstOrNull { it.key == key }?.default?.toFloat() ?: 0f

/** Units-aware value pill: percent, Hz / kHz, dB, ms or a plain number. */
private fun formatAudioParamValue(key: String, value: Double): String = when (key) {
    "intensity", "mix", "wet", "feedback", "amount", "sensitivity", "noise", "crackle", "size", "damp" ->
        "${(value * 100).toInt()}%"
    "freq", "sampleRateHz" -> if (value >= 1000.0) "%.1f kHz".format(value / 1000.0) else "${value.toInt()} Hz"
    "gainDb", "thresholdDb", "targetDb", "amountDb", "rangeDb", "lowGainDb", "midGainDb", "highGainDb",
    "lowMidGainDb", "highMidGainDb", "g1", "g2", "g3", "g4", "g5", "g6", "g7", "g8", "g9", "g10" ->
        "%+.1f dB".format(value)
    "delayMs", "attackMs", "releaseMs", "depthMs" -> "${value.toInt()} ms"
    "rateHz" -> "%.2f Hz".format(value)
    "bits" -> "${value.toInt()}"
    else -> "%.2f".format(value)
}
