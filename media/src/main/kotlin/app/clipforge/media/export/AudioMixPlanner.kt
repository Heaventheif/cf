package app.clipforge.media.export

import app.clipforge.core.model.project.AudioSource
import app.clipforge.core.model.project.Clip
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.VideoSource
import app.clipforge.core.model.timeline.TimelineRenderPlan
import app.clipforge.media.audio.AudioEffectBinding

/**
 * Builds the audio mix plan (one [AudioMixdown.Contribution] per audible source) from a
 * project and its render plan: video clip audio, detached audio and music tracks.
 */
internal object AudioMixPlanner {

    /**
     * Semantics video clips' own audio: volume 0 (or null) skips; `required` is the probed
     * hasAudio flag (a video without audio is LEGITIMATE and skips silently — a video that
     * promised audio and lost its track FAILS);
     */
    fun contributionsFor(project: EditorProject, plan: TimelineRenderPlan): List<AudioMixdown.Contribution> {
        val videoSources = project.mediaSources.videos.associateBy { it.id }
        val audioSources = project.mediaSources.audio.associateBy { it.id }
        val clipById: Map<String, Clip> = (project.timeline.videoTracks + project.timeline.audioTracks)
            .flatMap { it.clips }
            .associateBy { it.id }
        val out = mutableListOf<AudioMixdown.Contribution>()

        plan.segments.forEach { seg ->
            val volume = seg.volume ?: 1.0
            if (volume <= 0.0) return@forEach
            // A video clip's own audio carries the clip's AUDIO effects (video effects are
            // filtered out by the shared resolver).
            val clip = clipById[seg.clipId]
            val src = clip?.sourceRef?.let { videoSources[it] }
            out += AudioMixdown.Contribution(
                uri = seg.uri,
                sourceInUs = seg.sourceInUs, sourceOutUs = seg.sourceOutUs,
                startUs = seg.startUs, durationUs = seg.endUs - seg.startUs,
                speed = seg.speed, volume = volume,
                required = src?.hasAudio == true,
                label = src?.displayName ?: seg.uri,
                dspEffects = clip?.let { AudioEffectBinding.effectsFor(project, it) } ?: emptyList(),
            )
        }

        plan.voices.forEach { v ->
            if (v.trackMuted || v.clip.muted) return@forEach
            if (v.clip.volume <= 0.0) return@forEach
            val start = v.startUs
            val duration = minOf(v.clip.durationOnTimelineUs, plan.durationUs - start)
            if (duration <= 0L) return@forEach
            val label = when (
                val src = audioSources[v.clip.sourceRef] ?: videoSources[v.clip.sourceRef]
            ) {
                is AudioSource -> src.displayName
                is VideoSource -> src.displayName
                else -> v.uri
            }
            out += AudioMixdown.Contribution(
                uri = v.uri,
                sourceInUs = v.sourceInUs, sourceOutUs = v.sourceOutUs,
                startUs = start, durationUs = duration,
                speed = v.speed, volume = v.clip.volume,
                fadeInUs = v.clip.fadeInUs, fadeOutUs = v.clip.fadeOutUs, fadeShape = v.clip.fadeShape,
                volumeKeyframes = v.clip.volumeKeyframes,
                required = true,            // explicitly placed audio is always required
                label = label,
                dspEffects = AudioEffectBinding.effectsFor(project, v.clip),
            )
        }
        return out
    }

    /**
     * validation: true when the timeline is EXPECTED to produce an audio track in the export.
     * Required contributions either produce audio or already failed the mixdown.
     */
    fun expectsAudio(project: EditorProject, plan: TimelineRenderPlan): Boolean =
        contributionsFor(project, plan).any { it.required }
}
