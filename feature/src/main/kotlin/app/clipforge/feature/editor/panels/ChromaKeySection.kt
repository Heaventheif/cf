package app.clipforge.feature.editor.panels

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.clipforge.core.model.rendering.ChromaKey
import app.clipforge.core.model.rendering.KeyerView
import app.clipforge.core.model.rendering.TransientOverride
import app.clipforge.core.ui.components.CfInlineNotice
import app.clipforge.core.ui.components.CfNoticeKind
import app.clipforge.core.ui.components.CfTonalButton
import app.clipforge.core.ui.components.StudioDropdown
import app.clipforge.core.ui.components.StudioSliderRow
import app.clipforge.feature.R
import app.clipforge.feature.editor.EditorViewModel
import app.clipforge.feature.editor.PanelSectionTitle
import app.clipforge.feature.editor.ThinSlider

/**
 * Chroma key controls of the Layers panel: the key colour (presets, the eyedropper and the
 * automatic screen estimate) plus the live sliders of the clip's keyer — version 2 (strength,
 * shadow tolerance, clip black / white, choke, feather, despill and the diagnostic views) or
 * version 1 for projects keyed before it, which keep their look until the user switches. Same
 * live-drag contract as the mask sliders (TransientOverride.chromaKey -> one command on release).
 */
@Composable
internal fun ChromaKeySection(clipId: String, viewModel: EditorViewModel) {
    val chroma = viewModel.selectedChromaKey()
    // A diagnostic view lives only while this clip's panel is open.
    DisposableEffect(clipId) {
        onDispose { viewModel.clearKeyerView(clipId) }
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        PanelSectionTitle(stringResource(R.string.chroma_key))
        ChromaKeyColorRow(viewModel)
        if (chroma == null) return@Column
        androidx.compose.material3.TextButton(onClick = { viewModel.setChromaKey(null) }) {
            Text(stringResource(R.string.remove_chroma_key))
        }
        if (chroma.keyerVersion == ChromaKey.KEYER_V1) {
            CfInlineNotice(
                stringResource(R.string.chroma_keyer_v1_notice),
                CfNoticeKind.INFO,
                trailing = {
                    TextButton(onClick = { viewModel.setChromaKey(chroma.copy(keyerVersion = ChromaKey.KEYER_V2)) }) {
                        Text(stringResource(R.string.chroma_use_new_keyer))
                    }
                },
            )
            V1KeySliders(clipId, chroma, viewModel)
        } else {
            KeyColorPickers(viewModel)
            KeyerViewRow(clipId, viewModel)
            V2KeySliders(clipId, chroma, viewModel)
        }
    }
}

/** The eyedropper toggle and the automatic screen colour. */
@Composable
private fun KeyColorPickers(viewModel: EditorViewModel) {
    var picking by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CfTonalButton(
            text = stringResource(R.string.chroma_pick_color),
            onClick = {
                picking = !picking
                viewModel.setKeyerEyedropper(picking)
            },
            modifier = Modifier.weight(1f),
        )
        CfTonalButton(
            text = stringResource(R.string.chroma_auto_color),
            onClick = { viewModel.sampleScreenColor { argb -> argb?.let { applyKeyColor(it, viewModel) } } },
        )
    }
    // The toggle must drop with the panel, or the overlay would keep eating preview touches.
    DisposableEffect(Unit) {
        onDispose { viewModel.setKeyerEyedropper(false) }
    }
    if (picking) {
        CfInlineNotice(stringResource(R.string.chroma_picking_hint), CfNoticeKind.INFO)
    }
}

/** Writes a sampled ARGB colour as the selected clip's key colour (one undo entry). */
internal fun applyKeyColor(argb: Int, viewModel: EditorViewModel) {
    val current = viewModel.selectedChromaKey() ?: ChromaKey.Settings()
    viewModel.setChromaKey(
        current.copy(
            keyerVersion = ChromaKey.KEYER_V2,
            keyR = ((argb shr 16) and 0xFF) / 255f,
            keyG = ((argb shr 8) and 0xFF) / 255f,
            keyB = (argb and 0xFF) / 255f,
        ),
    )
}

