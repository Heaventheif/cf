package app.clipforge.feature.editor.panels

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Flip
import androidx.compose.material.icons.outlined.Rotate90DegreesCcw
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.clipforge.feature.R
import app.clipforge.feature.editor.EditorViewModel
import app.clipforge.feature.editor.UiState
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/** Quarter-turn rotation and horizontal flip of the selected layer. */
@Composable
internal fun RotatePanel(state: UiState, viewModel: EditorViewModel) {
    val ui = state.selectedTransformUi ?: return

    fun rotate() {
        val t = viewModel.selectedTransform() ?: return
        val degrees = (t.rotationDegrees - 90f) % 360f
        // A sideways layer is scaled so it still fits inside the canvas.
        val sideways = abs((degrees / 90f).roundToInt()) % 2 == 1
        val canvas = state.canvasAspect
        val source = ui.sourceAspect
        val w = if (source > canvas) 1f else source / canvas
        val h = if (source > canvas) canvas / source else 1f
        val scale = if (sideways) min(canvas / h, 1f / (w * canvas)) else 1f
        viewModel.setTransform(t.copy(rotationDegrees = degrees, scale = scale))
    }

    fun flip() {
        val t = viewModel.selectedTransform() ?: return
        viewModel.setTransform(t.copy(flipHorizontal = !t.flipHorizontal))
    }

    Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
        RotateAction(Icons.Outlined.Rotate90DegreesCcw, stringResource(R.string.rotate), ::rotate)
        RotateAction(Icons.Outlined.Flip, stringResource(R.string.flip), ::flip)
    }
}

@Composable
private fun RotateAction(icon: ImageVector, label: String, onClick: () -> Unit) {
    TextButton(onClick = onClick) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, contentDescription = null)
            Text(label)
        }
    }
}
