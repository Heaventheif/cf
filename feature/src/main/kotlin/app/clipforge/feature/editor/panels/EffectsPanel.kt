package app.clipforge.feature.editor.panels

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.LibraryAdd
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.clipforge.core.model.effects.EffectMath
import app.clipforge.core.model.feature.EffectParameterSchema
import app.clipforge.core.model.rendering.TransientOverride
import app.clipforge.core.ui.components.StudioDropdown
import app.clipforge.core.ui.components.StudioSliderRow
import app.clipforge.feature.R
import app.clipforge.feature.editor.EditorViewModel
import app.clipforge.feature.editor.EffectLabels
import app.clipforge.feature.editor.EffectParamLabels
import app.clipforge.feature.editor.Hint
import app.clipforge.feature.editor.ThinSlider
import app.clipforge.feature.editor.formatTimeUs
import app.clipforge.feature.editor.UiState
import app.clipforge.feature.editor.ClipUi

/** Localized label for an effect id (plan ids come from the schema). */
@Composable
private fun effectLabelOf(typeId: String): String {
    val res = EffectLabels.labelResOf(typeId)
    return if (res != null) stringResource(res)
    else EffectParameterSchema.specFor(typeId)?.displayName ?: typeId
}

/** Effects panel. */
@Composable
internal fun EffectsPanel(state: UiState, viewModel: EditorViewModel) {
    val sel = state.selectedClip
    if (sel == null) {
        Hint(stringResource(R.string.select_clip_first))
        return
    }

    // Cinematic filter presets: EffectMath.filterPresets
    val activePresetId = viewModel.activeFilterPresetId()
    StudioDropdown(
        label = stringResource(R.string.filter_presets),
        options = EffectMath.filterPresets.map { it to filterPresetLabel(it.id) },
        selected = EffectMath.filterPresets.firstOrNull { it.id == activePresetId },
        onSelect = { viewModel.applyFilterPreset(it) },
    )

    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

    // Add effect: derived from the schema. The catalog is grouped; a chip row narrows the
    // dropdown to one group so 50+ effects stay navigable.
    var group by remember(sel.id) { mutableStateOf<EffectParameterSchema.Category?>(null) }
    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(
            selected = group == null,
            onClick = { group = null },
            label = { Text(stringResource(R.string.effect_category_all)) },
        )
        for (category in EffectParameterSchema.Category.entries) {
            FilterChip(
                selected = group == category,
                onClick = { group = category },
                label = { Text(effectCategoryLabel(category)) },
            )
        }
    }
    val effects = EffectParameterSchema.all
        .filter { group == null || it.category == group }
        .map { it.typeId }
    StudioDropdown(
        label = stringResource(R.string.add_effect),
        options = effects.map { it to effectLabelOf(it) },
        selected = null,
        onSelect = { viewModel.addEffect(it) },
    )

    // Applied stack: compact pills; ONE effect expanded at a time
    val applied = viewModel.selectedClipEffects()
    if (applied.isEmpty()) {
        Hint(stringResource(R.string.no_effects_yet))
        return
    }
    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
    var expandedId by remember(sel.id) { mutableStateOf(applied.firstOrNull()?.id) }
    // AUTO-EXPAND (Phase 3): a newly added effect opens immediately. The old code kept the
    // FIRST effect expanded, so the pill the user just tapped gave no sign of where it went.
    var lastAppliedIds by remember(sel.id) { mutableStateOf(applied.map { it.id }.toSet()) }
    val currentIds = applied.map { it.id }.toSet()
    LaunchedEffect(sel.id, currentIds) {
        val fresh = currentIds - lastAppliedIds
        fresh.lastOrNull()?.let { expandedId = it }
        lastAppliedIds = currentIds
    }
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        applied.forEach { fx ->
            // Keyframe diamond on pills that animate — the studio keyframe glyph.
            val hasKeyframes = viewModel.effectKeyframes(fx.id).isNotEmpty()
            FilterChip(
                selected = fx.enabled,
                onClick = {
                    if (expandedId == fx.id) {
                        // Tap the ALREADY expanded pill → toggle enabled.
                        viewModel.setEffectEnabled(fx.id, !fx.enabled)
                    } else {
                        expandedId = fx.id
                    }
                },
                label = {
                    Text(
                        buildString {
                            append(if (fx.enabled) fx.label
                            else stringResource(R.string.effect_off, fx.label))
                            if (hasKeyframes) append(" ◆")
                        },
                        maxLines = 1,
                    )
                },
            )
        }
    }
    val fx = applied.firstOrNull { it.id == expandedId }
    if (fx != null) {
        // Reorder / remove only for the expanded effect.
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                fx.label,
                style = MaterialTheme.typography.labelMedium,
                color = if (fx.enabled) MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            val index = applied.indexOfFirst { it.id == fx.id }
            IconButton(
                onClick = { viewModel.moveEffect(fx.id, up = true) },
                enabled = index > 0,
            ) { Icon(Icons.Default.KeyboardArrowUp, contentDescription = stringResource(R.string.move_effect_up)) }
            IconButton(
                onClick = { viewModel.moveEffect(fx.id, up = false) },
                enabled = index < applied.size - 1,
            ) { Icon(Icons.Default.KeyboardArrowDown, contentDescription = stringResource(R.string.move_effect_down)) }
            IconButton(onClick = { viewModel.duplicateEffect(fx.id) }) {
                Icon(Icons.Outlined.LibraryAdd, contentDescription = stringResource(R.string.duplicate_effect))
            }
            IconButton(
                onClick = { viewModel.copyEffectSettings(fx.id) },
            ) { Icon(Icons.Outlined.ContentCopy, contentDescription = stringResource(R.string.copy_effect_settings)) }
            IconButton(
                onClick = { viewModel.pasteEffectSettings(fx.id) },
                enabled = viewModel.canPasteEffectSettings(fx.id),
            ) { Icon(Icons.Outlined.ContentPaste, contentDescription = stringResource(R.string.paste_effect_settings)) }
            IconButton(onClick = { viewModel.removeEffect(fx.id); expandedId = null }) {
                Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.remove_effect))
            }
        }
        fx.params.forEach { p ->
            var value by remember(fx.id, p.key, p.value) {
                mutableFloatStateOf(p.value.toFloat())
            }
            val paramLabel = EffectParamLabels.paramResOf(p.key)?.let { stringResource(it) } ?: p.label
            StudioSliderRow(
                label = paramLabel,
                value = value,
                // The preview follows the finger (override only); release commits ONE
                // SetEffectParameterCommand.
                onValueChange = {
                    value = it
                    viewModel.updateTransient(
                        TransientOverride(sel.id, effectParams = mapOf(p.key to it), effectId = fx.id),
                    )
                },
                onValueChangeFinished = { viewModel.commitTransient() },
                valueRange = p.min.toFloat()..p.max.toFloat(),
                defaultValue = schemaDefaultFor(fx.typeId, p.key),
                enabled = fx.enabled,
                formatValue = { formatParamValue(p.key, it.toDouble()) },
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
        // Intensity keyframes: animate this effect over time.
        if (fx.enabled) {
            val intensitySpec = EffectParameterSchema.specFor(fx.typeId)
                ?.params?.firstOrNull { it.key == "intensity" }
            if (intensitySpec != null) {
                EffectKeyframesSection(
                    fx.id, viewModel, sel,
                    valueMin = intensitySpec.min.toFloat(),
                    valueMax = intensitySpec.max.toFloat(),
                )
            }
        }
    }
}

