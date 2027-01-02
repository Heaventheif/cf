package app.clipforge.core.model.command

import app.clipforge.core.model.project.TextStyle
import app.clipforge.core.model.serialization.TestProjects
import app.clipforge.core.model.subtitles.SubtitleParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TextCommandsTest {

    @Test
    fun addTextClip_thenUndo() {
        val session = EditingSession(TestProjects.sampleProject().let {
            it.copy(timeline = it.timeline.copy(textTracks = emptyList()))
        })
        session.apply(AddTextClipCommand("Title", timelineStartUs = 1_000_000L))
        val track = session.project.timeline.textTracks.first { it.id == "text-1" }
        assertEquals(1, track.clips.size)
        assertEquals("Title", track.clips[0].text)
        session.undo()
        assertTrue(session.project.timeline.textTracks.all { it.clips.isEmpty() })
    }

    @Test
    fun updateTextClip_textAndStyle_undo() {
        val session = EditingSession(TestProjects.sampleProject().let {
            it.copy(timeline = it.timeline.copy(textTracks = emptyList()))
        })
        session.apply(AddTextClipCommand("Original", timelineStartUs = 0L))
        val clipId = session.project.timeline.textTracks[0].clips[0].id

        val bold = TextStyle(fontSizeSp = 24f, colorHex = "#FF0000")
        session.apply(UpdateTextClipCommand(clipId, text = "Changed", style = bold))
        val updated = session.project.timeline.textTracks[0].clips[0]
        assertEquals("Changed", updated.text)
        assertEquals(24f, updated.style.fontSizeSp, 0.01f)

        session.undo()
        assertEquals("Original", session.project.timeline.textTracks[0].clips[0].text)
    }

    @Test
    fun importSubtitles_eachCueBecomesClip() {
        val session = EditingSession(TestProjects.sampleProject().let {
            it.copy(timeline = it.timeline.copy(subtitleTracks = emptyList()))
        })
        val cues = listOf(
            SubtitleParser.Cue(1_000_000L, 3_000_000L, "one"),
            SubtitleParser.Cue(4_000_000L, 6_000_000L, "two"),
            SubtitleParser.Cue(7_000_000L, 9_000_000L, "three"),
        )
        session.apply(ImportSubtitlesCommand(cues))
        val track = session.project.timeline.subtitleTracks.first { it.id == "subtitle-1" }
        assertEquals(3, track.clips.size)
        assertEquals("one", track.clips[0].text)
        assertEquals(1_000_000L, track.clips[0].timelineStartUs)
        assertEquals(2_000_000L, track.clips[0].durationOnTimelineUs)
        session.undo()
        assertTrue(session.project.timeline.subtitleTracks.all { it.clips.isEmpty() })
    }

    @Test
    fun applyStyleToAll_overridesAndUndoes() {
        val session = EditingSession(TestProjects.sampleProject().let {
            it.copy(timeline = it.timeline.copy(subtitleTracks = emptyList()))
        })
        session.apply(ImportSubtitlesCommand(listOf(
            SubtitleParser.Cue(0L, 2_000_000L, "a"),
            SubtitleParser.Cue(2_000_000L, 4_000_000L, "b"),
        )))
        val yellow = TextStyle(colorHex = "#FFFF00", fontSizeSp = 18f)
        session.apply(ApplyStyleToAllSubtitlesCommand(yellow))
        session.project.timeline.subtitleTracks[0].clips.forEach {
            assertEquals("#FFFF00", it.style.colorHex)
        }
        session.undo()
        assertTrue(session.project.timeline.subtitleTracks[0].clips.any { it.style.colorHex != "#FFFF00" })
    }
}
