package app.clipforge.core.model.command

import app.clipforge.core.model.animation.ClipKeyframes
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.Keyframe
import app.clipforge.core.model.project.Timeline
import app.clipforge.core.model.project.Transform

/**
 * Edits an existing keyframe in place: value and/or time may change (spec §5.2: "edit keyframe
 * values", "move keyframes in time"). Undo restores the previous keyframe exactly.
 */
data class UpdateKeyframeCommand(
    val clipId: String,
    val old: Keyframe,
    val new: Keyframe,
) : EditingCommand {

    override val description =
        "edit keyframe ${new.property} at ${new.timeUs / 1000}ms"
    private var replaced: Keyframe? = null

    override fun execute(project: EditorProject): EditorProject {
        replaced = SplitClipCommand.findClip(project, clipId)
            ?.let { ClipKeyframes.of(it).firstOrNull { k -> k == old } }
        return project.copy(
            timeline = KeyframeTracks.patched(project.timeline, clipId) { stored ->
                (stored.filter { it != old } + new).sortedBy { it.timeUs }
            },
        )
    }

    override fun undo(project: EditorProject): EditorProject {
        val prev = replaced
        return project.copy(
            timeline = KeyframeTracks.patched(project.timeline, clipId) { stored ->
                (stored.filter { it != new } + listOfNotNull(prev)).sortedBy { it.timeUs }
            },
        )
    }
}

/** Sets a clip's STATIC transform (spec §5.1: position/scale/rotation/opacity). */
data class SetTransformCommand(
    val clipId: String,
    val transform: Transform,
) : EditingCommand {

    override val description = "set transform on $clipId"
    private var prev: Transform? = null

    private fun <T : app.clipforge.core.model.project.Clip> withTransform(
        clips: List<T>,
        update: (T, Transform) -> T,
    ): List<T> = clips.map {
        if (it.id != clipId) it
        else { prev = it.transform; update(it, transform) }
    }

    override fun execute(project: EditorProject): EditorProject {
        val timeline = project.timeline.copy(
            videoTracks = project.timeline.videoTracks.map { t ->
                t.copy(clips = withTransform(t.clips) { c, x -> c.copy(transform = x) })
            },
            overlayTracks = project.timeline.overlayTracks.map { t ->
                t.copy(clips = withTransform(t.clips) { c, x -> c.copy(transform = x) })
            },
            textTracks = project.timeline.textTracks.map { t ->
                t.copy(clips = withTransform(t.clips) { c, x -> c.copy(transform = x) })
            },
            subtitleTracks = project.timeline.subtitleTracks.map { t ->
                t.copy(clips = withTransform(t.clips) { c, x -> c.copy(transform = x) })
            },
        )
        return project.copy(timeline = timeline)
    }

    override fun undo(project: EditorProject): EditorProject {
        val old = prev ?: return project
        return SetTransformCommand(clipId, old).let { cmd ->
            cmd.prev = old
            cmd.execute(project)
        }
    }
}

/**
 * Sets the duration of an existing transition record (spec §10: "allow duration editing"). The
 * clip references are untouched — only the record changes, so preview and export both pick it
 * up.
 */
data class SetTransitionDurationCommand(
    val transitionId: String,
    val durationUs: Long,
) : EditingCommand {

    override val description = "transition duration ${durationUs / 1000}ms"
    private var prevDuration: Long? = null

    override fun execute(project: EditorProject): EditorProject = project.copy(
        transitions = project.transitions.map {
            if (it.id != transitionId) it
            else it.also { t -> prevDuration = t.durationUs }.copy(durationUs = durationUs)
        },
    )

    override fun undo(project: EditorProject): EditorProject {
        val old = prevDuration ?: return project
        return project.copy(
            transitions = project.transitions.map {
                if (it.id != transitionId) it else it.copy(durationUs = old)
            },
        )
    }
}

/**
 * Adds or updates a keyframe on a clip's transform animation. */