/** Localized preset label (EffectMath names are English-only data). */
@Composable
private fun filterPresetLabel(id: String): String = when (id) {
    "filter.neutral" -> stringResource(R.string.filter_neutral)
    "filter.vivid" -> stringResource(R.string.filter_vivid)
    "filter.warm" -> stringResource(R.string.filter_warm)
    "filter.cold" -> stringResource(R.string.filter_cold)
    "filter.noir" -> stringResource(R.string.filter_noir)
    "filter.fade" -> stringResource(R.string.filter_fade)
    "filter.dramatic" -> stringResource(R.string.filter_dramatic)
    "filter.pastel" -> stringResource(R.string.filter_pastel)
    "filter.mono" -> stringResource(R.string.filter_mono)
    "filter.lomo" -> stringResource(R.string.filter_lomo)
    "filter.tealorange" -> stringResource(R.string.filter_tealorange)
    "filter.cinematic" -> stringResource(R.string.filter_cinematic)
    "filter.vintage" -> stringResource(R.string.filter_vintage)
    "filter.golden" -> stringResource(R.string.filter_golden)
    "filter.arctic" -> stringResource(R.string.filter_arctic)
    else -> id.removePrefix("filter.")
}

/** Localized name of an effect group (the chips above the add-effect dropdown). */
@Composable
private fun effectCategoryLabel(category: EffectParameterSchema.Category): String = when (category) {
    EffectParameterSchema.Category.ADJUST -> stringResource(R.string.effect_category_adjust)
    EffectParameterSchema.Category.COLOR -> stringResource(R.string.effect_category_color)
    EffectParameterSchema.Category.STYLIZE -> stringResource(R.string.effect_category_stylize)
    EffectParameterSchema.Category.DISTORT -> stringResource(R.string.effect_category_distort)
    EffectParameterSchema.Category.LIGHT -> stringResource(R.string.effect_category_light)
    EffectParameterSchema.Category.BLUR -> stringResource(R.string.effect_category_blur)
    EffectParameterSchema.Category.RETRO -> stringResource(R.string.effect_category_retro)
    EffectParameterSchema.Category.LOOK -> stringResource(R.string.effect_category_look)
}

