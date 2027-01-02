package app.clipforge.feature.editor.panels

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.clipforge.core.model.project.Transform
import app.clipforge.feature.R
import app.clipforge.feature.editor.EditorViewModel
import app.clipforge.feature.editor.UiState

/** Crop aspect presets (centered); free cropping is done on the preview itself. */
@Composable
internal fun CropPanel(state: UiState, viewModel: EditorViewModel) {
    val ui = state.selectedTransformUi ?: return
    val t = viewModel.selectedTransform() ?: return
    // The UI aspect is already cropped; undo that to get the source's own aspect.
    val source = ui.sourceAspect * (t.cropBottom - t.cropTop) / (t.cropRight - t.cropLeft)
    val base = { viewModel.selectedTransform() ?: Transform() }

    fun preset(target: Float) {
        val w = if (source > target) target / source else 1f
        val h = if (source > target) 1f else source / target
        viewModel.setTransform(
            base().copy(
                cropLeft = (1f - w) / 2f, cropTop = (1f - h) / 2f,
                cropRight = (1f + w) / 2f, cropBottom = (1f + h) / 2f,
            ),
        )
    }

    Column(Modifier.padding(horizontal = 16.dp)) {
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(onClick = { preset(source) }) { Text(stringResource(R.string.crop_original)) }
            listOf("1:1" to 1f, "4:5" to 0.8f, "9:16" to 9f / 16f, "16:9" to 16f / 9f).forEach { (label, ratio) ->
                OutlinedButton(onClick = { preset(ratio) }) { Text(label) }
            }
        }
        Text(stringResource(R.string.crop_hint), Modifier.padding(top = 8.dp))
    }
}
