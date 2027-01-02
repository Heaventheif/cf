package app.clipforge.feature.editor.panels

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.clipforge.core.model.project.Canvas
import app.clipforge.core.ui.components.StudioColorSwatches
import app.clipforge.core.ui.components.StudioDropdown
import app.clipforge.feature.R
import app.clipforge.feature.editor.EditorViewModel
import app.clipforge.feature.editor.UiState

/** Background colors offered for the canvas. */
private val CanvasBackgrounds = listOf("#000000", "#FFFFFF", "#101010", "#1C2630", "#2B1F36", "#20331F")

/** Canvas panel. */
@Composable
internal fun CanvasPanel(state: UiState, viewModel: EditorViewModel) {
    // Read directly (no remember): recompositions always see the live value.
    val backgroundHex = viewModel.canvasBackground()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        StudioDropdown(
            label = stringResource(R.string.canvas),
            options = Canvas.AspectRatio.entries.map { it to it.label },
            selected = Canvas.AspectRatio.entries.firstOrNull { isAspectActive(state.canvasAspect, it) },
            onSelect = { viewModel.setCanvas(it) },
            leadingIcon = { AspectIcon(it) },
        )
        Text(stringResource(R.string.canvas_background), style = MaterialTheme.typography.labelMedium)
        StudioColorSwatches(
            colors = CanvasBackgrounds,
            selectedHex = backgroundHex,
            onSelect = { viewModel.setCanvasBackground(it ?: "#000000") },
        )
    }
}

/** True when the live canvas aspect matches the preset ratio (~1%). */
private fun isAspectActive(canvasAspect: Float, ar: Canvas.AspectRatio): Boolean {
    if (ar == Canvas.AspectRatio.CUSTOM) return false
    val ratio = ar.ratio.toFloat()
    return ratio > 0f && kotlin.math.abs(canvasAspect - ratio) < 0.02f
}

/** Proportional rectangle icon showing the aspect ratio at a glance. */
@Composable
private fun AspectIcon(ar: Canvas.AspectRatio) {
    val ratio = ar.ratio.takeIf { it > 0.0 } ?: 1.0
    val stroke = MaterialTheme.colorScheme.onSurfaceVariant
    Canvas(modifier = Modifier.size(width = 20.dp, height = 14.dp)) {
        // Low #1: work in PIXELS — the old raw 18×13 px box rendered tiny on 3× density phones.
        val boxW = 18.dp.toPx()
        val boxH = 13.dp.toPx()
        // Fit the ratio rectangle inside the 18×13 dp box.
        var w = boxW
        var h = (boxW / ratio).toFloat()
        if (h > boxH) {
            h = boxH
            w = (boxH * ratio).toFloat()
        }
        drawRoundRect(
            color = stroke,
            topLeft = Offset((size.width - w) / 2f, (size.height - h) / 2f),
            size = Size(w, h),
            cornerRadius = CornerRadius(1.5f),
            style = Stroke(width = 1.5f),
        )
    }
}
