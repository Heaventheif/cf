package app.clipforge.core.model.command

import app.clipforge.core.model.project.AudioClip
import app.clipforge.core.model.project.AudioTrack
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.audio.AutoDuck

/** Sets volume (0..2) for an audio clip or the detached-audio volume of a video clip. */
data class SetVolumeCommand(
    val clipId: String,
    val volume: Double,
    /** Opt-in: pass "volume-$clipId" from a per-frame slider path so one gesture = one undo step. */
    override val coalesceKey: String? = null,
) : EditingCommand {

    override val description = "volume $volume on $clipId"
    private var previousAudio: Double? = null
    private var previousVideo: Double? = null
    private var sawVideoClip = false

    override fun execute(project: EditorProject): EditorProject {
        val clamped = volume.coerceIn(0.0, 2.0)
        return project.copy(timeline = project.timeline.copy(
            audioTracks = project.timeline.audioTracks.map { t ->
                t.copy(clips = t.clips.map { c ->
                    if (c.id == clipId) {
                        previousAudio = c.volume
                        c.copy(volume = clamped)
                    } else c
                })
            },
            videoTracks = project.timeline.videoTracks.map { t ->
                t.copy(clips = t.clips.map { c ->
                    if (c.id == clipId) {
                        // VideoClip.volume is Double? where null = "follow video" (the DEFAULT).
                        sawVideoClip = true
                        previousVideo = c.volume
                        c.copy(volume = clamped)
                    } else c
                })
            },
        ))
    }

    override fun undo(project: EditorProject): EditorProject {
        val restoreAudio = previousAudio
        val restoreVideo = previousVideo
        if (restoreAudio == null && !sawVideoClip) return project
        return project.copy(timeline = project.timeline.copy(
            audioTracks = project.timeline.audioTracks.map { t ->
                t.copy(clips = t.clips.map { c ->
                    if (c.id == clipId && restoreAudio != null) c.copy(volume = restoreAudio) else c
                })
            },
            videoTracks = project.timeline.videoTracks.map { t ->
                t.copy(clips = t.clips.map { c ->
                    if (c.id == clipId && sawVideoClip) {
                        c.copy(volume = restoreVideo)
                    } else c
                })
            },
        ))
    }
}


/**
 * P4.18: sets an AudioClip's own `muted` flag (distinct from the TRACK-level mute — the clip
 * flag survives lane moves and is honored by AudioMixdown and AutoDuck; the track flag mutes
 * the whole lane). Snapshot-undo, in-place track update.
 */
data class SetAudioClipMutedCommand(
    val clipId: String,
    val muted: Boolean,
) : EditingCommand {

    override val description = "mute audio clip $clipId: $muted"
    private var previous: Boolean? = null

    override fun execute(project: EditorProject): EditorProject = project.copy(
        timeline = project.timeline.copy(
            audioTracks = project.timeline.audioTracks.map { t ->
                t.copy(clips = t.clips.map { c ->
                    if (c.id == clipId) {
                        previous = c.muted
                        c.copy(muted = muted)
                    } else c
                })
            },
        ),
    )

    override fun undo(project: EditorProject): EditorProject {
        val prev = previous ?: return project
        return project.copy(
            timeline = project.timeline.copy(
                audioTracks = project.timeline.audioTracks.map { t ->
                    t.copy(clips = t.clips.map { c ->
                        if (c.id == clipId) c.copy(muted = prev) else c
                    })
                },
            ),
        )
    }
}
/** Fade in/out for an audio clip. Durations are clamped to the clip length (0..duration). */
data class SetFadeCommand(
    val clipId: String,
    val fadeInUs: Long? = null,
    val fadeOutUs: Long? = null,
    /** Opt-in per-frame coalescing; use a key that names the field(s) set (e.g. "fade-in-$clipId"),
     *  because a merged redo re-executes only the LAST command. */
    override val coalesceKey: String? = null,
) : EditingCommand {

    override val description = "fade on $clipId"
    private var prevIn: Long? = null
    private var prevOut: Long? = null

    override fun execute(project: EditorProject): EditorProject {
        return project.copy(timeline = project.timeline.copy(
            audioTracks = project.timeline.audioTracks.map { t ->
                t.copy(clips = t.clips.map { c ->
                    if (c.id == clipId) {
                        prevIn = c.fadeInUs; prevOut = c.fadeOutUs
                        // A fade longer than the clip would keep the gain ramp below 1 for the whole clip and never
                        // reach full volume — clamp to the clip's timeline length.
                        val maxFade = c.durationOnTimelineUs.coerceAtLeast(0L)
                        c.copy(
                            fadeInUs = (fadeInUs ?: c.fadeInUs).coerceIn(0L, maxFade),
                            fadeOutUs = (fadeOutUs ?: c.fadeOutUs).coerceIn(0L, maxFade),
                        )
                    } else c
                })
            }
        ))
    }

    override fun undo(project: EditorProject): EditorProject {
        val inUs = prevIn; val outUs = prevOut
        if (inUs == null && outUs == null) return project
        return SetFadeCommand(clipId, inUs, outUs).execute(project)
    }
}

/** Mutes an audio track (track-level mute). */
data class MuteTrackCommand(val trackId: String) : EditingCommand {
    override val description = "mute track $trackId"
    private var prevMuted: Boolean? = null

