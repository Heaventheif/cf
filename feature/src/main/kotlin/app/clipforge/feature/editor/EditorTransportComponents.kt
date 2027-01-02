package app.clipforge.feature.editor

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.FullscreenExit
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.clipforge.core.model.AutoSaveState
import app.clipforge.core.ui.theme.LocalStudioColors
import app.clipforge.core.ui.theme.TimecodeDisplay
import app.clipforge.core.ui.theme.TimecodeMicro
import app.clipforge.core.ui.theme.TimecodeFormat
import app.clipforge.core.ui.components.CfNoticeKind
import app.clipforge.core.ui.components.CfStatusPill
import app.clipforge.feature.R
import kotlinx.coroutines.delay

// Transport + status components

/**
 * The scrub lane, as its OWN live-position observer: only this composable recomposes at the
 * playhead rate during playback — the editor tree around it stays quiet (Phase 2 split).
 */
@Composable
internal fun ScrubLane(
    position: kotlinx.coroutines.flow.StateFlow<Long>,
    durationUs: Long,
    onScrubStart: () -> Unit,
    onScrub: (Long) -> Unit,
    onScrubEnd: () -> Unit,
) {
    val pos by position.collectAsState()
    val dur = durationUs.toFloat()
    ThinSlider(
        value = pos.toFloat().coerceIn(0f, dur),
        onValueChange = {
            onScrubStart()
            onScrub(it.toLong())
        },
        onValueChangeFinished = onScrubEnd,
        valueRange = 0f..dur,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
    )
}

/**
 * Fullscreen transport: translucent, bottom-anchored scrub + play/pause/exit strip.
 * Auto-hides [FULLSCREEN_CONTROLS_HIDE_MS] after the last touch while playing; ANY touch at
 * the Initial pointer pass (observed, NEVER consumed — PiP drags and layer taps keep working)
 * re-reveals it. While paused it stays put.
 */
@Composable
internal fun FullscreenTransportOverlay(
    modifier: Modifier = Modifier,
    position: kotlinx.coroutines.flow.StateFlow<Long>,
    durationUs: Long,
    isPlaying: Boolean,
    onTogglePlay: () -> Unit,
    onScrubStart: () -> Unit,
    onScrub: (Long) -> Unit,
    onScrubEnd: () -> Unit,
    onExitFullscreen: () -> Unit,
) {
    var controlsVisible by remember { mutableStateOf(true) }
    LaunchedEffect(controlsVisible, isPlaying) {
        if (controlsVisible && isPlaying) {
            delay(FULLSCREEN_CONTROLS_HIDE_MS)
            controlsVisible = false
        }
    }
    Box(
        modifier = modifier
            .pointerInput(Unit) {
                awaitEachGesture {
                    // Reveal on ANY touch; never consume — every other gesture is untouched.
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    controlsVisible = true
                }
            },
        contentAlignment = Alignment.BottomCenter,
    ) {
        AnimatedVisibility(
            visible = controlsVisible,
            enter = fadeIn() + slideInVertically(initialOffsetY = { it }),
            exit = fadeOut() + slideOutVertically(targetOffsetY = { it }),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.55f))
                    .navigationBarsPadding(),
            ) {
                if (durationUs > 0L) {
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        ScrubLane(
                            position = position,
                            durationUs = durationUs,
                            onScrubStart = onScrubStart,
                            onScrub = onScrub,
                            onScrubEnd = onScrubEnd,
                        )
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                ) {
                    val pos by position.collectAsState()
                    Text(
                        TimecodeFormat.usRange(pos, durationUs),
                        style = TimecodeDisplay,
                        color = Color.White,
                    )
                    Spacer(Modifier.weight(1f))
                    IconButton(onClick = onTogglePlay) {
                        Icon(
                            if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = stringResource(
                                if (isPlaying) R.string.pause else R.string.play,
                            ),
                            tint = Color.White,
                        )
                    }
                    IconButton(onClick = onExitFullscreen) {
                        Icon(
                            Icons.Outlined.FullscreenExit,
                            contentDescription = stringResource(R.string.exit_fullscreen_preview),
                            tint = Color.White,
                        )
                    }
                }
            }
        }
    }
}

/** Auto-hide window before the fullscreen transport strip fades out (ms). */
private const val FULLSCREEN_CONTROLS_HIDE_MS = 3_000L

/**
 * Live save state: a dot plus a word (Saved / Saving… / pending / error). [compact] is the
 * one-line form under the project title; the full form is a pill with a container.
 */
