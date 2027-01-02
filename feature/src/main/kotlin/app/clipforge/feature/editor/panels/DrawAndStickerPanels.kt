@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)

package app.clipforge.feature.editor.panels

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.content.MediaType
import androidx.compose.foundation.content.ReceiveContentListener
import androidx.compose.foundation.content.consume
import androidx.compose.foundation.content.contentReceiver
import androidx.compose.foundation.content.hasMediaType
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import app.clipforge.feature.R
import app.clipforge.feature.editor.EditorViewModel
import app.clipforge.feature.editor.UiState
import java.io.File

/** One freehand stroke; points and width are relative to the canvas size. */
internal class Stroke(val color: Color, val width: Float) {
    val points = mutableStateListOf<Offset>()
}

/** The drawing in progress, shared by the preview overlay and its panel. */
internal object DrawingBoard {
    val strokes = mutableStateListOf<Stroke>()
    var color by mutableStateOf(Color.Red)
    var width by mutableFloatStateOf(0.012f)
}

@Composable
internal fun DrawOverlay() {
    Canvas(
        Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                fun norm(p: Offset) = Offset(p.x / size.width, p.y / size.height)
                detectDragGestures(
                    onDragStart = { p ->
                        DrawingBoard.strokes += Stroke(DrawingBoard.color, DrawingBoard.width)
                            .also { it.points += norm(p) }
                    },
                ) { change, _ ->
                    change.consume()
                    DrawingBoard.strokes.lastOrNull()?.points?.add(norm(change.position))
                }
            },
    ) {
        DrawingBoard.strokes.forEach { s ->
            s.points.zipWithNext { a, b ->
                drawLine(
                    s.color,
                    Offset(a.x * size.width, a.y * size.height),
                    Offset(b.x * size.width, b.y * size.height),
                    strokeWidth = s.width * size.width,
                    cap = androidx.compose.ui.graphics.StrokeCap.Round,
                )
            }
        }
    }
}

/** Renders the strokes to a transparent PNG the size of the canvas. */
private fun saveDrawing(context: Context, width: Int, height: Int, strokes: List<Stroke>): Uri {
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    try {
        val canvas = android.graphics.Canvas(bitmap)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        paint.strokeCap = android.graphics.Paint.Cap.ROUND
        strokes.forEach { s ->
            paint.color = s.color.toArgb()
            paint.strokeWidth = s.width * width
            s.points.zipWithNext { a, b ->
                canvas.drawLine(a.x * width, a.y * height, b.x * width, b.y * height, paint)
            }
        }
        val file = newMediaFile(context, "drawing", "png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return Uri.fromFile(file)
    } finally {
        // The canvas-sized bitmap is freed even when the file cannot be written.
        bitmap.recycle()
    }
}

/** A sticker above this is refused rather than copied whole into app storage. */
private const val MAX_STICKER_BYTES = 64L * 1024 * 1024

private fun newMediaFile(context: Context, prefix: String, extension: String) =
    File(context.filesDir, "stickers").apply { mkdirs() }
        .resolve("$prefix-${System.currentTimeMillis()}.$extension")

@Composable
internal fun DrawPanel(state: UiState, viewModel: EditorViewModel) {
    val context = LocalContext.current
    DisposableEffect(Unit) { onDispose { DrawingBoard.strokes.clear() } }
    // The bitmap, its PNG encoding and the file write run off the main thread (a 4K canvas
    // is tens of megabytes); the strokes are read once, when the user taps Save.
    val scope = rememberCoroutineScope()
    Column(Modifier.padding(16.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            listOf(Color.Red, Color.Yellow, Color.Green, Color.Cyan, Color.Blue, Color.White, Color.Black)
                .forEach { c ->
                    Box(
                        Modifier
                            .size(36.dp)
                            .background(c, CircleShape)
                            .border(
                                if (DrawingBoard.color == c) 3.dp else 1.dp,
                                MaterialTheme.colorScheme.primary.copy(
                                    alpha = if (DrawingBoard.color == c) 1f else 0.3f,
                                ),
                                CircleShape,
                            )
                            .clickable { DrawingBoard.color = c },
                    )
                }
        }
        Slider(
            value = DrawingBoard.width,
            onValueChange = { DrawingBoard.width = it },
            valueRange = 0.004f..0.05f,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { DrawingBoard.strokes.removeLastOrNull() }) {
                Text(stringResource(R.string.undo))
            }
            Button(
                enabled = DrawingBoard.strokes.isNotEmpty(),
                onClick = {
                    val strokes = DrawingBoard.strokes.toList()
                    scope.launch {
                        val uri = withContext(Dispatchers.IO) {
                            saveDrawing(context, state.canvasWidth, state.canvasHeight, strokes)
                        }
                        viewModel.importDrawing(uri)
                        viewModel.closeTool()
                    }
                },
            ) { Text(stringResource(R.string.draw_save)) }
        }
    }
}

/** A text box that accepts images, stickers and GIFs committed by the keyboard. */
@Composable
internal fun StickerPanel(viewModel: EditorViewModel) {
    val context = LocalContext.current
    // Tied to this panel: leaving it cancels a copy still in flight.
    val scope = rememberCoroutineScope()
    val listener = ReceiveContentListener { content ->
        if (!content.hasMediaType(MediaType.Image)) {
            content
        } else {
            content.consume { item ->
                val uri = item.uri ?: return@consume false
                // The keyboard's read grant is temporary: the stream is opened here and now,
                // under the grant; the bytes are then copied off the main thread.
                val input = runCatching { context.contentResolver.openInputStream(uri) }.getOrNull()
                    ?: return@consume false
                val gif = context.contentResolver.getType(uri) == "image/gif"
                val file = newMediaFile(context, "sticker", if (gif) "gif" else "png")
                scope.launch {
                    val copied = withContext(Dispatchers.IO) {
                        runCatching {
                            file.outputStream().use { out ->
                                var total = 0L
                                val buffer = ByteArray(64 * 1024)
                                while (true) {
                                    val n = input.read(buffer)
                                    if (n < 0) break
                                    total += n
                                    if (total > MAX_STICKER_BYTES) return@runCatching false
                                    out.write(buffer, 0, n)
                                }
                                true
                            }
                        }.getOrDefault(false)
                    }
                    runCatching { input.close() }
                    if (!copied) file.delete()
                    // Stickers are always stills; only GIFs take the video route.
                    if (copied) {
                        if (gif) viewModel.importPip(Uri.fromFile(file))
                        else viewModel.importImage(Uri.fromFile(file), pip = true)
                    }
                }
                true
            }
        }
    }
    Column(Modifier.padding(16.dp)) {
        Text(stringResource(R.string.sticker_hint))
        BasicTextField(
            state = rememberTextFieldState(),
            textStyle = TextStyle(color = MaterialTheme.colorScheme.onSurface),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp)
                .border(1.dp, MaterialTheme.colorScheme.outline)
                .contentReceiver(listener)
                .padding(16.dp),
        )
    }
}