/** Pushes a sampled colour as a LIVE key (while the finger drags); the caller commits or cancels. */
internal fun applyKeyColorLive(argb: Int, clipId: String, viewModel: EditorViewModel) {
    val current = viewModel.selectedChromaKey() ?: ChromaKey.Settings()
    viewModel.updateTransient(
        TransientOverride(
            clipId = clipId,
            chromaKey = current.copy(
                keyerVersion = ChromaKey.KEYER_V2,
                keyR = ((argb shr 16) and 0xFF) / 255f,
                keyG = ((argb shr 8) and 0xFF) / 255f,
                keyB = (argb and 0xFF) / 255f,
            ),
            hasChromaKey = true,
        ),
    )
}

@Composable
private fun KeyerViewRow(clipId: String, viewModel: EditorViewModel) {
    var view by remember(clipId) { mutableStateOf(KeyerView.RESULT) }
    val views = KeyerView.ALL.map { it to keyerViewLabel(it) }
    StudioDropdown(
        label = stringResource(R.string.chroma_view),
        options = views,
        selected = view,
        onSelect = { selected ->
            view = selected
            viewModel.setKeyerView(clipId, selected)
        },
    )
}

@Composable
private fun keyerViewLabel(view: String): String = when (view) {
    KeyerView.MASK -> stringResource(R.string.chroma_view_mask)
    KeyerView.ORIGINAL -> stringResource(R.string.chroma_view_original)
    KeyerView.CHECKER -> stringResource(R.string.chroma_view_checker)
    else -> stringResource(R.string.chroma_view_result)
}

/** Version 1 sliders (tolerance, softness, spill, edge shift, edge feather). */
@Composable
private fun V1KeySliders(clipId: String, chroma: ChromaKey.Settings, viewModel: EditorViewModel) {
    var tolerance by remember(clipId, chroma.tolerance) { mutableFloatStateOf(chroma.tolerance.toFloat()) }
    var softness by remember(clipId, chroma.softness) { mutableFloatStateOf(chroma.softness.toFloat()) }
    var spill by remember(clipId, chroma.spillSuppression) { mutableFloatStateOf(chroma.spillSuppression.toFloat()) }
    var shift by remember(clipId, chroma.edgeShift) { mutableFloatStateOf(chroma.edgeShift.toFloat()) }
    var feather by remember(clipId, chroma.edgeFeather) { mutableFloatStateOf(chroma.edgeFeather.toFloat()) }
    fun current() = chroma.copy(
        tolerance = tolerance.toDouble().coerceIn(0.0, 1.0),
        softness = softness.toDouble().coerceIn(0.0, 1.0),
        spillSuppression = spill.toDouble().coerceIn(0.0, 1.0),
        edgeShift = shift.toDouble().coerceIn(-1.0, 1.0),
        edgeFeather = feather.toDouble().coerceIn(0.0, 1.0),
    )
    fun push() {
        viewModel.beginTransient(clipId)
        viewModel.updateTransient(TransientOverride(clipId = clipId, chromaKey = current(), hasChromaKey = true))
    }
    KeySlider(stringResource(R.string.chroma_tolerance), 0f..1f, tolerance, { tolerance = it }, { push() }, viewModel)
    KeySlider(stringResource(R.string.chroma_softness), 0f..1f, softness, { softness = it }, { push() }, viewModel)
    KeySlider(stringResource(R.string.chroma_spill), 0f..1f, spill, { spill = it }, { push() }, viewModel)
    KeySlider(stringResource(R.string.chroma_edge_shift), -1f..1f, shift, { shift = it }, { push() }, viewModel)
    KeySlider(stringResource(R.string.chroma_edge_feather), 0f..1f, feather, { feather = it }, { push() }, viewModel)
}