@Composable
internal fun AutosavePill(state: AutoSaveState, compact: Boolean = false) {
    val studio = LocalStudioColors.current
    val (dot, labelRes) = when (state) {
        AutoSaveState.SAVED -> MaterialTheme.colorScheme.primary to R.string.autosave_saved
        AutoSaveState.SAVING -> studio.warning to R.string.autosave_saving
        AutoSaveState.PENDING -> studio.warning to R.string.autosave_pending
        AutoSaveState.IDLE -> MaterialTheme.colorScheme.outline to R.string.autosave_idle
        // DEFECT #9: persistent error state — the pill turns error-red until saving succeeds.
        AutoSaveState.ERROR -> MaterialTheme.colorScheme.error to R.string.autosave_error
    }
    val description = stringResource(labelRes)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(5.dp),
        modifier = if (compact) {
            Modifier
        } else {
            Modifier
                .clip(RoundedCornerShape(6.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                .padding(horizontal = 6.dp, vertical = 3.dp)
        },
    ) {
        Box(
            Modifier
                .size(6.dp)
                .semantics { contentDescription = description }
                .clip(CircleShape)
                .background(dot),
        )
        // The word is always shown in the compact form (it sits in otherwise empty space); the
        // pill form spells the state out only when it needs attention.
        if (compact || state == AutoSaveState.ERROR) {
            Text(
                stringResource(labelRes),
                style = MaterialTheme.typography.labelSmall,
                color = if (state == AutoSaveState.ERROR) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * ONE prioritized floating status pill over the preview: error (dismissible) > preview error >
 * pressure warnings > importing > audio capping.
 */
@Composable
internal fun EditorStatusBanner(
    errorMessage: String?,
    previewError: String?,
    previewPerf: String? = null,
    audioCappedCount: Int,
    memoryPressure: Boolean,
    thermalPressure: Boolean,
    onDismissError: () -> Unit,
    importing: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val studio = LocalStudioColors.current
    val message: String?
    val isError: Boolean
    var dismissible = false
    when {
        errorMessage != null -> {
            message = errorMessage
            isError = true
            dismissible = true
        }
        previewError != null -> {
            message = previewError
            isError = true
        }
        memoryPressure || thermalPressure -> {
            val lowMemoryLabel = stringResource(R.string.low_memory)
            val warmLabel = stringResource(R.string.device_warm)
            message = buildString {
                if (memoryPressure) append(lowMemoryLabel)
                if (memoryPressure && thermalPressure) append(" · ")
                if (thermalPressure) append(warmLabel)
            }
            isError = false
        }
        // Playback telemetry (FPS) is informational, never a red error (M20).
        previewPerf != null -> {
            message = previewPerf
            isError = false
        }
        // NON-BLOCKING IMPORT PILL (Phase 4): a media import / freeze-frame extraction on an
        // ALREADY-LOADED project used to give zero feedback — the pill says what is happening
        // while the editor stays fully usable.
        importing -> {
            message = stringResource(R.string.importing)
            isError = false
        }
        audioCappedCount > 0 -> {
            message = stringResource(R.string.preview_audio_capped, audioCappedCount)
            isError = false
        }
        else -> {
            message = null
            isError = false
        }
    }
    if (message == null) return
    val kind = when {
        isError -> CfNoticeKind.ERROR
        memoryPressure || thermalPressure -> CfNoticeKind.WARNING
        else -> CfNoticeKind.INFO
    }
    CfStatusPill(
        text = message,
        kind = kind,
        modifier = modifier,
        onDismiss = if (dismissible) onDismissError else null,
        dismissLabel = stringResource(R.string.dismiss),
    )
}

/** Compact −1f / +1f step button; long-press steps ±10 frames. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun FrameStepButton(
    forward: Boolean,
    onStep: (Int) -> Unit,
) {
    val description = stringResource(
        if (forward) R.string.next_frame_step else R.string.previous_frame_step,
    )
    Box(
        modifier = Modifier
            // A11y: the old fixed 36.dp box sat below Android's 48dp minimum touch target;
            // sizeIn keeps the compact glyph while guaranteeing the hit box.
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .clip(RoundedCornerShape(6.dp))
            .combinedClickable(
                onClick = { onStep(if (forward) 1 else -1) },
                onLongClick = { onStep(if (forward) 10 else -10) },
            )
            // A11y: the chevron+"1f" glyph was unlabelled — TalkBack now announces the
            // direction and the long-press 10-frame shortcut.
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (!forward) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
            }
            Text(
                "1f",
                style = TimecodeMicro,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (forward) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowForward,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

/**
 * Compact 32dp transport icon button (zoom group / fullscreen). The VISUAL is 32dp but M3
 * IconButton enforces the 48dp minimum touch target around it; [contentDescription] is applied
 * as real semantics (it was accepted and silently dropped — TalkBack read nothing).
 */
@Composable
internal fun TransportIconButton(
    onClick: () -> Unit,
    contentDescription: String,
    content: @Composable () -> Unit,
) {
    IconButton(
        onClick = onClick,
        modifier = Modifier
            // A11y: the old fixed 32.dp shrank the hit box below the 48dp minimum touch
            // target; sizeIn keeps the 18dp icon visually compact while restoring it.
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .semantics { this.contentDescription = contentDescription },
    ) {
        content()
    }
}

// Small pure helpers

internal object Tools {
    const val TRIM = "trim"
    const val CROP = "crop"
    const val DRAW = "draw"
    const val STICKER = "sticker"
    const val ROTATE = "rotate"
    const val SPEED = "speed"
    const val TEXT = "text"
    const val AUDIO = "audio"
    const val EFFECTS = "effects"
    const val TRANSITIONS = "transitions"
    const val CANVAS = "canvas"
    const val KEYFRAMES = "keyframes"
    const val TRANSFORM = "transform"
    const val LAYERS = "layers"
    const val MEDIA = "media"
    const val SUBTITLES = "subtitles"
    const val TRACKS = "tracks"
}
