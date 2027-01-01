package app.clipforge.media.preview

import android.view.Surface
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.settings.AppSettings
import app.clipforge.core.model.rendering.TransientOverride
import app.clipforge.media.preview.core.PreviewTuning
import app.clipforge.media.preview.core.QualityGovernor
import kotlinx.coroutines.flow.StateFlow

/** Everything the editor UI may want to show about the preview. */
data class PreviewState(
    val isPlaying: Boolean = false,
    /** Play was pressed and the first frame/audio are still being prepared (show a spinner, not a freeze). */
    val isStarting: Boolean = false,
    /** The decoder budget forced some layers off in preview ("preview simplified; export is unaffected"). */
    val degraded: Boolean = false,
    val quality: QualityGovernor.Quality = QualityGovernor.Quality.FULL,
    val presentedFrames: Long = 0,
    val droppedFrames: Long = 0,
    val audioUnderrunFrames: Long = 0,
    /** Audio clips omitted by the feeder budget. */
    val audioCappedCount: Int = 0,
    /**
     * Source refs the project points at but that no longer exist (surfaced, never dropped
     * silently).
     */
    val missingSources: List<String> = emptyList(),
    /** Non-fatal problem (a clip failed to decode, an audio source failed…). Never silent. */
    val error: String? = null,
    /** One-line performance summary refreshed ~1/s while playing. */
    val perf: String? = null,
)

/**
 * The editor talks to the preview ONLY through this interface (the swap-ability the skill asks
 * for). All methods are thread-safe and non-blocking except [detachSurface] (bounded wait: a
 * SurfaceView requires the surface to be unused when surfaceDestroyed returns).
 */
interface PreviewController {
    val state: StateFlow<PreviewState>

    /** Playhead in TIMELINE microseconds, updated for every presented frame. */
    val positionUs: StateFlow<Long>

    fun attachSurface(surface: Surface)
    fun detachSurface()

    /**
     * Non-destructive: swaps the timeline in place. EGL, the surface, the OES sources and every
     * decoder whose clip is unchanged stay alive — no black flash on edits.
     */
    fun setProject(project: EditorProject)

    /**
     * LIVE drag state, applied ON TOP of the project by the renderer (transform + effect
     * parameters) and the preview audio mixer (volume) while a finger drags a slider/handle.
     */
    fun setTransientOverride(override: TransientOverride?)

    /**
     * Chroma key eyedropper: the median colour of the selected clip's SOURCE picture (before any
     * effect) under the canvas point ([canvasX] right, [canvasY] down, 0..1). [onResult] runs on
     * the main thread with the ARGB colour, or null when the point misses the clip.
     */
    fun sampleKeyColor(clipId: String, canvasX: Float, canvasY: Float, onResult: (Int?) -> Unit) = Unit

    /** Automatic screen colour: the median of the clip's frame border (see [sampleKeyColor]). */
    fun sampleScreenColor(clipId: String, onResult: (Int?) -> Unit) = Unit

    fun play()
    fun pause()

    /**
     * P2.11: clears the sticky [PreviewState.error] (a transient decoder hiccup that already
     * resolved); applyProject resets it automatically on every project (re)load.
     */
    fun clearError()

    /** [precise]=false is for finger scrubbing (fast sync-frame seeks); true lands on the exact frame. */
    fun seekTo(us: Long, precise: Boolean = true)

    /** Exact frame step (pauses first). */
    fun stepFrames(frames: Int)

    fun setScrubbing(active: Boolean)
    fun onMemoryPressure(pressed: Boolean)

    /**
     * The [PreviewTuning] for the CURRENT user settings on THIS device: the pure
     * [PreviewTuning.from] decision table with the controller's cached device caps folded in.
     */
    fun tuningFor(
        previewQuality: AppSettings.PreviewQuality,
        performanceMode: AppSettings.PerformanceMode,
    ): PreviewTuning

    /**
     * Apply a [PreviewTuning] LIVE (the saved settings finally reach the engine; NO app restart):
     * sets the governor's base quality (render scale ceiling), the edit-time frame cap, the
     * decoder budget hard cap and the render long-side bound.
     */
    fun applyTuning(tuning: PreviewTuning)

    /**
     * EDIT-TIME frame cap (P0, device ANR report 12-02/03): the preview loop normally re-renders
     * on EVERY vsync of the panel (60/90/120 Hz) while an edit is in flight (every project change
     * invalidates), while the UI poll loop recomposes ~30×/s.
     */
    fun setEditTimeFrameCap(maxFps: Int?)

    /** Plain-text snapshot of clock/decoders/audio for bug reports (cheap; refreshed ~1/s while playing). */
    fun diagnostics(): String

    fun release()
}
