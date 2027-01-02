package app.clipforge.core.model.command

import app.clipforge.core.model.project.AudioClip
import app.clipforge.core.model.project.AudioTrack
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.ImageSource
import app.clipforge.core.model.project.MediaSources
import app.clipforge.core.model.project.ProjectMetadata
import app.clipforge.core.model.project.Timeline
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.project.VideoSource
import app.clipforge.core.model.project.VideoTrack
import app.clipforge.core.model.serialization.ProjectSerialization
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** FREEZE FRAME. */
class FreezeFrameCommandTest {

    private val source = VideoSource(
        id = "src-1", uri = "content://v1", displayName = "v1.mp4",
        durationUs = 60_000_000L, width = 1920, height = 1080, fps = 30.0, hasAudio = true,
    )

    /** The fake "extracted frame" (what FreezeFrameExtractor hands the VM). */
    private fun freezeImage(id: String = "img-freeze-p1-1"): ImageSource = ImageSource(
        id = id, uri = "file:///data/user/0/app.clipforge/files/imported/p1/freeze-1.jpg",
        displayName = "Freeze frame 1.0s", width = 1920, height = 1080,
    )

    private fun project(
        clips: List<VideoClip>,
        trackId: String = "track-1",
        locked: Boolean = false,
        hidden: Boolean = false,
        audioClips: List<AudioClip> = emptyList(),
    ): EditorProject {
        val track = VideoTrack(id = trackId, clips = clips, locked = locked, hidden = hidden)
        val audioTrack = if (audioClips.isEmpty()) null else AudioTrack(id = "audio-1", clips = audioClips)
        return EditorProject(
            metadata = ProjectMetadata("p1", "P", 1L, 1L),
            mediaSources = MediaSources(videos = listOf(source)),
            timeline = if (audioTrack == null) {
                Timeline(videoTracks = listOf(track))
            } else {
                Timeline(videoTracks = listOf(track), audioTracks = listOf(audioTrack))
            },
        )
    }

    private fun videoClip(
        id: String,
        startUs: Long,
        sourceInUs: Long = 0L,
        sourceOutUs: Long = 4_000_000L,
        speed: Double = 1.0,
    ) = VideoClip(
        id = id, trackId = "track-1", sourceRef = source.id,
        sourceInUs = sourceInUs, sourceOutUs = sourceOutUs,
        timelineStartUs = startUs, speed = speed,
    )

    private fun clipsOf(p: EditorProject): List<VideoClip> =
        p.timeline.videoTracks.single().clips

    private fun freeze(clipId: String, atUs: Long, image: ImageSource = freezeImage()) =
        FreezeFrameCommand(
            clipId = clipId, freezeAtTimelineUs = atUs, image = image,
            idGen = IdGenerator.counting(),
        )

    // one undo step: execute → undo → redo is the IDENTICAL project

    @Test
    fun `execute - undo - redo yields identical project`() {
        val before = project(listOf(videoClip("A", 1_000_000L)))
        val session = EditingSession(before)
        session.apply(freeze("A", 2_000_000L))
        val afterExecute = session.project
        assertEquals(3, clipsOf(afterExecute).size)          // left + right + still

        session.undo()
        assertEquals(before, session.project)                // ONE undo step restores it all
        session.redo()
        assertEquals(afterExecute, session.project)          // deterministic ids survive redo
    }

    @Test
    fun `undo is a single history entry`() {
        val session = EditingSession(project(listOf(videoClip("A", 1_000_000L))))
        session.apply(freeze("A", 2_000_000L))
        // The persisted undo chain is [pre-edit state, current] — exactly ONE
        // entry for the whole composite (split + ripple + still).
        assertEquals(2, session.undoSnapshot().states.size)
    }

    @Test
    fun `addedImageClipId exposes the still's id for selection`() {
        val cmd = freeze("A", 2_000_000L)
        assertNull(cmd.addedImageClipId())
        val out = cmd.execute(project(listOf(videoClip("A", 1_000_000L))))
        assertEquals(
            clipsOf(out).single { it.sourceRef == freezeImage().id }.id,
            cmd.addedImageClipId(),
        )
    }

    // composition: split + ripple room + still exactly at the cut

