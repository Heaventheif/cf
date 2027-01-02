package app.clipforge.media.preview

import app.clipforge.core.model.project.EditorProject
import app.clipforge.media.export.AudioMixdown
import app.clipforge.media.preview.core.AudioSourceSpec
import app.clipforge.media.preview.core.ClipSpec
import app.clipforge.media.preview.core.PreviewTimeline
import app.clipforge.core.model.rendering.TransientOverride
import app.clipforge.core.model.timeline.TimelineRenderPlan

/** TimelineRenderPlan (shared with export) → the preview's indexed timeline. */
internal fun TimelineRenderPlan.toPreviewTimeline(): PreviewTimeline = PreviewTimeline(
    clips = segments.map {
        ClipSpec(it.clipId, it.uri, it.trackIndex, it.startUs, it.endUs, it.sourceInUs, it.sourceOutUs, it.speed)
    },
    durationUs = durationUs,
)

/**
 * The export's own audio contribution list (same mutes, fades, speed, video-embedded audio) →
 * preview audio sources.
 */
internal fun audioSourcesFor(
    project: EditorProject,
    plan: TimelineRenderPlan,
    override: TransientOverride? = null,
): List<PreviewAudioSource> {
    // Local copy first: `override.volume` is a cross-module property — no smart cast.
    val draggedVolume = override?.volume
    val effective = if (draggedVolume != null) {
        plan.withTransientVolume(override.clipId, draggedVolume.toDouble())
    } else plan
    return AudioMixdown.contributionsFor(project, effective).mapIndexed { i, c ->
        PreviewAudioSource(
            AudioSourceSpec(
                id = "$i:${c.uri.hashCode()}:${c.startUs}",
                startUs = c.startUs, durationUs = c.durationUs,
                sourceInUs = c.sourceInUs, speed = c.speed, volume = c.volume,
                fadeInUs = c.fadeInUs, fadeOutUs = c.fadeOutUs, fadeShape = c.fadeShape,
                volumeKeyframes = c.volumeKeyframes,
                dspEffects = c.dspEffects,
            ),
            c.uri,
        )
    }
}

/**
 * Preview frame rate — the SAME [AutoFPS.resolve]
 * decision the PlaybackCoordinator and the export path use (dominant source rate,
 * duration-weighted), so FramePacer, the timecode frame counters and the encoder share ONE
 * rational rate (29.97 stays 30000/1001 — never snapped to 30).
 */
internal fun previewFrameRate(project: EditorProject): Pair<Int, Int> {
    val fps = app.clipforge.core.model.export.AutoFPS.resolve(project).fps
    return fps.num to fps.den
}

/**
 * The dragged clip's volume replaced in an IN-MEMORY copy of the render plan — never stored,
 * never serialized, never in the history; consumed only to rebuild the preview mixer's gain
 * specs during the drag.
 */
private fun TimelineRenderPlan.withTransientVolume(clipId: String, volume: Double): TimelineRenderPlan = copy(
    segments = segments.map { seg ->
        if (seg.clipId == clipId) seg.copy(volume = volume) else seg
    },
    voices = voices.map { v ->
        if (v.clipId == clipId) v.copy(clip = v.clip.copy(volume = volume)) else v
    },
)