/** Version 2 sliders. */
@Composable
private fun V2KeySliders(clipId: String, chroma: ChromaKey.Settings, viewModel: EditorViewModel) {
    var strength by remember(clipId, chroma.strength) { mutableFloatStateOf(chroma.strength.toFloat()) }
    var shadow by remember(clipId, chroma.shadow) { mutableFloatStateOf(chroma.shadow.toFloat()) }
    var clipBlack by remember(clipId, chroma.clipBlack) { mutableFloatStateOf(chroma.clipBlack.toFloat()) }
    var clipWhite by remember(clipId, chroma.clipWhite) { mutableFloatStateOf(chroma.clipWhite.toFloat()) }
    var choke by remember(clipId, chroma.choke) { mutableFloatStateOf(chroma.choke.toFloat()) }
    var feather by remember(clipId, chroma.edgeFeather) { mutableFloatStateOf(chroma.edgeFeather.toFloat()) }
    var despill by remember(clipId, chroma.despill) { mutableFloatStateOf(chroma.despill.toFloat()) }
    fun current() = chroma.copy(
        strength = strength.toDouble().coerceIn(0.25, 8.0),
        shadow = shadow.toDouble().coerceIn(0.0, 1.0),
        clipBlack = clipBlack.toDouble().coerceIn(0.0, 0.5),
        clipWhite = clipWhite.toDouble().coerceIn(0.05, 1.0),
        choke = choke.toDouble().coerceIn(-1.0, 1.0),
        edgeFeather = feather.toDouble().coerceIn(0.0, 1.0),
        despill = despill.toDouble().coerceIn(0.0, 1.0),
    )
    fun push() {
        viewModel.beginTransient(clipId)
        viewModel.updateTransient(TransientOverride(clipId = clipId, chromaKey = current(), hasChromaKey = true))
    }
    KeySlider(
        stringResource(R.string.chroma_strength), 0.25f..8f, strength, { strength = it }, { push() }, viewModel,
    ) { v -> String.format(java.util.Locale.ROOT, "%.1f×", v) }
    KeySlider(stringResource(R.string.chroma_shadow), 0f..1f, shadow, { shadow = it }, { push() }, viewModel)
    KeySlider(stringResource(R.string.chroma_clip_black), 0f..0.5f, clipBlack, { clipBlack = it }, { push() }, viewModel)
    KeySlider(stringResource(R.string.chroma_clip_white), 0.05f..1f, clipWhite, { clipWhite = it }, { push() }, viewModel)
    KeySlider(stringResource(R.string.chroma_choke), -1f..1f, choke, { choke = it }, { push() }, viewModel)
    KeySlider(stringResource(R.string.chroma_edge_feather), 0f..1f, feather, { feather = it }, { push() }, viewModel)
    KeySlider(stringResource(R.string.chroma_despill), 0f..1f, despill, { despill = it }, { push() }, viewModel)
}

/** One live key slider: pushed to the preview while dragging, committed once on release. */
@Composable
private fun KeySlider(
    label: String,
    range: ClosedFloatingPointRange<Float>,
    value: Float,
    set: (Float) -> Unit,
    push: () -> Unit,
    viewModel: EditorViewModel,
    format: (Float) -> String = { "${(it * 100).toInt()}%" },
) {
    StudioSliderRow(
        label = label,
        value = value,
        onValueChange = {
            set(it)
            push()
        },
        onValueChangeFinished = { viewModel.commitTransient() },
        valueRange = range,
        defaultValue = if (range.start < 0f) 0f else null,
        centerValue = if (range.start < 0f) 0f else null,
        formatValue = format,
    ) { v, onChange, onFinish ->
        ThinSlider(value = v, onValueChange = onChange, onValueChangeFinished = onFinish, valueRange = range)
    }
}
