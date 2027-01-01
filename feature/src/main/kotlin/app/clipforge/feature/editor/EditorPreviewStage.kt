package app.clipforge.feature.editor

import app.clipforge.feature.R
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.material3.IconButton
import androidx.compose.material3.Icon
import androidx.compose.material.icons.outlined.ViewAgenda
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.shape.CircleShape
import android.view.SurfaceView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.viewinterop.AndroidView

/**
 * Preview stage: the GL composition engine renders the whole scene into this surface; the
 * aspect ratio follows the project canvas. With a project open the preview takes every dp the
 * fixed rows below leave free.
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
                // Direct PiP manipulation: drag to move, corner handle to resize, top handle to rotate — edits
                // the SELECTED clip's Transform live (undoable).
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
                    )
                }
            }
            // Tracks panel shortcut: the stage's physical top-right corner in every language.
            if (uiState.hasProject && !fullscreen) {
                // A pill on the highest surface: legible over bright frames, the same surface
                // language as the status banner beside it.
                IconButton(
                    onClick = { viewModel.openTool(Tools.TRACKS) },
                    modifier = Modifier
                        .align(AbsoluteAlignment.TopRight)
                        .padding(top = 8.dp, end = 8.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.9f)),
                ) {
                    Icon(
                        Icons.Outlined.ViewAgenda,
                        contentDescription = stringResource(R.string.tracks),
                        tint = MaterialTheme.colorScheme.onSurface,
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
                // play/pause/exit strip — the old fullscreen pushed the (invisible)
                // transport bar off-screen, leaving NO on-canvas controls at all.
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