data class AddKeyframeCommand(
    val clipId: String,
    val keyframe: Keyframe,
) : EditingCommand {

    override val description = "keyframe ${keyframe.property} at ${keyframe.timeUs / 1000}ms"
    private var replaced: Keyframe? = null

    override fun execute(project: EditorProject): EditorProject {
        // Replace an existing keyframe at the same time+property.
        replaced = SplitClipCommand.findClip(project, clipId)?.let { c ->
            ClipKeyframes.of(c).firstOrNull { it.property == keyframe.property && it.timeUs == keyframe.timeUs }
        }
        return project.copy(
            timeline = KeyframeTracks.patched(project.timeline, clipId) { stored ->
                (stored.filter { !(it.property == keyframe.property && it.timeUs == keyframe.timeUs) } + keyframe)
                    .sortedBy { it.timeUs }
            },
        )
    }

    override fun undo(project: EditorProject): EditorProject {
        val prev = replaced
        return project.copy(
            timeline = KeyframeTracks.patched(project.timeline, clipId) { stored ->
                (stored.filter { !(it.property == keyframe.property && it.timeUs == keyframe.timeUs) } +
                    listOfNotNull(prev)).sortedBy { it.timeUs }
            },
        )
    }
}

/** Removes a keyframe. */
data class RemoveKeyframeCommand(
    val clipId: String,
    val keyframe: Keyframe,
) : EditingCommand {

    override val description = "remove keyframe ${keyframe.property}"

    override fun execute(project: EditorProject): EditorProject = project.copy(
        timeline = KeyframeTracks.patched(project.timeline, clipId) { it - keyframe },
    )

    override fun undo(project: EditorProject): EditorProject =
        AddKeyframeCommand(clipId, keyframe).execute(project)
}

/**
 * Rewrites the transform keyframes of the clip [clipId] on the two track types that carry them —
 * video tracks (video and still clips) and overlay tracks (PiP images). Every other clip, and a
 * [clipId] that matches nothing, is returned as is.
 */
private object KeyframeTracks {
    fun patched(
        timeline: Timeline,
        clipId: String,
        edit: (List<Keyframe>) -> List<Keyframe>,
    ): Timeline = timeline.copy(
        videoTracks = timeline.videoTracks.map { t ->
            t.copy(
                clips = t.clips.map { c ->
                    if (c.id == clipId) c.copy(keyframes = edit(c.keyframes.orEmpty())) else c
                },
            )
        },
        overlayTracks = timeline.overlayTracks.map { t ->
            t.copy(
                clips = t.clips.map { c ->
                    if (c.id == clipId) c.copy(keyframes = edit(c.keyframes.orEmpty())) else c
                },
            )
        },
    )
}

