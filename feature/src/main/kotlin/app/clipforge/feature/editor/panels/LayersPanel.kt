package app.clipforge.feature.editor.panels

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.clipforge.core.model.rendering.BlendModes
import app.clipforge.core.model.rendering.ChromaKey
import app.clipforge.core.model.rendering.Masks
import app.clipforge.core.model.rendering.TransientOverride
import app.clipforge.core.ui.components.StudioCollapsibleSection
import app.clipforge.core.ui.components.StudioColorSwatches
import app.clipforge.core.ui.components.StudioDropdown
import app.clipforge.core.ui.components.StudioSliderRow
import app.clipforge.feature.R
import app.clipforge.feature.editor.EditorViewModel
import app.clipforge.feature.editor.Hint
import app.clipforge.feature.editor.ThinSlider
import app.clipforge.feature.editor.UiState

// Blend mode / mask / chroma key — the editing surface for the
// composition-only extras the renderer executes in preview AND export.

@Composable
internal fun LayersPanel(state: UiState, viewModel: EditorViewModel) {
    val sel = state.selectedClip
    // Overlays and images support blend/mask/chroma in the renderer (RenderScene reads them from
    // ANY clip's extras) — unlock.
    if (sel == null || sel.kind !in listOf("video", "image", "overlay")) {
        Hint(stringResource(R.string.select_visual_clip_first))
        return
    }
    val blendModes = listOf(
        BlendModes.BlendMode.NORMAL to stringResource(R.string.blend_normal),
        BlendModes.BlendMode.MULTIPLY to stringResource(R.string.blend_multiply),
        BlendModes.BlendMode.SCREEN to stringResource(R.string.blend_screen),
        BlendModes.BlendMode.OVERLAY to stringResource(R.string.blend_overlay),
        BlendModes.BlendMode.ADD to stringResource(R.string.blend_add),
        BlendModes.BlendMode.DARKEN to stringResource(R.string.blend_darken),
        BlendModes.BlendMode.LIGHTEN to stringResource(R.string.blend_lighten),
    )
    val activeBlend = viewModel.selectedBlendMode()
    val mask = viewModel.selectedMask()
    val chroma = viewModel.selectedChromaKey()
    val cutout = viewModel.selectedBackgroundRemoval()
    // Four independent groups, each folded until it is used or opened: the panel shows one
    // line per group instead of every blend, mask, keyer and cutout control at once.
    val removeBlend: (@Composable () -> Unit)? =
        if (activeBlend != null) ({
            androidx.compose.material3.TextButton(onClick = { viewModel.setBlendMode(null) }) {
                Text(stringResource(R.string.remove_blend_mode))
            }
        }) else null
    val removeMask: (@Composable () -> Unit)? =
        if (mask != null) ({
            androidx.compose.material3.TextButton(onClick = { viewModel.setMask(null) }) {
                Text(stringResource(R.string.remove_mask))
            }
        }) else null
    val removeChroma: (@Composable () -> Unit)? =
        if (chroma != null) ({
            androidx.compose.material3.TextButton(onClick = { viewModel.setChromaKey(null) }) {
                Text(stringResource(R.string.remove_chroma_key))
            }
        }) else null
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        StudioCollapsibleSection(
            title = stringResource(R.string.blend_mode),
            initiallyExpanded = activeBlend != null,
            active = activeBlend != null,
            trailing = removeBlend,
        ) {
            StudioDropdown(
                label = stringResource(R.string.blend_mode),
                options = blendModes.toList(),
                selected = activeBlend,
                onSelect = { viewModel.setBlendMode(it) },
            )
        }
        StudioCollapsibleSection(
            title = stringResource(R.string.mask),
            initiallyExpanded = mask != null,
            active = mask != null,
            trailing = removeMask,
        ) {
            // Shape reflecting the LIVE mask.
            StudioDropdown(
                label = stringResource(R.string.mask),
                options = listOf(
                    0 to stringResource(R.string.mask_rectangle),
                    1 to stringResource(R.string.mask_ellipse),
                    2 to stringResource(R.string.mask_feathered_rect),
                ),
                selected = when {
                    mask == null -> null
                    mask.shape == Masks.Mask.Shape.ELLIPSE -> 1
                    mask.shape == Masks.Mask.Shape.RECTANGLE && mask.feather >= 0.1 -> 2
                    mask.shape == Masks.Mask.Shape.RECTANGLE -> 0
                    else -> null
                },
                onSelect = {
                    viewModel.setMask(
                        when (it) {
                            1 -> Masks.Mask(shape = Masks.Mask.Shape.ELLIPSE)
                            2 -> Masks.Mask(shape = Masks.Mask.Shape.RECTANGLE, feather = 0.1)
                            else -> Masks.Mask(shape = Masks.Mask.Shape.RECTANGLE)
                        },
                    )
                },
            )
        if (mask != null) {
            // The invert switch the engine always had (mask.invert).
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.mask_invert),
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    checked = mask.invert,
                    onCheckedChange = { on -> viewModel.setMask(mask.copy(invert = on)) },
                )
            }
            // Live mask geometry sliders.
            var centerX by remember(sel.id, mask.centerX) { mutableFloatStateOf(mask.centerX) }
            var centerY by remember(sel.id, mask.centerY) { mutableFloatStateOf(mask.centerY) }
            var size by remember(sel.id, mask.halfWidth, mask.halfHeight) {
                mutableFloatStateOf((mask.halfWidth + mask.halfHeight) / 2f)
            }
            // Aspect ratio captured at GESTURE START: `mask` is the COMMITTED state and only
            // changes on commitTransient(), so this stays stable while the slider moves and
            // recaptures (from the stored halves) when the next gesture begins.
            var ratio by remember(sel.id, mask.halfWidth, mask.halfHeight) {
                mutableFloatStateOf(maskAspect(mask.halfWidth, mask.halfHeight))
            }
            var feather by remember(sel.id, mask.feather) { mutableFloatStateOf(mask.feather.toFloat()) }
            fun current() = mask.copy(
                centerX = centerX, centerY = centerY,
                // Proportional scale: the unified slider drives the AVERAGE half-size while
                // width/height keep the gesture-start ratio — a 2:1 mask stays 2:1 (the old
                // code set both halves to `size` and collapsed every non-square mask into a
                // square on the first size drag).
                halfWidth = maskHalvesForSize(size, ratio).first,
                halfHeight = maskHalvesForSize(size, ratio).second,
                feather = feather.toDouble().coerceIn(0.0, 0.5),
            )

            /**
             * NO-BLIND-CONTROLS: the mask sliders stream the LIVE geometry to the preview
             * (TransientOverride.mask) while dragged; release lands ONE SetVideoClipExtra
             * through commitTransient().
             */
            fun pushLiveMask() {
                viewModel.beginTransient(sel.id)
                viewModel.updateTransient(
                    app.clipforge.core.model.rendering.TransientOverride(
                        clipId = sel.id,
                        mask = current(),
                        hasMask = true,
                    ),
                )
            }

            StudioSliderRow(
                label = stringResource(R.string.mask_center_x_short),
                value = centerX,
                onValueChange = {
                    centerX = it
                    pushLiveMask()
                },
                onValueChangeFinished = { viewModel.commitTransient() },
                valueRange = 0f..1f,
                defaultValue = 0.5f,
                formatValue = { "${(it * 100).toInt()}%" },
            ) { v, onChange, onFinish ->
                ThinSlider(value = v, onValueChange = onChange, onValueChangeFinished = onFinish, valueRange = 0f..1f)
            }
            StudioSliderRow(
                label = stringResource(R.string.mask_center_y_short),
                value = centerY,
                onValueChange = {
                    centerY = it
                    pushLiveMask()
                },
                onValueChangeFinished = { viewModel.commitTransient() },
                valueRange = 0f..1f,
                defaultValue = 0.5f,
                formatValue = { "${(it * 100).toInt()}%" },
            ) { v, onChange, onFinish ->
                ThinSlider(value = v, onValueChange = onChange, onValueChangeFinished = onFinish, valueRange = 0f..1f)
            }
            StudioSliderRow(
                label = stringResource(R.string.mask_size_short),
                value = size,
                onValueChange = {
                    size = it
                    pushLiveMask()
                },
                onValueChangeFinished = { viewModel.commitTransient() },
                valueRange = 0.01f..0.5f,
                defaultValue = 0.3f,
                formatValue = { "${(it * 200).toInt()}%" },
            ) { v, onChange, onFinish ->
                ThinSlider(value = v, onValueChange = onChange, onValueChangeFinished = onFinish, valueRange = 0.01f..0.5f)
            }
            StudioSliderRow(
                label = stringResource(R.string.mask_feather_percent),
                value = feather,
                onValueChange = {
                    feather = it
                    pushLiveMask()
                },
                onValueChangeFinished = { viewModel.commitTransient() },
                valueRange = 0f..0.5f,
                defaultValue = 0.05f,
                formatValue = { "${(it * 100).toInt()}%" },
            ) { v, onChange, onFinish ->
                ThinSlider(value = v, onValueChange = onChange, onValueChangeFinished = onFinish, valueRange = 0f..0.5f)
            }
        }
        }
        StudioCollapsibleSection(
            title = stringResource(R.string.chroma_key),
            initiallyExpanded = chroma != null,
            active = chroma != null,
            trailing = removeChroma,
        ) {
            ChromaKeySection(sel.id, viewModel)
        }
        StudioCollapsibleSection(
            title = stringResource(R.string.background_removal),
            initiallyExpanded = cutout != null,
            active = cutout != null,
        ) {
            BackgroundRemovalSection(sel.id, viewModel)
        }
    }
}

