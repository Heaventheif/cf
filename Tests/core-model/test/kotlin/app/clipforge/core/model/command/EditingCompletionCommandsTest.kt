package app.clipforge.core.model.command

import app.clipforge.core.model.project.Keyframe
import app.clipforge.core.model.project.TextClip
import app.clipforge.core.model.project.TextStyle
import app.clipforge.core.model.project.Transform
import app.clipforge.core.model.project.TransitionInstance
import app.clipforge.core.model.serialization.TestProjects
import app.clipforge.core.model.subtitles.SubtitleParser
import app.clipforge.core.model.subtitles.SubtitleWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Spec §5 (transform + keyframe editing), §7 (subtitle cues), §10 (transition duration): the
 * new editing commands and the SRT/VTT writer.
 */
class EditingCompletionCommandsTest {

    // SubtitleWriter (§7: save subtitles as an independent SRT/VTT file)

    @Test
    fun subtitleWriter_srt_roundTrip() {
        val cues = listOf(
            SubtitleParser.Cue(1_500_000L, 4_000_000L, "Hello"),
            SubtitleParser.Cue(4_500_000L, 6_250_000L, "World\nSecond line"),
        )
        val srt = SubtitleWriter.write(cues, SubtitleWriter.Format.SRT)
        assertTrue(srt.contains("00:00:01,500 --> 00:00:04,000"))
        val parsed = SubtitleParser.parse(srt)
        assertEquals(2, parsed.cues.size)
        assertEquals(cues[0], parsed.cues[0])
        assertEquals(cues[1], parsed.cues[1])
        assertEquals(0, parsed.skippedLines)
    }

    @Test
    fun subtitleWriter_vtt_roundTrip() {
        val cues = listOf(
            SubtitleParser.Cue(0L, 2_000_000L, "Start"),
            SubtitleParser.Cue(61_500_000L, 64_000_000L, "Much later"),
        )
        val vtt = SubtitleWriter.write(cues, SubtitleWriter.Format.VTT)
        assertTrue(vtt.startsWith("WEBVTT"))
        assertTrue(vtt.contains("00:00:00.000 --> 00:00:02.000"))
        assertTrue(vtt.contains("00:01:01.500 --> 00:01:04.000"))
        val parsed = SubtitleParser.parse(vtt)
        assertEquals(cues, parsed.cues)
    }

    @Test
    fun subtitleWriter_formatForFileExtension() {
        assertEquals(SubtitleWriter.Format.VTT, SubtitleWriter.formatFor("subs.VTT"))
        assertEquals(SubtitleWriter.Format.VTT, SubtitleWriter.formatFor("subs.webvtt"))
        assertEquals(SubtitleWriter.Format.SRT, SubtitleWriter.formatFor("subs.srt"))
        // Unknown extension defaults to SRT.
        assertEquals(SubtitleWriter.Format.SRT, SubtitleWriter.formatFor("subs.txt"))
    }

    // AddSubtitleCueCommand (§7: add cues)

    @Test
    fun addSubtitleCue_addsAndUndoRemoves() {
        val session = EditingSession(TestProjects.sampleProject())
        session.apply(AddSubtitleCueCommand("Cue text", 1_000_000L, 2_500_000L))
        val track = session.project.timeline.subtitleTracks.first()
        assertEquals(1, track.clips.size)
        val cue = track.clips[0] as TextClip
        assertEquals("Cue text", cue.text)
        assertEquals(1_000_000L, cue.timelineStartUs)
        assertEquals(2_500_000L, cue.sourceOutUs - cue.sourceInUs)
        session.undo()
        assertTrue(session.project.timeline.subtitleTracks.isEmpty() ||
            session.project.timeline.subtitleTracks.all { it.clips.isEmpty() })
    }

    @Test
    fun addSubtitleCue_appendsSorted_andPersists() {
        val session = EditingSession(TestProjects.sampleProject())
        session.apply(AddSubtitleCueCommand("later cue", 5_000_000L))
        session.apply(AddSubtitleCueCommand("early cue", 1_000_000L))
        val restored = app.clipforge.core.model.serialization.ProjectSerialization.deserializeFile(
            app.clipforge.core.model.serialization.ProjectSerialization.serializeFile(session.project))
        val cues = restored.timeline.subtitleTracks.first().clips
        assertEquals(listOf(1_000_000L, 5_000_000L), cues.map { it.timelineStartUs })
    }

    // SetTransformCommand (§5.1)

    private fun transformProject() = TestProjects.sampleProject().let { p ->
        p.copy(timeline = p.timeline.copy(
            overlayTracks = listOf(
                app.clipforge.core.model.project.OverlayTrack(id = "ov-1", clips = listOf(
                    app.clipforge.core.model.project.OverlayClip(
                        id = "ovclip-1", trackId = "ov-1", sourceRef = "img-1",
                    )),
                ),
            ),
            textTracks = listOf(
                app.clipforge.core.model.project.TextTrack(id = "text-1", clips = listOf(
                    TextClip(id = "tclip-1", trackId = "text-1", sourceInUs = 0L,
                        sourceOutUs = 2_000_000L, text = "hi"),
                )),
            ),
        ))
    }

