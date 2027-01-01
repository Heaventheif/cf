package app.clipforge.feature.editor.panels

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.clipforge.core.model.rendering.BackgroundRemoval
import app.clipforge.core.model.rendering.TransientOverride
import app.clipforge.core.ui.components.StudioColorSwatches
import app.clipforge.core.ui.components.StudioDropdown
import app.clipforge.core.ui.components.StudioSliderRow
import app.clipforge.feature.R
import app.clipforge.feature.editor.EditorViewModel
import app.clipforge.feature.editor.Hint
import app.clipforge.core.ui.components.CfInlineNotice
import app.clipforge.core.ui.components.CfTonalButton
import app.clipforge.core.ui.components.CfNoticeKind
import app.clipforge.feature.editor.PanelSectionTitle
import app.clipforge.feature.editor.ThinSlider

/** Backdrop colors offered for the "color" replacement (hex, as StudioColorSwatches expects). */
private val BACKDROP_COLORS = listOf("#000000", "#FFFFFF", "#2979FF", "#00E676", "#FF5252", "#FFC107", "#7C4DFF")

/**
 * Live background removal of the selected clip (Layers panel): non-destructive, rendered in
 * preview AND export by the GL cutout stage. Sliders follow the chroma/mask live-drag contract
 * (TransientOverride.backgroundRemoval -> one SetVideoClipExtraCommand on release).
 */
@Composable
internal fun BackgroundRemovalSection(clipId: String, viewModel: EditorViewModel) {
    HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
    PanelSectionTitle(stringResource(R.string.background_removal))
    val available = viewModel.backgroundRemovalAvailable()
    // Model readiness: the model is downloaded on first use, so "available" is not "ready" — the
    // user sees preparing / failed (with a retry) instead of a cutout that silently never comes.
    val status by viewModel.backgroundRemovalStatus().collectAsState(initial = null)
    LaunchedEffect(available) {
        if (available) viewModel.prepareBackgroundRemoval()
    }
    // Exactly ONE readiness line. Without Play services the status keeps its default
    // PREPARING value, so the old independent checks showed "unavailable" AND "preparing".
    when {
        !available -> Hint(stringResource(R.string.background_removal_unavailable))
        status?.state == app.clipforge.media.api.BackgroundRemovalSupport.State.PREPARING ->
            CfInlineNotice(stringResource(R.string.background_removal_preparing), CfNoticeKind.INFO)
        status?.state == app.clipforge.media.api.BackgroundRemovalSupport.State.FAILED ->
            CfInlineNotice(
                stringResource(R.string.background_removal_failed, status?.reason.orEmpty()),
                CfNoticeKind.ERROR,
                trailing = {
                    TextButton(onClick = { viewModel.retryBackgroundRemoval() }) {
                        Text(stringResource(R.string.background_removal_retry))
                    }
                },
            )
    }

    val cutout = viewModel.selectedBackgroundRemoval()
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            stringResource(R.string.background_removal_enable),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        Switch(
            checked = cutout != null,
            enabled = available,
            onCheckedChange = { on -> viewModel.setBackgroundRemoval(if (on) BackgroundRemoval.Settings() else null) },
        )
    }
    if (cutout == null) return
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val modes = BackgroundRemoval.REPLACEMENT_MODES.map { it to backgroundReplacementLabel(it) }
        StudioDropdown(
            label = stringResource(R.string.background_replacement),
            options = modes,
            selected = cutout.replacement,
            onSelect = { mode -> viewModel.updateBackgroundRemoval { it.copy(replacement = mode) } },
        )
        StudioDropdown(
            label = stringResource(R.string.cutout_resolution),
            options = BackgroundRemoval.MATTE_RESOLUTIONS.map { it to cutoutResolutionLabel(it) },
            selected = cutout.matteResolution,
            onSelect = { resolution -> viewModel.updateBackgroundRemoval { it.copy(matteResolution = resolution) } },
        )
        if (cutout.replacement == BackgroundRemoval.REPLACE_IMAGE) {
            BackgroundImageControls(clipId, cutout, viewModel)
        }
        if (cutout.replacement == BackgroundRemoval.REPLACE_COLOR) {
            StudioColorSwatches(
                colors = BACKDROP_COLORS,
                selectedHex = hexOf(cutout.replacementColor),
                onSelect = { hex ->
                    val argb = hex?.let { 0xFF000000L or it.removePrefix("#").toLong(16) }
                    viewModel.updateBackgroundRemoval { it.copy(replacementColor = argb ?: it.replacementColor) }
                },
            )
        }

        var threshold by remember(clipId, cutout.threshold) { mutableFloatStateOf(cutout.threshold.toFloat()) }
        var feather by remember(clipId, cutout.edgeFeather) { mutableFloatStateOf(cutout.edgeFeather.toFloat()) }
        var shift by remember(clipId, cutout.edgeShift) { mutableFloatStateOf(cutout.edgeShift.toFloat()) }
        var smoothing by remember(clipId, cutout.smoothing) { mutableFloatStateOf(cutout.smoothing.toFloat()) }
        var blur by remember(clipId, cutout.backgroundBlur) { mutableFloatStateOf(cutout.backgroundBlur.toFloat()) }
        fun current() = cutout.copy(
            threshold = threshold.toDouble().coerceIn(0.0, 1.0),
            edgeFeather = feather.toDouble().coerceIn(0.0, 1.0),
            edgeShift = shift.toDouble().coerceIn(-1.0, 1.0),
            smoothing = smoothing.toDouble().coerceIn(0.0, 1.0),
            backgroundBlur = blur.toDouble().coerceIn(0.0, 1.0),
        )

        /** Same live-drag contract as the chroma sliders (TransientOverride.backgroundRemoval). */
        fun pushLive() {
            viewModel.beginTransient(clipId)
            viewModel.updateTransient(
                TransientOverride(clipId = clipId, backgroundRemoval = current(), hasBackgroundRemoval = true),
            )
        }

        CutoutSlider(stringResource(R.string.cutout_threshold), 0f..1f, threshold, { threshold = it }, { pushLive() }, viewModel)
        CutoutSlider(stringResource(R.string.cutout_feather), 0f..1f, feather, { feather = it }, { pushLive() }, viewModel)
        CutoutSlider(stringResource(R.string.cutout_edge_shift), -1f..1f, shift, { shift = it }, { pushLive() }, viewModel)
        CutoutSlider(stringResource(R.string.cutout_smoothing), 0f..1f, smoothing, { smoothing = it }, { pushLive() }, viewModel)
        if (cutout.replacement == BackgroundRemoval.REPLACE_BLUR) {
            CutoutSlider(stringResource(R.string.cutout_blur), 0f..1f, blur, { blur = it }, { pushLive() }, viewModel)
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                stringResource(R.string.cutout_invert),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            Switch(
                checked = cutout.invert,
                onCheckedChange = { on -> viewModel.updateBackgroundRemoval { it.copy(invert = on) } },
            )
        }
    }
}

