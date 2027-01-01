package app.clipforge.feature.editor

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import app.clipforge.feature.R
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.clipforge.feature.editor.panels.applyKeyColor
import app.clipforge.feature.editor.panels.applyKeyColorLive
import kotlin.math.roundToInt

/**
 * The chroma key eyedropper over the preview: a tap or a drag samples the key colour from the
 * selected clip's SOURCE picture under the finger (before any effect). A drag updates the key
 * live and commits as ONE undo entry when the finger lifts; a tap commits at once.
 */
@Composable
internal fun KeyerEyedropperOverlay(state: UiState, viewModel: EditorViewModel) {
    val clipId = state.selectedClip?.id ?: return
    var cursor by remember { mutableStateOf<Offset?>(null) }
    var lastSampleMs by remember { mutableLongStateOf(0L) }
    val density = LocalDensity.current
    val cursorPx = with(density) { 36.dp.toPx() }
    val half = (cursorPx / 2).roundToInt()

    /** Samples at [pos] (overlay pixels) and moves the cursor there; throttled during a drag. */
    fun sample(pos: Offset, width: Int, height: Int, force: Boolean) {
        val now = SystemClock.uptimeMillis()
        if (!force && now - lastSampleMs < SAMPLE_INTERVAL_MS) return
        lastSampleMs = now
        cursor = pos
        viewModel.sampleKeyColor(pos.x / width, pos.y / height) { argb ->
            if (argb != null) applyKeyColorLive(argb, clipId, viewModel)
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        cursor?.let { c ->
            Box(
                modifier = Modifier
                    .offset { IntOffset((c.x - half).roundToInt(), (c.y - half).roundToInt()) }
                    .size(36.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color.Black.copy(alpha = 0.25f))
                    .border(2.dp, Color.White, RoundedCornerShape(6.dp)),
            )
        }
        val eyedropperDescription = stringResource(R.string.a11y_key_color_eyedropper)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .semantics { contentDescription = eyedropperDescription }
                .pointerInput(clipId) {
                    detectTapGestures { pos ->
                        viewModel.sampleKeyColor(pos.x / size.width, pos.y / size.height) { argb ->
                            if (argb != null) applyKeyColor(argb, viewModel)
                        }
                    }
                }
                .pointerInput(clipId) {
                    detectDragGestures(
                        onDragStart = { pos -> sample(pos, size.width, size.height, force = true) },
                        onDrag = { change, _ ->
                            change.consume()
                            sample(change.position, size.width, size.height, force = false)
                        },
                        onDragEnd = { viewModel.commitTransient() },
                        onDragCancel = { viewModel.cancelTransient() },
                    )
                },
        )
    }
}

private const val SAMPLE_INTERVAL_MS = 40L