/** Schema-sourced default for a parameter pill reset (the old hardcoded 0f reset every
 *  parameter to ZERO regardless of its schema default — e.g. a default-0.5 vignette). */
private fun schemaDefaultFor(typeId: String, key: String): Float =
    (EffectParameterSchema.specFor(typeId)?.params?.firstOrNull { it.key == key }?.default ?: 0.0)
        .toFloat()

/** Intensity keyframes of ONE effect on the selected clip: add / edit / delete. */
@Composable
private fun EffectKeyframesSection(
    effectId: String,
    viewModel: EditorViewModel,
    sel: ClipUi,
    /** Schema-derived intensity bounds (no more hardcoded -1..1). */
    valueMin: Float,
    valueMax: Float,
) {
    val keyframes = viewModel.effectKeyframes(effectId)
    Text(stringResource(R.string.effect_keyframes), style = MaterialTheme.typography.labelMedium)
    androidx.compose.material3.AssistChip(
        onClick = { viewModel.addEffectKeyframeAtPlayhead(effectId) },
        label = { Text(stringResource(R.string.add_keyframe_at_playhead)) },
    )
    if (keyframes.isEmpty()) {
        Hint(stringResource(R.string.effect_keyframes_hint))
        return
    }
    keyframes.forEach { kf ->
        var value by remember(kf) { mutableFloatStateOf(kf.value.toFloat()) }
        var timeS by remember(kf) { mutableFloatStateOf(kf.timeUs / 1_000_000f) }
        // NO-BLIND KEYFRAMES (Phase 3): the drag SCRUBS the playhead to the keyframe's own
        // frame (fast seeks) and streams the candidate intensity through the transient
        // channel — the release lands ONE real updateEffectKeyframe command.
        var scrubbing by remember(kf) { mutableStateOf(false) }
        fun beginKfScrub() {
            if (!scrubbing) {
                scrubbing = true
                viewModel.scrubbing(true)
                viewModel.seekTo(sel.timelineStartUs + kf.timeUs)
            }
        }
        fun endKfScrub() {
            if (scrubbing) {
                scrubbing = false
                viewModel.scrubbing(false)
            }
        }
        val maxTimeS = (sel.durationUs / 1_000_000f).coerceAtLeast(0.1f)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(horizontal = 10.dp, vertical = 4.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.keyframe_value, "%.2f".format(value)) +
                        " @ ${formatTimeUs(kf.timeUs)}",
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { viewModel.removeEffectKeyframe(effectId, kf.timeUs) }) {
                    Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.remove_keyframe))
                }
            }
            ThinSlider(
                value = value.coerceIn(valueMin, valueMax),
                onValueChange = {
                    value = it
                    beginKfScrub()
                    // Live candidate intensity on the keyframe's own frame (no command yet).
                    viewModel.updateTransient(
                        TransientOverride(
                            sel.id, effectParams = mapOf("intensity" to it), effectId = effectId,
                        ),
                    )
                },
                onValueChangeFinished = {
                    endKfScrub()
                    // The real commit is the keyframe update — the transient stream is
                    // dropped (never committed: buildCommand would land a base-effect
                    // parameter instead of the keyframe).
                    viewModel.cancelTransient()
                    viewModel.updateEffectKeyframe(
                        effectId, kf.timeUs,
                        kf.copy(value = value.toDouble().coerceIn(valueMin.toDouble(), valueMax.toDouble())),
                    )
                },
                valueRange = valueMin..valueMax,
            )
            ThinSlider(
                value = timeS.coerceIn(0f, maxTimeS),
                onValueChange = {
                    timeS = it
                    beginKfScrub()
                    // Scrub along with the candidate time — the frame under the finger
                    // follows the keyframe's would-be new position.
                    viewModel.seekTo((sel.timelineStartUs + timeS * 1_000_000f).toLong())
                },
                onValueChangeFinished = {
                    endKfScrub()
                    val newTime = (timeS * 1_000_000f).toLong().coerceIn(0L, sel.durationUs)
                    viewModel.updateEffectKeyframe(
                        effectId, kf.timeUs, kf.copy(timeUs = newTime),
                    )
                },
                valueRange = 0f..maxTimeS,
            )
        }
    }
}

private fun formatParamValue(key: String, value: Double): String = when (key) {
    "intensity" -> "${(value * 100).toInt()}%"
    else -> "%.2f".format(value)
}
