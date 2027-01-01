package app.clipforge.core.model.command

import app.clipforge.core.model.project.AudioClip
import app.clipforge.core.model.project.Clip
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.OverlayClip
import app.clipforge.core.model.project.TextClip
import app.clipforge.core.model.project.VideoClip

/**
 * DUPLICATE CLIP: copies a clip onto the SAME track, placed right after the original — or on
 * the next free spot when that space is occupied by another clip.
 */
data class DuplicateClipCommand(
    val clipId: String,
    /** Injected for deterministic ids in tests; default = nanoTime. */
    val idGen: IdGenerator = IdGenerator.NANO_TIME,
) : EditingCommand {

    override val description = "duplicate clip $clipId"

    // Ids generated on the FIRST execute and reused afterwards.
    private var addedClipId: String? = null
    private var addedEffectIds: Map<String, String>? = null      // original → new
    private var addedTransitionIds: Map<String, String>? = null  // original → new

    /** The id of the clip THIS instance added (the ViewModel selects it). */
    fun duplicatedClipId(): String? = addedClipId

    override fun execute(project: EditorProject): EditorProject {
        val clip = SplitClipCommand.findClip(project, clipId) ?: return project
        val track = project.timeline.findTrack(clip.trackId) ?: return project
        val len = clip.durationOnTimelineUs

        val newClipId = addedClipId ?: "${clip.id}-dup-${idGen.nextStamp()}"
        addedClipId = newClipId

        // Fresh effect ids for the copies — generated once, reused on redo.
        val effectMap = addedEffectIds
            ?: clip.effectIds
                .filter { orig -> project.effects.any { it.id == orig } }
                .associate { orig -> orig to "${orig}-dup-${idGen.nextStamp()}" }
                .also { addedEffectIds = it }
        val transitionMap = addedTransitionIds
            ?: listOfNotNull(clip.transitionInId, clip.transitionOutId)
                .distinct()
                .filter { orig -> project.transitions.any { it.id == orig } }
                .associate { orig -> orig to "${orig}-dup-${idGen.nextStamp()}" }
                .also { addedTransitionIds = it }

        // Placement: right after the original; when another clip occupies that window, advance past it
        // (repeat until a free gap of `len` is found).
        var start = clip.timelineStartUs + len
        for (other in track.clips.filter { it.id != clipId }.sortedBy { it.timelineStartUs }) {
            val otherEnd = other.timelineStartUs + other.durationOnTimelineUs
            if (other.timelineStartUs < start + len && otherEnd > start) start = otherEnd
        }

        val duplicate = clip.duplicated(newClipId, start, effectMap, transitionMap)
        val newEffects = project.effects + effectMap.mapNotNull { (orig, newId) ->
            project.effects.firstOrNull { it.id == orig }?.copy(id = newId)
        }
        val newTransitions = project.transitions + transitionMap.mapNotNull { (orig, newId) ->
            project.transitions.firstOrNull { it.id == orig }?.copy(id = newId)
        }
        return insertClip(project, duplicate).copy(effects = newEffects, transitions = newTransitions)
    }

    override fun undo(project: EditorProject): EditorProject {
        val addedId = addedClipId ?: return project
        val addedEffects = addedEffectIds?.values ?: emptySet<String>()
        val addedTransitions = addedTransitionIds?.values ?: emptySet<String>()
        val t = project.timeline
        return project.copy(
            timeline = t.copy(
                videoTracks = t.videoTracks.map { tr ->
                    tr.copy(clips = tr.clips.filter { it.id != addedId })
                },
                audioTracks = t.audioTracks.map { tr ->
                    tr.copy(clips = tr.clips.filter { it.id != addedId })
                },
                textTracks = t.textTracks.map { tr ->
                    tr.copy(clips = tr.clips.filter { it.id != addedId })
                },
                subtitleTracks = t.subtitleTracks.map { tr ->
                    tr.copy(clips = tr.clips.filter { it.id != addedId })
                },
                overlayTracks = t.overlayTracks.map { tr ->
                    tr.copy(clips = tr.clips.filter { it.id != addedId })
                },
            ),
            // Only the copies THIS instance added — the originals (and any
            // effects the user added to the duplicate afterwards) stay.
            effects = project.effects.filter { it.id !in addedEffects },
            transitions = project.transitions.filter { it.id !in addedTransitions },
        )
    }

    /** The copied clip: new id + placement + remapped effect/transition refs. */
    private fun Clip.duplicated(
        newId: String,
        startUs: Long,
        effectMap: Map<String, String>,
        transitionMap: Map<String, String>,
    ): Clip = when (this) {
        is VideoClip -> copy(
            id = newId,
            timelineStartUs = startUs,
            effectIds = effectIds.map { effectMap[it] ?: it },
            transitionInId = transitionInId?.let { transitionMap[it] },
            transitionOutId = transitionOutId?.let { transitionMap[it] },
        )
        is AudioClip -> copy(
            id = newId,
            timelineStartUs = startUs,
            effectIds = effectIds.map { effectMap[it] ?: it },
            transitionInId = transitionInId?.let { transitionMap[it] },
            transitionOutId = transitionOutId?.let { transitionMap[it] },
        )
        is TextClip -> copy(
            id = newId,
            timelineStartUs = startUs,
            effectIds = effectIds.map { effectMap[it] ?: it },
            transitionInId = transitionInId?.let { transitionMap[it] },
            transitionOutId = transitionOutId?.let { transitionMap[it] },
        )
        is OverlayClip -> copy(
            id = newId,
            timelineStartUs = startUs,
            effectIds = effectIds.map { effectMap[it] ?: it },
            transitionInId = transitionInId?.let { transitionMap[it] },
            transitionOutId = transitionOutId?.let { transitionMap[it] },
        )
        else -> this
    }

    /** Adds [clip] to its track, kept sorted by timeline start. */
    private fun insertClip(project: EditorProject, clip: Clip): EditorProject {
        val t = project.timeline
        return project.copy(timeline = t.copy(
            videoTracks = t.videoTracks.map { tr ->
                if (tr.id == clip.trackId && clip is VideoClip)
                    tr.copy(clips = (tr.clips + clip).sortedBy { it.timelineStartUs }) else tr
            },
            audioTracks = t.audioTracks.map { tr ->
                if (tr.id == clip.trackId && clip is AudioClip)
                    tr.copy(clips = (tr.clips + clip).sortedBy { it.timelineStartUs }) else tr
            },
            textTracks = t.textTracks.map { tr ->
                if (tr.id == clip.trackId && clip is TextClip)
                    tr.copy(clips = (tr.clips + clip).sortedBy { it.timelineStartUs }) else tr
            },
            subtitleTracks = t.subtitleTracks.map { tr ->
                if (tr.id == clip.trackId && clip is TextClip)
                    tr.copy(clips = (tr.clips + clip).sortedBy { it.timelineStartUs }) else tr
            },
            overlayTracks = t.overlayTracks.map { tr ->
                if (tr.id == clip.trackId && clip is OverlayClip)
                    tr.copy(clips = (tr.clips + clip).sortedBy { it.timelineStartUs }) else tr
            },
        ))
    }
}