    @Test
    fun `still lands exactly at the cut between the halves`() {
        // A [1s, 5s): freeze at 2s → left [1,2), still [2,4), right [4,6).
        val out = freeze("A", 2_000_000L).execute(project(listOf(videoClip("A", 1_000_000L))))
        val clips = clipsOf(out)
        assertEquals(3, clips.size)
        val left = clips.single { it.id == "A" }
        val right = clips.single { it.id.startsWith("A~") }
        val still = clips.single { it.sourceRef == freezeImage().id }
        assertEquals(1_000_000L, left.timelineStartUs)
        assertEquals(1_000_000L, left.durationOnTimelineUs)          // [1s, 2s)
        assertEquals(2_000_000L, still.timelineStartUs)             // exactly at the cut
        assertEquals(2_000_000L, still.durationOnTimelineUs)        // 2s default freeze
        assertEquals(4_000_000L, right.timelineStartUs)             // pushed right by the freeze
        assertEquals(3_000_000L, right.durationOnTimelineUs)
        assertEquals("track-1", still.trackId)                        // same lane as the video
    }

    @Test
    fun `speed 2x maps the cut through the source window`() {
        // speed 2: timeline [0, 2s) covers source 0..4s; freeze at 1s cuts at
        // source 2s. Still [1,3), right source 2..4s at timeline 3s.
        val out = freeze("A", 1_000_000L).execute(
            project(listOf(videoClip("A", 0L, speed = 2.0))),
        )
        val clips = clipsOf(out)
        val left = clips.single { it.id == "A" }
        val right = clips.single { it.id.startsWith("A~") }
        assertEquals(0L, left.sourceInUs)
        assertEquals(2_000_000L, left.sourceOutUs)
        assertEquals(2_000_000L, right.sourceInUs)
        assertEquals(4_000_000L, right.sourceOutUs)
        assertEquals(3_000_000L, right.timelineStartUs)   // 1s cut + 2s freeze
    }

    @Test
    fun `trimmed clip freezes inside its source window`() {
        // sourceIn 1s: timeline [0, 4s) shows source 1..5s; freeze at 1s cuts
        // at source 2s.
        val out = freeze("A", 1_000_000L).execute(
            project(listOf(videoClip("A", 0L, sourceInUs = 1_000_000L, sourceOutUs = 5_000_000L))),
        )
        val right = clipsOf(out).single { it.id.startsWith("A~") }
        assertEquals(2_000_000L, right.sourceInUs)
        assertEquals(5_000_000L, right.sourceOutUs)
    }

    // placement policy: room is MADE (ripple), never found

    @Test
    fun `a later clip on the same track ripples right - no overlap ever`() {
        // A [0,2), B [2,4): freeze A at 1s → left [0,1), still [1,3),
        // right [3,4), B [4,6). No two clips share a tick.
        val out = freeze("A", 1_000_000L).execute(
            project(listOf(videoClip("A", 0L, sourceOutUs = 2_000_000L), videoClip("B", 2_000_000L))),
        )
        val clips = clipsOf(out)
        assertEquals(4, clips.size)
        val b = clips.single { it.id == "B" }
        assertEquals(4_000_000L, b.timelineStartUs)       // shifted right by the freeze
        val windows = clips.map { it.timelineStartUs until (it.timelineStartUs + it.durationOnTimelineUs) }
            .sortedBy { it.first }
        windows.zipWithNext().forEach { (a, b2) -> assertTrue(a.last < b2.first) }
    }

    @Test
    fun `clips on other tracks keep cross-track sync`() {
        // bed straddles the cut → keeps its absolute time (documented convention, same as
        // RippleDelete); vo starts after the cut → moves with the content it follows.
        val bed = AudioClip(
            id = "bed", trackId = "audio-1", sourceRef = source.id,
            sourceInUs = 0L, sourceOutUs = 5_000_000L, timelineStartUs = 500_000L,
        )
        val vo = AudioClip(
            id = "vo", trackId = "audio-1", sourceRef = source.id,
            sourceInUs = 0L, sourceOutUs = 1_000_000L, timelineStartUs = 2_000_000L,
        )
        val out = freeze("A", 1_000_000L).execute(
            project(listOf(videoClip("A", 0L)), audioClips = listOf(bed, vo)),
        )
        val audio = out.timeline.audioTracks.single().clips
        assertEquals(500_000L, audio.single { it.id == "bed" }.timelineStartUs)  // straddler stays
        assertEquals(4_000_000L, audio.single { it.id == "vo" }.timelineStartUs)  // later one shifts
    }

    // refusal: no partial edit

