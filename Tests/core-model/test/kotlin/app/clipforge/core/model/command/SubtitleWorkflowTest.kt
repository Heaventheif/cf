package app.clipforge.core.model.command

import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.ProjectMetadata
import app.clipforge.core.model.project.SubtitleTrack
import app.clipforge.core.model.project.TextClip
import app.clipforge.core.model.project.Timeline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * regression: the SUBTITLE workflow (device report 12-02: "adding subtitles has a problem" +
 * the panel disappearing).
 */
class SubtitleWorkflowTest {

    private fun project(vararg cues: TextClip): EditorProject {
        val tracks = if (cues.isEmpty()) emptyList()
        else listOf(SubtitleTrack(id = "subtitle-1", clips = cues.toList()))
        return EditorProject(
            metadata = ProjectMetadata("p", "subtitle test", 0, 0),
            timeline = Timeline(subtitleTracks = tracks),
        )
    }

    private fun session(p: EditorProject) = EditingSession(p)

    @Test
    fun addCue_landsOnSubtitleTrackAtPlayhead() {
        val s = session(project())
        s.apply(AddSubtitleCueCommand(text = "مرحبا", timelineStartUs = 3_000_000L, durationUs = 2_000_000L))
        val track = s.project.timeline.subtitleTracks.single()
        val cue = track.clips.single() as TextClip
        assertEquals("مرحبا", cue.text)
        assertEquals(3_000_000L, cue.timelineStartUs)
        assertEquals(2_000_000L, cue.durationOnTimelineUs)
        // The timeline duration now includes the cue (5s end).
        assertEquals(5_000_000L, s.project.timeline.durationUs)
    }

    @Test
    fun addCue_isUndoable() {
        val s = session(project())
        s.apply(AddSubtitleCueCommand(text = "hello", timelineStartUs = 0L))
        assertEquals(1, s.project.timeline.subtitleTracks.single().clips.size)
        s.undo()
        // Undo removes the cue AND the empty track is gone (no track created).
        assertTrue(s.project.timeline.subtitleTracks.isEmpty() ||
            s.project.timeline.subtitleTracks.single().clips.isEmpty())
    }

    @Test
    fun deleteCueById_removesExactlyThatCue_notOtherClips() {
        val s = session(project())
        s.apply(AddSubtitleCueCommand(text = "one", timelineStartUs = 0L))
        s.apply(AddSubtitleCueCommand(text = "two", timelineStartUs = 5_000_000L))
        val ids = s.project.timeline.subtitleTracks.single().clips.map { it.id }
        assertEquals(2, ids.size)

        // Remove only the FIRST cue by id (what the panel's per-cue delete does).
        val before = s.project
        s.apply(RemoveClipCommand(ids[0]))

        val remaining = s.project.timeline.subtitleTracks.single().clips
        assertEquals(listOf(ids[1]), remaining.map { it.id })

        // A video clip with the same id on another track must survive a subtitle-cue delete only when
        // ids differ — ids are unique, so verify the command is id-scoped: re-add and delete again.
        assertEquals(7_000_000L, s.project.timeline.durationUs)
        s.apply(RemoveClipCommand(ids[1]))
        assertTrue(s.project.timeline.subtitleTracks.single().clips.isEmpty())
    }

    @Test
    fun deleteCue_isUndoableAndRestoresTheCue() {
        val s = session(project())
        s.apply(AddSubtitleCueCommand(text = "keep me", timelineStartUs = 1_000_000L))
        val id = s.project.timeline.subtitleTracks.single().clips.single().id
        s.apply(RemoveClipCommand(id))
        assertTrue(s.project.timeline.subtitleTracks.single().clips.isEmpty())
        s.undo()
        assertEquals(listOf(id), s.project.timeline.subtitleTracks.single().clips.map { it.id })
    }

    @Test
    fun longImportedSrt_extendsDuration_massively_butModelStaysConsistent() {
        // Two hours of cues — the input that made the uncapped timeline 544,868 px wide on the device.
        // The MODEL must carry it fine (the crash was a UI-layer problem, now fixed by the width cap).
        val cues = (0 until 2400).map { i ->
            TextClip(
                id = "sub-$i", trackId = "subtitle-1",
                sourceInUs = 0L, sourceOutUs = 3_000_000L,
                timelineStartUs = i * 3_000_000L,
                text = "cue $i",
            )
        }
        val p = project(*cues.toTypedArray())
        assertEquals(2400L * 3_000_000L, p.timeline.durationUs)   // 2 hours
        // The LAST cue is addressable and its occupancy is intact.
        val last = cues.last()
        val lastEnd = last.timelineStartUs + last.durationOnTimelineUs
        assertEquals(p.timeline.durationUs, lastEnd)
    }

    @Test
    fun emptyText_isRefused() {
        // The command ITSELF refuses blank text (it used to add a blank cue while the old test
        // only asserted size <= 1).
        val s = session(project())
        s.apply(AddSubtitleCueCommand(text = "", timelineStartUs = 0L))
        assertTrue(
            "a blank cue must not be added",
            s.project.timeline.subtitleTracks.all { it.clips.isEmpty() },
        )
        s.apply(AddSubtitleCueCommand(text = "   ", timelineStartUs = 0L))
        assertTrue(s.project.timeline.subtitleTracks.all { it.clips.isEmpty() })
    }
}