@Composable
private fun CutoutSlider(
    label: String,
    range: ClosedFloatingPointRange<Float>,
    value: Float,
    set: (Float) -> Unit,
    pushLive: () -> Unit,
    viewModel: EditorViewModel,
    format: (Float) -> String = { "${(it * 100).toInt()}%" },
) {
    StudioSliderRow(
        label = label,
        value = value,
        onValueChange = {
            set(it)
            pushLive()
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

@Composable
private fun backgroundReplacementLabel(mode: String): String = when (mode) {
    BackgroundRemoval.REPLACE_TRANSPARENT -> stringResource(R.string.background_replacement_transparent)
    BackgroundRemoval.REPLACE_COLOR -> stringResource(R.string.background_replacement_color)
    BackgroundRemoval.REPLACE_IMAGE -> stringResource(R.string.background_replacement_image)
    else -> stringResource(R.string.background_replacement_blur)
}

/** The background image: pick, placement (fit / fill), pan and zoom. */
@Composable
private fun BackgroundImageControls(clipId: String, cutout: BackgroundRemoval.Settings, viewModel: EditorViewModel) {
    val picker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia(),
    ) { uri -> uri?.let(viewModel::importCutoutBackground) }
    CfTonalButton(
        text = stringResource(
            if (cutout.backgroundSourceId == null) R.string.cutout_background_pick else R.string.cutout_background_change,
        ),
        onClick = {
            picker.launch(
                androidx.activity.result.PickVisualMediaRequest(
                    androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageOnly,
                ),
            )
        },
        modifier = Modifier.fillMaxWidth(),
    )
    if (cutout.backgroundSourceId == null) return
    StudioDropdown(
        label = stringResource(R.string.cutout_background_fit),
        options = BackgroundRemoval.BACKGROUND_FITS.map { it to backgroundFitLabel(it) },
        selected = cutout.backgroundFit,
        onSelect = { fit -> viewModel.updateBackgroundRemoval { it.copy(backgroundFit = fit) } },
    )
    var panX by remember(clipId, cutout.backgroundPanX) { mutableFloatStateOf(cutout.backgroundPanX.toFloat()) }
    var panY by remember(clipId, cutout.backgroundPanY) { mutableFloatStateOf(cutout.backgroundPanY.toFloat()) }
    var zoom by remember(clipId, cutout.backgroundZoom) { mutableFloatStateOf(cutout.backgroundZoom.toFloat()) }
    fun push() {
        viewModel.beginTransient(clipId)
        viewModel.updateTransient(
            TransientOverride(
                clipId = clipId,
                backgroundRemoval = cutout.copy(
                    backgroundPanX = panX.toDouble().coerceIn(-1.0, 1.0),
                    backgroundPanY = panY.toDouble().coerceIn(-1.0, 1.0),
                    backgroundZoom = zoom.toDouble().coerceIn(1.0, 4.0),
                ),
                hasBackgroundRemoval = true,
            ),
        )
    }
    CutoutSlider(stringResource(R.string.cutout_background_pan_x), -1f..1f, panX, { panX = it }, { push() }, viewModel)
    CutoutSlider(stringResource(R.string.cutout_background_pan_y), -1f..1f, panY, { panY = it }, { push() }, viewModel)
    CutoutSlider(stringResource(R.string.cutout_background_zoom), 1f..4f, zoom, { zoom = it }, { push() }, viewModel) { "%.1f×".format(it) }
}

@Composable
private fun backgroundFitLabel(fit: String): String = if (fit == BackgroundRemoval.FIT_CONTAIN) {
    stringResource(R.string.cutout_background_fit_contain)
} else {
    stringResource(R.string.cutout_background_fit_cover)
}

@Composable
private fun cutoutResolutionLabel(resolution: String): String = when (resolution) {
    BackgroundRemoval.MATTE_LOW -> stringResource(R.string.cutout_resolution_low)
    BackgroundRemoval.MATTE_HIGH -> stringResource(R.string.cutout_resolution_high)
    else -> stringResource(R.string.cutout_resolution_balanced)
}

private fun hexOf(argb: Long): String =
    "#" + (argb and 0xFFFFFF).toString(16).padStart(6, '0').uppercase()
