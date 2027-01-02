package app.clipforge.core.model.command

import app.clipforge.core.model.project.EffectInstance
import app.clipforge.core.model.project.EditorProject

/**
 * Adds an effect to a clip (referenced by id) on every track kind that carries effects: video,
 * overlay and audio clips (audio effects attach to AudioClip.effectIds the same way).
 */
data class AddEffectCommand(
    val effect: EffectInstance,
    val clipId: String,
) : EditingCommand {

    override val description = "add effect ${effect.typeId} to $clipId"

    override fun execute(project: EditorProject): EditorProject = project.copy(
        effects = project.effects + effect,
        timeline = project.timeline.copy(
            videoTracks = project.timeline.videoTracks.map { t ->
                t.copy(clips = t.clips.map { c ->
                    if (c.id == clipId) c.copy(effectIds = c.effectIds + effect.id) else c
                })
            },
            overlayTracks = project.timeline.overlayTracks.map { t ->
                t.copy(clips = t.clips.map { c ->
                    if (c.id == clipId) c.copy(effectIds = c.effectIds + effect.id) else c
                })
            },
            audioTracks = project.timeline.audioTracks.map { t ->
                t.copy(clips = t.clips.map { c ->
                    if (c.id == clipId) c.copy(effectIds = c.effectIds + effect.id) else c
                })
            },
        )
    )

    override fun undo(project: EditorProject): EditorProject = project.copy(
        effects = project.effects.filter { it.id != effect.id },
        timeline = project.timeline.copy(
            videoTracks = project.timeline.videoTracks.map { t ->
                t.copy(clips = t.clips.map { c ->
                    if (c.id == clipId) c.copy(effectIds = c.effectIds - effect.id) else c
                })
            },
            overlayTracks = project.timeline.overlayTracks.map { t ->
                t.copy(clips = t.clips.map { c ->
                    if (c.id == clipId) c.copy(effectIds = c.effectIds - effect.id) else c
                })
            },
            audioTracks = project.timeline.audioTracks.map { t ->
                t.copy(clips = t.clips.map { c ->
                    if (c.id == clipId) c.copy(effectIds = c.effectIds - effect.id) else c
                })
            },
        )
    )
}

/** Removes an effect from a clip. */
data class RemoveEffectCommand(
    val effectId: String,
    val clipId: String,
) : EditingCommand {

    override val description = "remove effect $effectId"
    private var snapshot: EditorProject? = null

    override fun execute(project: EditorProject): EditorProject {
        snapshot = project
        val timeline = project.timeline.copy(
            videoTracks = project.timeline.videoTracks.map { t ->
                t.copy(clips = t.clips.map { c ->
                    if (c.id == clipId) c.copy(effectIds = c.effectIds - effectId) else c
                })
            },
            overlayTracks = project.timeline.overlayTracks.map { t ->
                t.copy(clips = t.clips.map { c ->
                    if (c.id == clipId) c.copy(effectIds = c.effectIds - effectId) else c
                })
            },
            audioTracks = project.timeline.audioTracks.map { t ->
                t.copy(clips = t.clips.map { c ->
                    if (c.id == clipId) c.copy(effectIds = c.effectIds - effectId) else c
                })
            },
        )
        // A shared EffectInstance still referenced by another clip must survive: removing
        // it unconditionally stripped the effect from every sibling clip too.
        val stillReferenced = timeline.allTracks.any { track ->
            track.clips.any { it.effectIds.contains(effectId) }
        }
        return project.copy(
            effects = if (stillReferenced) project.effects else project.effects.filter { it.id != effectId },
            timeline = timeline,
        )
    }

    override fun undo(project: EditorProject): EditorProject {
        return project.restoreFrom(snapshot ?: return project)
    }
}

/** Adjusts an effect parameter with coalescing (slider drag = one undo entry). */
data class SetEffectParameterCommand(
    val effectId: String,
    val parameterKey: String,
    val value: Double,
    override val coalesceKey: String = "fx-$effectId-$parameterKey",
) : EditingCommand {

    override val description = "set $parameterKey=$value on $effectId"
    // null = the key was ABSENT before this edit: undo must REMOVE it again,
    // not write 0.0 (0.0 is only correct for parameters defaulting to zero).
    private var previous: Double? = null
    private var wasAbsent = false

    override fun execute(project: EditorProject): EditorProject = project.copy(
        effects = project.effects.map { e ->
            if (e.id == effectId) {
                wasAbsent = !e.parameters.containsKey(parameterKey)
                previous = e.parameters[parameterKey]
                e.copy(parameters = e.parameters + (parameterKey to value))
            } else e
        }
    )

    override fun undo(project: EditorProject): EditorProject {
        if (!wasAbsent) {
            val old = previous ?: return project
            return SetEffectParameterCommand(effectId, parameterKey, old).execute(project)
        }
        return project.copy(
            effects = project.effects.map { e ->
                if (e.id == effectId) e.copy(parameters = e.parameters - parameterKey) else e
            }
        )
    }
}

/**
 * Enables/disables an effect instance: a disabled effect stays on the clip (so re-enabling
 * restores its parameters) but renders nothing.
 */
data class SetEffectEnabledCommand(
    val effectId: String,
    val enabled: Boolean,
) : EditingCommand {
    override val description = "${if (enabled) "enable" else "disable"} effect $effectId"
    private var previous: Boolean? = null

    override fun execute(project: EditorProject): EditorProject = project.copy(
        effects = project.effects.map { e ->
            if (e.id == effectId) {
                previous = e.enabled
                e.copy(enabled = enabled)
            } else e
        }
    )

    override fun undo(project: EditorProject): EditorProject {
        val old = previous ?: return project
        return SetEffectEnabledCommand(effectId, old).execute(project)
    }
}

