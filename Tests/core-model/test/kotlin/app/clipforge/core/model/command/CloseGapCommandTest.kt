package app.clipforge.core.model.command

import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.MediaSources
import app.clipforge.core.model.project.ProjectMetadata
import app.clipforge.core.model.project.Timeline
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.project.VideoSource
import app.clipforge.core.model.project.VideoTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * CloseGapCommand. Gap semantics: the maximal empty interval before the reference on ONE
 * track; every clip at/after its right edge ripples LEFT by the gap length (boundary clip
 * flush against its predecessor, later spacing preserved).
 */
class CloseGapCommandTest {

    private val source = VideoSource(
        id = "src-1", uri = "content://v1", displayName = "v1.mp4",
        durationUs = 60_000_000L, width = 1920, height = 1080, fps = 30.0, hasAudio = true,
    )

    private fun clip(id: String, startUs: Long, durationUs: Long = 2_000_000L, trackId: String = "track-1") =
        VideoClip(
            id = id, trackId = trackId, sourceRef = source.id,
            sourceInUs = 0L, sourceOutUs = durationUs, timelineStartUs = startUs,
        )

    private fun project(
        track1: List<VideoClip>,
        track2: List<VideoClip> = emptyList(),
        locked: Boolean = false,
    ): EditorProject {
        val t1 = VideoTrack(id = "track-1", clips = track1, locked = locked)
        val t2 = if (track2.isEmpty()) null else VideoTrack(id = "track-2", clips = track2)
        return EditorProject(
            metadata = ProjectMetadata("p1", "P", 1L, 1L),
            mediaSources = MediaSources(videos = listOf(source)),
            timeline = if (t2 == null) {
                Timeline(videoTracks = listOf(t1))
            } else {
                Timeline(videoTracks = listOf(t1, t2))
            },
        )
    }

    private fun starts(p: EditorProject, trackId: String = "track-1"): List<Pair<String, Long>> =
        p.timeline.videoTracks.single { it.id == trackId }.clips
            .map { it.id to it.timelineStartUs }

    // A [0,2) B [5,7) C [7,8): the gap before B is (2s, 5s).
    private val a = clip("A", 0L)
    private val b = clip("B", 5_000_000L)
    private val c = clip("C", 7_000_000L, durationUs = 1_000_000L)
    private val base = project(listOf(a, b, c))

    // the ripple

    @Test
    fun `gap before the selected clip is closed and later clips ripple left`() {
        val out = CloseGapCommand("track-1", 5_000_000L).execute(base)
        // B lands flush after A; C keeps its 2s spacing to B.
        assertEquals(listOf("A" to 0L, "B" to 2_000_000L, "C" to 4_000_000L), starts(out))
        // Durations/source windows untouched — only timelineStartUs moves.
        assertEquals(
            listOf(2_000_000L, 2_000_000L, 1_000_000L),
            out.timeline.videoTracks.single().clips.map { it.durationOnTimelineUs },
        )
    }

    @Test
    fun `gap under the playhead closes when no clip is selected`() {
        // Reference inside the gap (2s, 5s): same ripple.
        val out = CloseGapCommand("track-1", 3_000_000L).execute(base)
        assertEquals(listOf("A" to 0L, "B" to 2_000_000L, "C" to 4_000_000L), starts(out))
    }

    @Test
    fun `reference at the gap's left edge closes the whole gap`() {
        // Exactly at A's end: still the same maximal gap.
        val out = CloseGapCommand("track-1", 2_000_000L).execute(base)
        assertEquals(listOf("A" to 0L, "B" to 2_000_000L, "C" to 4_000_000L), starts(out))
    }

    @Test
    fun `clips on other tracks stay put`() {
        val d = clip("D", 5_000_000L, durationUs = 4_000_000L, trackId = "track-2")
        val out = CloseGapCommand("track-1", 5_000_000L).execute(project(listOf(a, b, c), listOf(d)))
        assertEquals(listOf("D" to 5_000_000L), starts(out, "track-2"))
    }

    @Test
    fun `gap at the very start of the track closes`() {
        // B [5,7) alone with the playhead at 2s: B pulls to 0.
        val out = CloseGapCommand("track-1", 2_000_000L).execute(project(listOf(b)))
        assertEquals(listOf("B" to 0L), starts(out))
    }

    // no-ops

    @Test
    fun `no-op when the reference is strictly inside a clip`() {
        val out = CloseGapCommand("track-1", 1_000_000L).execute(base)
        assertEquals(base, out)
    }

    @Test
    fun `no-op when clips are already flush`() {
        // A [0,2) B [2,4): reference at B's start — gapEnd == gapStart == 2s.
        val flush = project(listOf(clip("A", 0L), clip("B", 2_000_000L)))
        assertEquals(flush, CloseGapCommand("track-1", 2_000_000L).execute(flush))
    }

    @Test
    fun `no-op when nothing follows the gap`() {
        // Only A [0,2): a gap to its right has no clip to pull left.
        val onlyA = project(listOf(a))
        assertEquals(onlyA, CloseGapCommand("track-1", 5_000_000L).execute(onlyA))
    }

    @Test
    fun `no-op on a locked track`() {
        val locked = project(listOf(a, b, c), locked = true)
        assertEquals(locked, CloseGapCommand("track-1", 5_000_000L).execute(locked))
    }

    @Test
    fun `no-op on an unknown track`() {
        assertEquals(base, CloseGapCommand("no-such-track", 5_000_000L).execute(base))
    }

    // undo / redo

    @Test
    fun `undo restores the exact before state and redo re-closes the gap`() {
        val session = EditingSession(base)
        session.apply(CloseGapCommand("track-1", 5_000_000L))
        val afterExecute = session.project
        assertEquals(listOf("A" to 0L, "B" to 2_000_000L, "C" to 4_000_000L), starts(afterExecute))

        session.undo()
        assertEquals(base, session.project)
        session.redo()
        assertEquals(afterExecute, session.project)
    }

    // the pure gap finder

    @Test
    fun `gapBefore reports the gap range`() {
        assertEquals(2_000_000L to 5_000_000L, CloseGapCommand.gapBefore(base, "track-1", 5_000_000L))
        assertEquals(2_000_000L to 5_000_000L, CloseGapCommand.gapBefore(base, "track-1", 3_000_000L))
        assertEquals(0L to 5_000_000L, CloseGapCommand.gapBefore(project(listOf(b)), "track-1", 2_000_000L))
    }

    @Test
    fun `gapBefore returns null for the no-op cases`() {
        assertNull(CloseGapCommand.gapBefore(base, "track-1", 1_000_000L))       // inside A
        assertNull(CloseGapCommand.gapBefore(project(listOf(a)), "track-1", 5_000_000L)) // nothing after
        assertNull(CloseGapCommand.gapBefore(base, "track-1", 6_000_000L))       // inside B
        assertNull(
            CloseGapCommand.gapBefore(
                project(listOf(a, b, c), locked = true), "track-1", 5_000_000L,
            )
        )                                                                         // locked
        assertNull(CloseGapCommand.gapBefore(base, "no-such", 5_000_000L))       // unknown track
        val flush = project(listOf(clip("A", 0L), clip("B", 2_000_000L)))
        assertNull(CloseGapCommand.gapBefore(flush, "track-1", 2_000_000L))      // already flush
    }
}