/** Chroma-key key-color presets as compact swatches. */
/** Shared with [ChromaKeySection] (same package). */
@Composable
internal fun ChromaKeyColorRow(viewModel: EditorViewModel) {
    val chroma = viewModel.selectedChromaKey()
    // A preset is the full settings block (key color + tolerance/softness/spill): matching only
    // the key RGB made "Green key" also highlight when "Wide tolerance" (same key, wider
    // tolerance) was active. The old unused label field is gone.
    data class Preset(val hex: String, val settings: ChromaKey.Settings)
    // Every swatch keys the colour it SHOWS. The blue swatch used to key pure blue while
    // showing #2979FF, and the grey swatch applied a wide-tolerance GREEN key — a user picking
    // "grey" got a green-screen key and a blue-screen clip keyed on the wrong blue.
    val presets = listOf(
        Preset("#00E676", ChromaKey.Settings()),
        Preset("#2979FF", ChromaKey.Settings(keyR = 41f / 255f, keyG = 121f / 255f, keyB = 1f, tolerance = 0.3)),
        Preset("#000000", ChromaKey.Settings(keyR = 0f, keyG = 0f, keyB = 0f, tolerance = 0.25)),
        Preset("#FFFFFF", ChromaKey.Settings(keyR = 1f, keyG = 1f, keyB = 1f, tolerance = 0.25)),
        Preset("#B0BEC5", ChromaKey.Settings(keyR = 176f / 255f, keyG = 190f / 255f, keyB = 197f / 255f, tolerance = 0.25)),
    )
    StudioColorSwatches(
        colors = presets.map { it.hex },
        selectedHex = presets.firstOrNull { p -> chroma != null && p.settings.keyR == chroma.keyR && p.settings.keyG == chroma.keyG && p.settings.keyB == chroma.keyB && p.settings.tolerance == chroma.tolerance && p.settings.softness == chroma.softness && p.settings.spillSuppression == chroma.spillSuppression }?.hex,
        onSelect = { hex ->
            presets.firstOrNull { it.hex == hex }?.let { viewModel.setChromaKey(it.settings) }
        },
    )
}

/**
 * The mask's width:height aspect from its half-sizes (half-height per unit half-width).
 * Guarded: degenerate halves read as square (1:1) — the slider then just scales both.
 */
internal fun maskAspect(halfWidth: Float, halfHeight: Float): Float =
    if (halfWidth > 0f && halfHeight > 0f) halfHeight / halfWidth else 1f

/**
 * The unified size slider's proportional mapping: given the slider's AVERAGE half-size and
 * the gesture-start aspect [ratio] (h/w), the halves that keep the mask's shape —
 * w = 2·size/(1+ratio), h = ratio·w — both clamped to the valid 0.01..0.5 range. A 2:1 mask
 * dragged stays 2:1; a square stays square (ratio 1 ⇒ w = h = size).
 */
internal fun maskHalvesForSize(size: Float, ratio: Float): Pair<Float, Float> {
    val avg = size.coerceIn(0.01f, 0.5f)
    val r = ratio.coerceIn(0.05f, 20f)   // sane aspect bound
    val w = (2f * avg) / (1f + r)
    val h = r * w
    return w.coerceIn(0.01f, 0.5f) to h.coerceIn(0.01f, 0.5f)
}
