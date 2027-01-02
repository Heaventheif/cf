package app.clipforge.core.model.export

import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.timeline.Fps

/**
 * AutoFPS: the DETERMINISTIC export frame-rate policy. A manual FPS choice wins (validated by
 * the caller against the encoder; manual selection is never silently replaced by this
 * resolver).
 *
 * Pure model math (moved from :media so every module — :data summaries, :feature UI,
 * :media engines — resolves the SAME fps without a :media dependency).
 */
object AutoFPS {

    /** Manual FPS options offered by the UI (12..60, integer rates). */
    val MANUAL_OPTIONS = listOf(12, 15, 20, 24, 25, 30, 50, 60)

    const val DEFAULT_FPS = 30

    data class Decision(
        val fps: Fps,
        /** Human-readable explanation shown next to "FPS: Auto". */
        val reason: String,
        /** True when no video source informed the choice (fallback). */
        val fallback: Boolean = false,
    )

    /** Resolves the export FPS for [project] under the Auto policy. */
    fun resolve(project: EditorProject): Decision {
        val videosById = project.mediaSources.videos.associateBy { it.id }
        data class Group(var weightUs: Long = 0L, var firstTrack: Int = Int.MAX_VALUE,
                         var firstStart: Long = Long.MAX_VALUE, var firstId: String = "")

        // 1. Weight every visible video-track clip's timeline duration into its source's rational-FPS
        // group (29.97 is a REAL group of its own now — instead of snapping into the 30
        // bucket).
        val groups = HashMap<Fps, Group>()
        project.timeline.videoTracks
            .filter { !it.hidden }
            .forEachIndexed { trackIndex, track ->
                // Disabled clips are skipped by preview and export — they must not vote
                // for the project's frame rate either.
                track.clips.filter { it.enabled }.forEach { clip ->
                    val src = videosById[clip.sourceRef] ?: return@forEach
                    val fps = src.fps
                    if (fps < 1.0 || fps > 240.0) return@forEach   // unreliable probe
                    val rate = rationalOf(fps)
                    val g = groups.getOrPut(rate) { Group() }
                    g.weightUs += clip.durationOnTimelineUs
                    if (trackIndex < g.firstTrack ||
                        (trackIndex == g.firstTrack && clip.timelineStartUs < g.firstStart)
                    ) {
                        g.firstTrack = trackIndex
                        g.firstStart = clip.timelineStartUs
                        g.firstId = src.id
                    }
                }
            }

        if (groups.isEmpty()) {
            return Decision(
                Fps.of(DEFAULT_FPS),
                "No video clips with a usable frame rate — defaulting to $DEFAULT_FPS fps.",
                fallback = true,
            )
        }

        // 2. Dominant group by weight; deterministic tie-breaks.
        val winner = groups.entries
            .sortedWith(
                compareByDescending<Map.Entry<Fps, Group>> { it.value.weightUs }
                    .thenBy { it.value.firstTrack }
                    .thenBy { it.value.firstStart }
                    .thenBy { it.value.firstId }
            )
            .first()

        val seconds = winner.value.weightUs / 1_000_000.0
        return Decision(
            winner.key,
            "Dominant source rate ${winner.key.display} fps " +
                "(%.1f s of video at this rate).".format(seconds),
        )
    }

    /**
     * The exact rational rate for a probed double FPS: NTSC rates keep their 1001-denominator
     * form; integer rates stay integers. Alias of [Fps.fromProbed] / [FrameTimeMath.rational].
     */
    fun rationalOf(fps: Double): Fps = Fps.fromProbed(fps)

    /**
     * Validates [requested] against a device frame-rate bound: returns the nearest supported rate
     * (deterministic: the closest, ties to the LOWER rate) or null when the bound is unknown (no
     * validation possible).
     */
    fun validateAgainstEncoder(requested: Int, maxSupportedFps: Int?): Int? {
        if (maxSupportedFps == null) return requested
        if (maxSupportedFps <= 0) return null
        return requested.coerceAtMost(maxSupportedFps).coerceAtLeast(1)
    }
}