    @Test
    fun setTransform_updatesAllClipKinds_undoRestores() {
        val session = EditingSession(transformProject())
        val t = Transform(positionX = 0.25f, positionY = 0.75f, scale = 2f, rotationDegrees = 45f, opacity = 0.5f)
        session.apply(SetTransformCommand("clip-1", t))
        session.apply(SetTransformCommand("ovclip-1", t))
        session.apply(SetTransformCommand("tclip-1", t))

        val timeline = session.project.timeline
        assertEquals(t, timeline.videoTracks[0].clips[0].transform)
        assertEquals(t, timeline.overlayTracks[0].clips[0].transform)
        assertEquals(t, timeline.textTracks[0].clips[0].transform)

        session.undo(); session.undo(); session.undo()
        assertEquals(Transform(), session.project.timeline.videoTracks[0].clips[0].transform)
        assertEquals(Transform(), session.project.timeline.overlayTracks[0].clips[0].transform)
        assertEquals(Transform(), session.project.timeline.textTracks[0].clips[0].transform)
    }

    @Test
    fun setTransform_roundTripPersistence() {
        val session = EditingSession(transformProject())
        val t = Transform(scale = 1.5f, rotationDegrees = -30f)
        session.apply(SetTransformCommand("ovclip-1", t))
        val restored = app.clipforge.core.model.serialization.ProjectSerialization.deserializeFile(
            app.clipforge.core.model.serialization.ProjectSerialization.serializeFile(session.project))
        assertEquals(t, restored.timeline.overlayTracks[0].clips[0].transform)
    }

    // UpdateKeyframeCommand (§5.2: edit value / move in time)

    @Test
    fun updateKeyframe_valueAndTime_undoRestoresExact() {
        val session = EditingSession(TestProjects.sampleProject())
        val clipId = session.project.timeline.videoTracks[0].clips[0].id
        val kf = Keyframe(Keyframe.KeyframeProperty.SCALE, 1_000_000L, 1.0)
        session.apply(AddKeyframeCommand(clipId, kf))

        val moved = kf.copy(timeUs = 2_500_000L, value = 2.0)
        session.apply(UpdateKeyframeCommand(clipId, kf, moved))
        val kfs = session.project.timeline.videoTracks[0].clips[0].keyframes!!
        assertEquals(1, kfs.size)
        assertEquals(moved, kfs[0])

        session.undo()
        assertEquals(listOf(kf), session.project.timeline.videoTracks[0].clips[0].keyframes)
    }

    @Test
    fun updateKeyframe_reordersByTime() {
        val session = EditingSession(TestProjects.sampleProject())
        val clipId = session.project.timeline.videoTracks[0].clips[0].id
        session.apply(AddKeyframeCommand(clipId, Keyframe(Keyframe.KeyframeProperty.OPACITY, 4_000_000L, 0.2)))
        session.apply(AddKeyframeCommand(clipId, Keyframe(Keyframe.KeyframeProperty.OPACITY, 1_000_000L, 0.8)))
        // Move the EARLY keyframe past the late one.
        session.apply(UpdateKeyframeCommand(
            clipId,
            Keyframe(Keyframe.KeyframeProperty.OPACITY, 1_000_000L, 0.8),
            Keyframe(Keyframe.KeyframeProperty.OPACITY, 5_000_000L, 0.8),
        ))
        val times = session.project.timeline.videoTracks[0].clips[0].keyframes!!.map { it.timeUs }
        assertEquals(listOf(4_000_000L, 5_000_000L), times)
    }

    // SetTransitionDurationCommand (§10: duration editing)

    @Test
    fun setTransitionDuration_updatesRecord_undoRestores() {
        val session = EditingSession(TestProjects.sampleProject())
        val clipId = session.project.timeline.videoTracks[0].clips[0].id
        session.apply(SetTransitionCommand(
            clipId, TransitionInstance(id = "tr-1", typeId = "transition.fade", durationUs = 500_000L),
            isIncoming = false,
        ))
        session.apply(SetTransitionDurationCommand("tr-1", 1_200_000L))
        assertEquals(1_200_000L, session.project.transitions[0].durationUs)
        assertEquals("tr-1", session.project.timeline.videoTracks[0].clips[0].transitionOutId)

        session.undo()
        assertEquals(500_000L, session.project.transitions[0].durationUs)
        session.undo()
        assertTrue(session.project.transitions.isEmpty())
    }

    @Test
    fun setTransitionDuration_persists() {
        val session = EditingSession(TestProjects.sampleProject())
        val clipId = session.project.timeline.videoTracks[0].clips[0].id
        session.apply(SetTransitionCommand(
            clipId, TransitionInstance(id = "tr-1", typeId = "transition.slide"),
            isIncoming = false,
        ))
        session.apply(SetTransitionDurationCommand("tr-1", 900_000L))
        val restored = app.clipforge.core.model.serialization.ProjectSerialization.deserializeFile(
            app.clipforge.core.model.serialization.ProjectSerialization.serializeFile(session.project))
        assertNotNull(restored.transitions.firstOrNull { it.durationUs == 900_000L })
    }

    // ApplyStyleToAllSubtitlesCommand (§7: styling)

    @Test
    fun applyStyleToAllSubtitles_andUndo() {
        val session = EditingSession(TestProjects.sampleProject())
        session.apply(AddSubtitleCueCommand("one", 0L))
        session.apply(AddSubtitleCueCommand("two", 3_000_000L))
        val style = TextStyle(fontSizeSp = 34f, colorHex = "#FFEB3B", bold = true)
        session.apply(ApplyStyleToAllSubtitlesCommand(style))
        session.project.timeline.subtitleTracks.first().clips.forEach {
            assertEquals(style, (it as TextClip).style)
        }
        session.undo()
        session.project.timeline.subtitleTracks.first().clips.forEach {
            assertTrue((it as TextClip).style != style)
        }
    }
}