/**
 * Moves an effect one slot up/down its clip's stack. Order matters: the chain applies in
 * sequence. No-op at the ends.
 */
data class ReorderEffectCommand(
    val effectId: String,
    val clipId: String,
    val up: Boolean,
) : EditingCommand {
    override val description = "move effect $effectId ${if (up) "up" else "down"}"
    private var snapshot: EditorProject? = null

    override fun execute(project: EditorProject): EditorProject {
        snapshot = project
        fun newIds(ids: List<String>): List<String> {
            val i = ids.indexOf(effectId)
            val j = if (up) i - 1 else i + 1
            if (i < 0 || j < 0 || j >= ids.size) return ids
            return ids.toMutableList().apply { set(i, ids[j]); set(j, effectId) }
        }
        return project.copy(timeline = project.timeline.copy(
            videoTracks = project.timeline.videoTracks.map { t ->
                t.copy(clips = t.clips.map { c -> if (c.id == clipId) c.copy(effectIds = newIds(c.effectIds)) else c })
            },
            overlayTracks = project.timeline.overlayTracks.map { t ->
                t.copy(clips = t.clips.map { c -> if (c.id == clipId) c.copy(effectIds = newIds(c.effectIds)) else c })
            },
            audioTracks = project.timeline.audioTracks.map { t ->
                t.copy(clips = t.clips.map { c -> if (c.id == clipId) c.copy(effectIds = newIds(c.effectIds)) else c })
            },
        ))
    }

    override fun undo(project: EditorProject): EditorProject {
        return project.restoreFrom(snapshot ?: return project)
    }
}

/**
 * Adds (or replaces) an EFFECT_INTENSITY keyframe on an effect instance (spec §5 "Keyframes —
 * effect properties"). timeUs is CLIP-LOCAL, value is the effect's normalized intensity.
 */
data class AddEffectKeyframeCommand(
    val effectId: String,
    val keyframe: app.clipforge.core.model.project.Keyframe,
) : EditingCommand {

    override val description =
        "effect keyframe ${keyframe.property} at ${keyframe.timeUs / 1000}ms on $effectId"

    private var replaced: app.clipforge.core.model.project.Keyframe? = null

    override fun execute(project: EditorProject): EditorProject {
        val fx = project.effects.firstOrNull { it.id == effectId } ?: return project
        replaced = fx.keyframes.firstOrNull { it.timeUs == keyframe.timeUs }
        return project.copy(
            effects = project.effects.map { e ->
                if (e.id != effectId) e
                else e.copy(keyframes = (e.keyframes.filter {
                    it.timeUs != keyframe.timeUs
                } + keyframe).sortedBy { it.timeUs })
            },
        )
    }

    override fun undo(project: EditorProject): EditorProject {
        val prev = replaced
        return project.copy(
            effects = project.effects.map { e ->
                if (e.id != effectId) e
                else e.copy(keyframes = (e.keyframes.filter {
                    it.timeUs != keyframe.timeUs
                } + listOfNotNull(prev)).sortedBy { it.timeUs })
            },
        )
    }
}

/** Removes one effect-intensity keyframe (identified by its time). */
data class RemoveEffectKeyframeCommand(
    val effectId: String,
    val timeUs: Long,
) : EditingCommand {

    override val description = "remove effect keyframe at ${timeUs / 1000}ms on $effectId"

    private var removed: app.clipforge.core.model.project.Keyframe? = null

    override fun execute(project: EditorProject): EditorProject {
        val fx = project.effects.firstOrNull { it.id == effectId } ?: return project
        removed = fx.keyframes.firstOrNull { it.timeUs == timeUs }
        return project.copy(
            effects = project.effects.map { e ->
                if (e.id == effectId) e.copy(keyframes = e.keyframes.filter { it.timeUs != timeUs }) else e
            },
        )
    }

    override fun undo(project: EditorProject): EditorProject {
        val kf = removed
        return project.copy(
            effects = project.effects.map { e ->
                if (e.id == effectId && kf != null)
                    e.copy(keyframes = (e.keyframes + kf).sortedBy { it.timeUs }) else e
            },
        )
    }
}

/** Updates one effect-intensity keyframe's value, time and/or interpolation. */
data class UpdateEffectKeyframeCommand(
    val effectId: String,
    val oldTimeUs: Long,
    val new: app.clipforge.core.model.project.Keyframe,
) : EditingCommand {

    override val description = "edit effect keyframe on $effectId"

    private var previous: app.clipforge.core.model.project.Keyframe? = null

    override fun execute(project: EditorProject): EditorProject {
        val fx = project.effects.firstOrNull { it.id == effectId } ?: return project
        previous = fx.keyframes.firstOrNull { it.timeUs == oldTimeUs }
        return project.copy(
            effects = project.effects.map { e ->
                if (e.id != effectId) e
                else e.copy(keyframes = (e.keyframes.filter { it.timeUs != oldTimeUs } + new)
                    .sortedBy { it.timeUs })
            },
        )
    }

    override fun undo(project: EditorProject): EditorProject {
        val prev = previous
        return project.copy(
            effects = project.effects.map { e ->
                if (e.id != effectId) e
                else e.copy(keyframes = (e.keyframes.filter { it.timeUs != new.timeUs }
                    + listOfNotNull(prev)).sortedBy { it.timeUs })
            },
        )
    }
}
