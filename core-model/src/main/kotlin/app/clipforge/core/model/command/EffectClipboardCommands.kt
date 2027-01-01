package app.clipforge.core.model.command

import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.EffectInstance

/**
 * Duplicate of an effect on its clip: a second instance with the same type, parameters and
 * keyframes, inserted right after the original in the clip's effect order (undoable).
 */
data class DuplicateEffectCommand(
    val effectInstanceId: String,
    private val ids: IdGenerator = IdGenerator.NANO_TIME,
) : EditingCommand {

    override val description = "duplicate effect $effectInstanceId"

    private var added: EffectInstance? = null

    override fun execute(project: EditorProject): EditorProject {
        val source = project.effects.firstOrNull { it.id == effectInstanceId } ?: return project
        val copy = source.copy(id = "fx-${ids.nextStamp()}")
        added = copy
        return project.copy(
            effects = project.effects + copy,
            timeline = withEffectReference(project.timeline, copy.id, add = true, afterId = effectInstanceId),
        )
    }

    override fun undo(project: EditorProject): EditorProject {
        val copy = added ?: return project
        return project.copy(
            effects = project.effects.filterNot { it.id == copy.id },
            timeline = withEffectReference(project.timeline, copy.id, add = false),
        )
    }
}

/**
 * Pastes copied settings (parameters and keyframes) onto a target effect. The clipboard itself
 * is session state owned by the editor; only the pasted values enter the project. Undo restores
 * the previous parameters and keyframes.
 */
data class PasteEffectSettingsCommand(
    val targetEffectId: String,
    private val parameters: Map<String, Double>,
    private val keyframes: List<app.clipforge.core.model.project.Keyframe>,
) : EditingCommand {

    override val description = "paste effect settings onto $targetEffectId"

    private var previous: EffectInstance? = null

    override fun execute(project: EditorProject): EditorProject {
        val target = project.effects.firstOrNull { it.id == targetEffectId } ?: return project
        previous = target
        return project.copy(
            effects = project.effects.map { if (it.id == targetEffectId) it.copy(parameters = parameters, keyframes = keyframes) else it },
        )
    }

    override fun undo(project: EditorProject): EditorProject {
        val before = previous ?: return project
        return project.copy(effects = project.effects.map { if (it.id == targetEffectId) before else it })
    }
}

/** Adds or removes [effectId] on every clip that carries it (every track kind). */
internal fun withEffectReference(
    timeline: app.clipforge.core.model.project.Timeline,
    effectId: String,
    add: Boolean,
    /** When adding: insert right after this id where the clip carries it (null = append). */
    afterId: String? = null,
): app.clipforge.core.model.project.Timeline {
    fun <T : app.clipforge.core.model.project.Clip> List<T>.patched(): List<T> = map { clip ->
        @Suppress("UNCHECKED_CAST")
        val ids = clip.effectIds
        val newIds = when {
            add && effectId !in ids && afterId != null && afterId in ids ->
                ids.flatMap { listOf(it, effectId).take(if (it == afterId) 2 else 1) }
            add && effectId !in ids -> ids + effectId
            !add && effectId in ids -> ids - effectId
            else -> ids
        }
        if (newIds == ids) clip else clip.withEffectIds(newIds) as T
    }
    return timeline.copy(
        videoTracks = timeline.videoTracks.map { it.copy(clips = it.clips.patched()) },
        audioTracks = timeline.audioTracks.map { it.copy(clips = it.clips.patched()) },
        textTracks = timeline.textTracks.map { it.copy(clips = it.clips.patched()) },
        subtitleTracks = timeline.subtitleTracks.map { it.copy(clips = it.clips.patched()) },
        overlayTracks = timeline.overlayTracks.map { it.copy(clips = it.clips.patched()) },
    )
}

/** clip.effectIds is part of the Clip interface; every concrete clip supports copying it. */
private fun app.clipforge.core.model.project.Clip.withEffectIds(ids: List<String>): app.clipforge.core.model.project.Clip =
    when (this) {
        is app.clipforge.core.model.project.VideoClip -> copy(effectIds = ids)
        is app.clipforge.core.model.project.AudioClip -> copy(effectIds = ids)
        is app.clipforge.core.model.project.TextClip -> copy(effectIds = ids)
        is app.clipforge.core.model.project.OverlayClip -> copy(effectIds = ids)
        else -> this
    }