/** Adds or replaces a transition on a clip boundary (in or out). */
data class SetTransitionCommand(
    val clipId: String,
    val transition: app.clipforge.core.model.project.TransitionInstance?,
    val isIncoming: Boolean,   // true = transitionIn, false = transitionOut
) : EditingCommand {

    override val description =
        "transition ${transition?.typeId ?: "(none)"} on $clipId"
    private var previousTransition: app.clipforge.core.model.project.TransitionInstance? = null

    // P2.7: transitions live on BOTH video and overlay (image-layer) clips — every videoTracks
    // pass below has its overlayTracks twin, and the lookup/otherUsers scans cover overlay clips.
    private fun allBoundaryClips(project: EditorProject): List<app.clipforge.core.model.project.Clip> =
        project.timeline.videoTracks.flatMap { it.clips } +
            project.timeline.overlayTracks.flatMap { it.clips }

    override fun execute(project: EditorProject): EditorProject {
        // Purge legacy empty records ("", "") left by the pre-fix removal path.
        val cleanedTransitions = project.transitions.filter { !(it.id.isBlank() && it.typeId.isBlank()) }

        return if (transition != null) {
            // The record the clip's edge PREVIOUSLY pointed at (null when there was none).
            val oldId = allBoundaryClips(project)
                .firstOrNull { it.id == clipId }
                ?.let { if (isIncoming) it.transitionInId else it.transitionOutId }
            previousTransition = project.transitions.firstOrNull { it.id == oldId }
            // REPLACE must not orphan the OLD record: the removal branch below deletes a
            // record nobody references anymore — the replace branch used to skip that, so
            // every replaced transition left a dead TransitionInstance in project.transitions
            // forever. Same "otherUsers == 0" rule: the old record survives only while
            // ANOTHER clip still references it (and never when it IS the new one).
            val otherUsers = oldId?.takeIf { it != transition.id }?.let { id ->
                allBoundaryClips(project)
                    .count { c -> c.id != clipId && (c.transitionInId == id || c.transitionOutId == id) }
            } ?: 0
            val cleanedReplace = if (oldId != null && oldId != transition.id && otherUsers == 0) {
                cleanedTransitions.filter { it.id != oldId }
            } else cleanedTransitions
            project.copy(
                transitions = (cleanedReplace.filter { it.id != transition.id }) + transition,
                timeline = project.timeline.copy(
                    videoTracks = project.timeline.videoTracks.map { t ->
                        t.copy(clips = t.clips.map { c ->
                            if (c.id == clipId) {
                                if (isIncoming) c.copy(transitionInId = transition.id)
                                else c.copy(transitionOutId = transition.id)
                            } else c
                        })
                    },
                    overlayTracks = project.timeline.overlayTracks.map { t ->
                        t.copy(clips = t.clips.map { c ->
                            if (c.id == clipId) {
                                if (isIncoming) c.copy(transitionInId = transition.id)
                                else c.copy(transitionOutId = transition.id)
                            } else c
                        })
                    },
                ),
            )
        } else {
            val oldId = allBoundaryClips(project)
                .firstOrNull { it.id == clipId }
                ?.let { if (isIncoming) it.transitionInId else it.transitionOutId }
            previousTransition = project.transitions.firstOrNull { it.id == oldId }
            // Delete the record only when NO other clip still references it.
            val otherUsers = oldId?.let { id ->
                allBoundaryClips(project)
                    .count { c -> c.id != clipId && (c.transitionInId == id || c.transitionOutId == id) }
            } ?: 0
            val kept = if (oldId != null && otherUsers == 0) {
                cleanedTransitions.filter { it.id != oldId }
            } else cleanedTransitions
            project.copy(
                transitions = kept,
                timeline = project.timeline.copy(
                    videoTracks = project.timeline.videoTracks.map { t ->
                        t.copy(clips = t.clips.map { c ->
                            if (c.id == clipId) {
                                if (isIncoming) c.copy(transitionInId = null)
                                else c.copy(transitionOutId = null)
                            } else c
                        })
                    },
                    overlayTracks = project.timeline.overlayTracks.map { t ->
                        t.copy(clips = t.clips.map { c ->
                            if (c.id == clipId) {
                                if (isIncoming) c.copy(transitionInId = null)
                                else c.copy(transitionOutId = null)
                            } else c
                        })
                    },
                )
            )
        }
    }

    override fun undo(project: EditorProject): EditorProject {
        val old = previousTransition
        return if (old != null) {
            SetTransitionCommand(clipId, old, isIncoming).execute(project)
        } else {
            // There was no transition before: clear the reference AND drop the record this command added
            // (unless another clip still uses it) — an execute/undo pair must restore the project exactly.
            val addedId = transition?.id
            val otherUsers = addedId?.let { id ->
                allBoundaryClips(project)
                    .count { c -> c.id != clipId && (c.transitionInId == id || c.transitionOutId == id) }
            } ?: 0
            project.copy(
                transitions = if (addedId != null && otherUsers == 0) {
                    project.transitions.filter { it.id != addedId }
                } else project.transitions,
                timeline = project.timeline.copy(
                    videoTracks = project.timeline.videoTracks.map { t ->
                        t.copy(clips = t.clips.map { c ->
                            if (c.id == clipId) {
                                if (isIncoming) c.copy(transitionInId = null)
                                else c.copy(transitionOutId = null)
                            } else c
                        })
                    },
                    overlayTracks = project.timeline.overlayTracks.map { t ->
                        t.copy(clips = t.clips.map { c ->
                            if (c.id == clipId) {
                                if (isIncoming) c.copy(transitionInId = null)
                                else c.copy(transitionOutId = null)
                            } else c
                        })
                    },
                ),
            )
        }
    }
}
