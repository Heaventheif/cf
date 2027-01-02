package app.clipforge.feature.editor

import android.view.SurfaceView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.viewinterop.AndroidView

/**
 * Preview stage: the GL composition engine renders the whole scene into this surface; the
 * aspect ratio follows the project canvas and the frame is letterboxed inside the stage.
 *
 * The stage is the editor's ONLY elastic zone: every row below it (transport, bottom zone) has
 * a fixed height, so with a project open the preview keeps the same size whether the timeline,
 * a tool sheet or nothing is shown. Frames and handles appear over the video only while a tool
 * that places the layer is open (Transform / Crop / Draw / colour picker).
 */
@Composable
internal fun ColumnScope.EditorPreviewStage(
    uiState: UiState,
    viewModel: EditorViewModel,
    showPerf: Boolean,
    fullscreen: Boolean,
    onExitFullscreen: () -> Unit,
) {
    BoxWithConstraints(
        modifier = if (uiState.hasProject) Modifier.weight(1f).fillMaxWidth()
        else Modifier.fillMaxWidth(),
    ) {
        val aspect = uiState.canvasAspect.coerceIn(0.3f, 3f)
        val emptyCap = LocalConfiguration.current.screenHeightDp.dp * 0.42f
        val previewHeight =
            if (uiState.hasProject) maxHeight else min(maxWidth / aspect, emptyCap)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(previewHeight)
                .background(Color.Black),
            contentAlignment = Alignment.Center,
        ) {
            // aspectRatio alone fits the canvas inside the stage, by width or by height.
            Box(modifier = Modifier.aspectRatio(aspect)) {
                AndroidView(
                    factory = { ctx ->
                        SurfaceView(ctx).apply {
                            holder.addCallback(viewModel.surfaceCallback)
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                )
                if (!uiState.glPreview) {
                    PreviewTextOverlay(
                        texts = uiState.activeTexts,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                // Overlays over the video, one owner at a time: the colour picker, the draw
                // canvas, the crop frame, or the layer frame of the Transform tool. Outside
                // these tools the stage only forwards taps to layer selection.
                if (uiState.keyerEyedropper) {
                    // The eyedropper owns every touch on the stage while it is active.
                    KeyerEyedropperOverlay(uiState, viewModel)
                } else if (uiState.activeTool == Tools.DRAW) {
                    app.clipforge.feature.editor.panels.DrawOverlay()
                } else if (uiState.glPreview && uiState.activeTool == Tools.CROP) {
                    CropOverlay(uiState, viewModel, aspect)
                } else if (uiState.glPreview) {
                    PipHandleOverlay(
                        state = uiState,
                        viewModel = viewModel,
                        canvasAspect = aspect,
                        handlesVisible = uiState.activeTool == Tools.TRANSFORM,
                    )
                }
            }

            // Unified Compact Status Banner: ONE
            // prioritized floating pill instead of four stacked rows.
            EditorStatusBanner(
                errorMessage = uiState.errorMessage,
                previewError = uiState.previewError,
                previewPerf = if (showPerf) uiState.previewPerf else null,
                audioCappedCount = uiState.previewAudioCappedCount,
                memoryPressure = uiState.memoryPressure,
                thermalPressure = uiState.thermalPressure,
                onDismissError = { viewModel.dismissError() },
                importing = uiState.importing,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 8.dp),
            )
            if (fullscreen) {
                // FULLSCREEN TRANSPORT: translucent, bottom-anchored, auto-hiding scrub +
                // play/pause/exit strip.
                FullscreenTransportOverlay(
                    modifier = Modifier.matchParentSize(),
                    position = viewModel.livePositionUs,
                    durationUs = uiState.durationUs,
                    isPlaying = uiState.isPlaying,
                    onTogglePlay = { viewModel.togglePlay() },
                    onScrubStart = { viewModel.scrubbing(true) },
                    onScrub = { viewModel.seekTo(it) },
                    onScrubEnd = { viewModel.scrubbing(false) },
                    onExitFullscreen = onExitFullscreen,
                )
            }
        }
    }
}
