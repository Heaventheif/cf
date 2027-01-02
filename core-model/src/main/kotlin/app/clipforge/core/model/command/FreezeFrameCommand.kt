package app.clipforge.core.model.command

import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.ImageSource
import app.clipforge.core.model.project.VideoClip

/** FREEZE FRAME: one tap at the playhead of a video clip */
class FreezeFrameCommand(
    val clipId: String,
    val freezeAtTimelineUs: Long,
    val image: ImageSource,
    val imageDurationUs: Long = DEFAULT_FREEZE_DURATION_US,
    /** Injected for deterministic ids in tests; default = nanoTime. */
    val idGen: IdGenerator = IdGenerator.NANO_TIME,
) : EditingCommand {

    override val description = "freeze frame at ${freezeAtTimelineUs / 1000}ms on clip $clipId"

    private var delegate: CompositeCommand? = null
    private var addImage: AddImageClipCommand? = null

    /** The image clip id THIS instance added (after the first execute; for selection). */
    fun addedImageClipId(): String? = addImage?.addedClipId()

    override fun execute(project: EditorProject): EditorProject {
        // Idempotent like CompositeCommand: the memoized post-edit state wins.
        delegate?.let { return it.execute(project) }
        val clip = SplitClipCommand.findClip(project, clipId) ?: return project
        if (clip !is VideoClip) return project
        // The image must join a VIDEO track — an id from another track kind
        // would make AddImageClipCommand create a spurious video track.
        if (project.timeline.videoTracks.none { it.id == clip.trackId }) return project
        val start = clip.timelineStartUs
        val duration = clip.durationOnTimelineUs
        // Same degenerate guard as SplitClipCommand: a clip shorter than 2µs
        // cannot be halved.
        if (duration < 2) return project
        // Coerce EXACTLY like SplitClipCommand so the image sits at the cut the
        // split actually made, never beside it.
        val at = freezeAtTimelineUs.coerceIn(start + 1, start + duration - 1)

        val add = AddImageClipCommand(
            source = image,
            trackId = clip.trackId,
            durationUs = imageDurationUs,
            timelineStartUs = at,
            idGen = idGen,
        )
        addImage = add
        val composite = CompositeCommand(
            description,
            listOf(
                // Halves (speed-aware source mapping inside SplitClipCommand).
                SplitClipCommand(clipId, at),
                // Make room: right half + later clips shift right by the freeze.
                ShiftClipsRightCommand(at, imageDurationUs),
                // The frozen picture, exactly at the cut.
                add,
            ),
        )
        delegate = composite
        return composite.execute(project)
    }

    /**
     * Add-source semantics (WP1): undo restores the composite's pre-state STRUCTURALLY but
     * drops the image source THIS command added (it did not exist in the pre-state; other
     * sources keep their CURRENT entries so a relink done after the freeze survives undo).
     */
    override fun undo(project: EditorProject): EditorProject {
        val before = delegate?.let { compositeBefore(it) } ?: return project
        return project.restoreFrom(before)
    }

    private fun compositeBefore(composite: CompositeCommand): EditorProject? = composite.beforeState()

    companion object {
        /** Default freeze duration: 2 s. */
        const val DEFAULT_FREEZE_DURATION_US = 2_000_000L
    }
}