    override fun execute(project: EditorProject): EditorProject = project.copy(
        timeline = project.timeline.copy(
            audioTracks = project.timeline.audioTracks.map { t ->
                if (t.id == trackId) {
                    prevMuted = t.muted
                    t.copy(muted = !t.muted)
                } else t
            }
        )
    )

    override fun undo(project: EditorProject): EditorProject =
        prevMuted?.let { muted ->
            project.copy(timeline = project.timeline.copy(
                audioTracks = project.timeline.audioTracks.map { t ->
                    if (t.id == trackId) t.copy(muted = muted) else t
                }
            ))
        } ?: project
}

/**
 * Sets the WHOLE VOLUME-keyframe list of an audio clip. Keyframes must be VOLUME keyframes
 * with CLIP-LOCAL times; they are stored sorted by time.
 */
data class SetVolumeKeyframesCommand(
    val clipId: String,
    val keyframes: List<app.clipforge.core.model.project.Keyframe>?,
) : EditingCommand {

    override val description =
        "volume keyframes (${keyframes?.size ?: 0}) on $clipId"
    private var prevKeyframes: List<app.clipforge.core.model.project.Keyframe>? = null
    private var sawClip = false

    override fun execute(project: EditorProject): EditorProject = project.copy(
        timeline = project.timeline.copy(
            audioTracks = project.timeline.audioTracks.map { t ->
                t.copy(clips = t.clips.map { c ->
                    if (c.id != clipId) c
                    else {
                        sawClip = true
                        prevKeyframes = c.volumeKeyframes
                        val normalized = keyframes
                            ?.filter { it.property == app.clipforge.core.model.project.Keyframe.KeyframeProperty.VOLUME }
                            ?.sortedBy { it.timeUs }
                            ?.takeIf { it.isNotEmpty() }
                        c.copy(volumeKeyframes = normalized)
                    }
                })
            },
        )
    )

    override fun undo(project: EditorProject): EditorProject {
        if (!sawClip) return project
        val restore = prevKeyframes
        return project.copy(timeline = project.timeline.copy(
            audioTracks = project.timeline.audioTracks.map { t ->
                t.copy(clips = t.clips.map { c ->
                    if (c.id == clipId) c.copy(volumeKeyframes = restore) else c
                })
            },
        ))
    }
}

/**
 * Detach Audio: extracts the audio of a video clip into an independent audio clip on a
 * dedicated track, keeping sync (same timelineStart + source range).
 */
data class DetachAudioCommand(val videoClipId: String) : EditingCommand {

    override val description = "detach audio from $videoClipId"
    private var snapshot: EditorProject? = null

    override fun execute(project: EditorProject): EditorProject {
        snapshot = project
        val video = project.timeline.videoTracks
            .flatMap { it.clips }
            .firstOrNull { it.id == videoClipId } ?: return project
        val source = project.mediaSources.videos.firstOrNull { it.id == video.sourceRef }
            ?: return project   // no source info → cannot detach
        // M4: a silent video source has no audio to detach — refuse instead of creating a
        // silent audio clip on the detached track (and muting the video for nothing).
        if (!source.hasAudio) return project

        // The clip's AUDIO effects ride its sound: they move to the detached audio clip (the
        // video clip keeps only its video effects), so detaching never silences an effect.
        val audioEffectIds = video.effectIds.filter { id ->
            project.effects.any {
                it.id == id && app.clipforge.core.model.audio.AudioEffectSchema.isKnown(it.typeId)
            }
        }
        val audioClip = AudioClip(
            id = "audio-from-$videoClipId",
            trackId = DETACHED_TRACK_ID,
            sourceRef = video.sourceRef,
            sourceInUs = video.sourceInUs,
            sourceOutUs = video.sourceOutUs,
            timelineStartUs = video.timelineStartUs,
            speed = video.speed,
            effectIds = audioEffectIds,
        )
        val detachedTrack = project.timeline.audioTracks
            .firstOrNull { it.id == DETACHED_TRACK_ID }
            ?.let { it.copy(clips = (it.clips.filter { c -> c.id != audioClip.id } + audioClip).sortedBy { c -> c.timelineStartUs }) }
            ?: AudioTrack(id = DETACHED_TRACK_ID, name = "Detached Audio", clips = listOf(audioClip))

        return project.copy(timeline = project.timeline.copy(
            videoTracks = project.timeline.videoTracks.map { t ->
                t.copy(clips = t.clips.map { c ->
                    if (c.id == videoClipId) {
                        c.copy(volume = 0.0, effectIds = c.effectIds - audioEffectIds)
                    } else c
                })
            },
            // P3.12: an EXISTING detached track is updated IN PLACE (lane order preserved);
            // the FIRST detach (no track yet) appends it at the end.
            audioTracks = if (project.timeline.audioTracks.any { it.id == DETACHED_TRACK_ID }) {
                project.timeline.audioTracks.map { if (it.id == DETACHED_TRACK_ID) detachedTrack else it }
            } else {
                project.timeline.audioTracks + detachedTrack
            },
        ))
    }

    override fun undo(project: EditorProject): EditorProject {
        return project.restoreFrom(snapshot ?: return project)
    }

    companion object {
        const val DETACHED_TRACK_ID = "audio-detached"
    }
}
