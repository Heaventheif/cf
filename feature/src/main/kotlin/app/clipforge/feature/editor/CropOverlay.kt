package app.clipforge.feature.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import app.clipforge.core.model.project.Transform
import app.clipforge.core.model.rendering.TransientOverride
import kotlin.math.abs

private const val MIN_CROP = 0.1f

/**
 * InShot-style crop on the preview: drag a corner or an edge to change width/height, drag
 * inside to move. While open, the preview shows the whole frame through a live override;
 * the project changes once per finished gesture (one undo step).
 */
@Composable
internal fun CropOverlay(state: UiState, viewModel: EditorViewModel, canvasAspect: Float) {
    val ui = state.selectedTransformUi ?: return
    val id = state.selectedClip?.id ?: return
    val t = viewModel.selectedTransform() ?: return

    LaunchedEffect(id, t) {
        viewModel.beginTransient(id)
        viewModel.updateTransient(
            TransientOverride(
                clipId = id,
                transform = t.copy(
                    cropLeft = 0f, cropTop = 0f, cropRight = 1f, cropBottom = 1f,
                    rotationDegrees = 0f, flipHorizontal = false, fitMode = Transform.FitMode.FIT,
                ),
            ),
        )
    }
    DisposableEffect(id) { onDispose { viewModel.cancelTransient() } }

    // Crop window in source coordinates (0..1).
    var crop by remember(id, t) { mutableStateOf(Rect(t.cropLeft, t.cropTop, t.cropRight, t.cropBottom)) }
    val sourceAspect = ui.sourceAspect * (t.cropBottom - t.cropTop) / (t.cropRight - t.cropLeft)
    val layer = PipHandleGeometry.layerSize(sourceAspect, Transform.FitMode.FIT, t.scale, canvasAspect)
    val latest by rememberUpdatedState(t)
    val latestLayer by rememberUpdatedState(layer)

    Canvas(
        Modifier
            .fillMaxSize()
            .pointerInput(id, t) {
                // Which sides the finger grabbed: -1 = left/top, 1 = right/bottom, 0 = none.
                var sx = 0
                var sy = 0
                val hit = 32.dp.toPx()
                detectDragGestures(
                    onDragStart = { p ->
                        val f = frameRect(latest, latestLayer.x, latestLayer.y, size.width, size.height)
                        val r = crop.within(f)
                        sx = if (abs(p.x - r.left) < hit) -1 else if (abs(p.x - r.right) < hit) 1 else 0
                        sy = if (abs(p.y - r.top) < hit) -1 else if (abs(p.y - r.bottom) < hit) 1 else 0
                    },
                    onDragEnd = {
                        viewModel.setTransform(
                            latest.copy(
                                cropLeft = crop.left, cropTop = crop.top,
                                cropRight = crop.right, cropBottom = crop.bottom,
                            ),
                        )
                    },
                ) { change, drag ->
                    change.consume()
                    val f = frameRect(latest, latestLayer.x, latestLayer.y, size.width, size.height)
                    val dx = drag.x / f.width
                    val dy = drag.y / f.height
                    var l = crop.left
                    var top = crop.top
                    var r = crop.right
                    var b = crop.bottom
                    if (sx == 0 && sy == 0) {
                        val mx = dx.coerceIn(-l, 1f - r)
                        val my = dy.coerceIn(-top, 1f - b)
                        l += mx; r += mx; top += my; b += my
                    } else {
                        if (sx < 0) l = (l + dx).coerceIn(0f, r - MIN_CROP)
                        if (sx > 0) r = (r + dx).coerceIn(l + MIN_CROP, 1f)
                        if (sy < 0) top = (top + dy).coerceIn(0f, b - MIN_CROP)
                        if (sy > 0) b = (b + dy).coerceIn(top + MIN_CROP, 1f)
                    }
                    crop = Rect(l, top, r, b)
                }
            },
    ) {
        val f = frameRect(t, layer.x, layer.y, size.width.toInt(), size.height.toInt())
        val r = crop.within(f)
        val dim = Color.Black.copy(alpha = 0.6f)
        drawRect(dim, f.topLeft, Size(f.width, r.top - f.top))
        drawRect(dim, Offset(f.left, r.bottom), Size(f.width, f.bottom - r.bottom))
        drawRect(dim, Offset(f.left, r.top), Size(r.left - f.left, r.height))
        drawRect(dim, Offset(r.right, r.top), Size(f.right - r.right, r.height))
        drawRect(Color.White, r.topLeft, r.size, style = Stroke(1.5.dp.toPx()))
        val thin = Color.White.copy(alpha = 0.4f)
        for (i in 1..2) {
            val x = r.left + r.width * i / 3f
            val y = r.top + r.height * i / 3f
            drawLine(thin, Offset(x, r.top), Offset(x, r.bottom))
            drawLine(thin, Offset(r.left, y), Offset(r.right, y))
        }
        // Thick handles: four corners and four edge midpoints.
        val len = 18.dp.toPx()
        val w = 5.dp.toPx()
        for (x in listOf(r.left, r.center.x, r.right)) {
            for (y in listOf(r.top, r.center.y, r.bottom)) {
                if (x == r.center.x && y == r.center.y) continue
                if (y != r.center.y) {
                    val from = if (x == r.left) 0f else if (x == r.right) -len else -len / 2
                    drawLine(Color.White, Offset(x + from, y), Offset(x + from + len, y), w)
                }
                if (x != r.center.x) {
                    val from = if (y == r.top) 0f else if (y == r.bottom) -len else -len / 2
                    drawLine(Color.White, Offset(x, y + from), Offset(x, y + from + len), w)
                }
            }
        }
    }
}

/** The uncropped layer's rectangle in view pixels. */
private fun frameRect(t: Transform, w: Float, h: Float, viewW: Int, viewH: Int) = Rect(
    offset = Offset((t.positionX - w / 2f) * viewW, (t.positionY - h / 2f) * viewH),
    size = Size(w * viewW, h * viewH),
)

private fun Rect.within(f: Rect) = Rect(
    f.left + left * f.width, f.top + top * f.height,
    f.left + right * f.width, f.top + bottom * f.height,
)