    @Test
    fun `unknown clip id leaves the project unchanged`() {
        val before = project(listOf(videoClip("A", 1_000_000L)))
        assertEquals(before, freeze("missing", 2_000_000L).execute(before))
    }

    @Test
    fun `a non-video clip is refused`() {
        val audio = AudioClip(
            id = "a1", trackId = "audio-1", sourceRef = source.id,
            sourceInUs = 0L, sourceOutUs = 3_000_000L, timelineStartUs = 0L,
        )
        val before = project(emptyList(), audioClips = listOf(audio))
        assertEquals(before, freeze("a1", 1_000_000L).execute(before))
    }

    @Test
    fun `a clip too short to split is refused`() {
        val tiny = videoClip("T", 0L, sourceInUs = 0L, sourceOutUs = 1L) // 1µs clip
        val before = project(listOf(tiny))
        assertEquals(before, freeze("T", 0L).execute(before))
    }

    @Test
    fun `a freeze point outside the clip is coerced like SplitClipCommand`() {
        // 10s past the end coerces to (end - 1): the still always sits at the
        // REAL cut the split made, never beside it.
        val out = freeze("A", 90_000_000L).execute(project(listOf(videoClip("A", 1_000_000L))))
        val still = clipsOf(out).single { it.sourceRef == freezeImage().id }
        assertEquals(4_999_999L, still.timelineStartUs)
    }

    @Test
    fun `undo of a refused command is a no-op`() {
        val before = project(listOf(videoClip("A", 1_000_000L)))
        val cmd = freeze("missing", 2_000_000L)
        assertEquals(before, cmd.execute(before))
        assertEquals(before, cmd.undo(before))
    }

    // the VM coordination contract with a FAKE frame provider

    @Test
    fun `a failed frame extraction applies no command - nothing changes`() {
        // Mirrors freezeFrameAtPlayhead: the frame provider (extraction) runs FIRST; only a non-null
        // result builds a command.
        val frameProvider: () -> ImageSource? = { null }
        val before = project(listOf(videoClip("A", 1_000_000L)))
        val session = EditingSession(before)
        val image = frameProvider()
        if (image != null) session.apply(FreezeFrameCommand("A", 2_000_000L, image))
        assertEquals(before, session.project)
        assertTrue(!session.canUndo)
    }

    @Test
    fun `a successful frame extraction becomes one undoable command`() {
        val frameProvider: () -> ImageSource? = { freezeImage() }
        val session = EditingSession(project(listOf(videoClip("A", 1_000_000L))))
        val image = frameProvider()
        if (image != null) session.apply(FreezeFrameCommand("A", 2_000_000L, image, idGen = IdGenerator.counting()))
        assertEquals(3, clipsOf(session.project).size)
    }

    // ids: deterministic on redo, distinct across instances

    @Test
    fun `two different command instances never collide`() {
        val p = project(listOf(videoClip("A", 1_000_000L)))
        val first = FreezeFrameCommand("A", 2_000_000L, freezeImage()).execute(p)
        val second = FreezeFrameCommand("A", 2_000_000L, freezeImage()).execute(p)
        val firstId = clipsOf(first).single { it.sourceRef == freezeImage().id }.id
        val secondId = clipsOf(second).single { it.sourceRef == freezeImage().id }.id
        assertNotEquals(firstId, secondId)
    }

    // serialized format unchanged

    @Test
    fun `the frozen project round-trips through serialization`() {
        val out = freeze("A", 2_000_000L).execute(project(listOf(videoClip("A", 1_000_000L))))
        val back = ProjectSerialization.deserialize(ProjectSerialization.serialize(out))
        assertEquals(out, back)
        // The image source is a first-class existing class — the format grows
        // by ONE images[] entry, nothing else.
        assertTrue(back.mediaSources.images.contains(freezeImage()))
    }

    // track locks: all-or-nothing refusal

    @Test
    fun `track lock gate blocks freezing a clip on a locked track`() {
        val a = videoClip("A", 0L)
        val locked = project(listOf(a), locked = true)
        assertTrue(TrackLockGate.isBlocked(freeze("A", 1_000_000L), locked))
        val hidden = project(listOf(a), hidden = true)
        assertTrue(TrackLockGate.isBlocked(freeze("A", 1_000_000L), hidden))
        val free = project(listOf(a))
        assertTrue(!TrackLockGate.isBlocked(freeze("A", 1_000_000L), free))
    }
}
