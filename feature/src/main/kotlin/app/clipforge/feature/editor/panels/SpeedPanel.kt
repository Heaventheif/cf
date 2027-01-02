package app.clipforge.feature.editor.panels

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.clipforge.feature.R
import app.clipforge.feature.editor.EditorViewModel
import app.clipforge.feature.editor.Hint
import app.clipforge.feature.editor.ThinSlider
import app.clipforge.feature.editor.formatTimeUs
import app.clipforge.feature.editor.UiState

@Composable
internal fun SpeedPanel(state: UiState, viewModel: EditorViewModel) {
    val sel = state.selectedClip
    if (sel == null || (sel.kind != "video" && sel.kind != "audio")) {
        Hint(stringResource(R.string.select_video_or_audio_clip))
        return
    }
    var speed by remember(sel.id, sel.speed) { mutableFloatStateOf(sel.speed.toFloat()) }
    Text("${"%.2f".format(speed)}×", style = MaterialTheme.typography.titleMedium)
    // LIVE PROJECTION (Phase 3): the would-be new duration while the slider drags —
    // the current duration rescaled by the speed ratio (timeline = source / speed).
    val projectedUs = if (speed > 0f) {
        (sel.durationUs * (sel.speed / speed.toDouble())).toLong().coerceAtLeast(1_000L)
    } else {
        sel.durationUs
    }
    Text(
        stringResource(R.string.speed_projection, formatTimeUs(sel.durationUs), formatTimeUs(projectedUs)),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    ThinSlider(
        value = speed,
        onValueChange = { speed = it },
        onValueChangeFinished = { viewModel.setSpeed(speed.toDouble()) },
        valueRange = 0.25f..4f,
    )
    Row(
        modifier = Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        listOf(0.25f, 0.5f, 1f, 1.5f, 2f, 3f, 4f).forEach { s ->
            FilterChip(
                selected = kotlin.math.abs(speed - s) < 0.01f,
                onClick = { speed = s; viewModel.setSpeed(s.toDouble()) },
                label = { Text("${s}×") },
            )
        }
    }
}
