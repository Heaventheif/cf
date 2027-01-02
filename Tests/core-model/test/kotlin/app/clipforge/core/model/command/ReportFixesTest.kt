package app.clipforge.core.model.command

import app.clipforge.core.model.project.Canvas
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.ProjectMetadata
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.project.VideoSource
import app.clipforge.core.model.project.VideoTrack
import app.clipforge.core.model.project.Timeline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regression tests for the static-review report (BUG 1, 3, 6). */
class ReportFixesTest {

    private fun empty() = EditorProject(metadata = ProjectMetadata("p", "t", 0L, 0L))

    private fun vertical() = VideoSource(
        id = "v", uri = "content://v", displayName = "v.mp4",
        durationUs = 5_000_000L, width = 1080, height = 1920, fps = 30.0,
    )

    @Test
    fun `explicit 16x9 canvas is NOT replaced by the first clip`() {
        val session = EditingSession(empty())
        session.apply(SetCanvasCommand(Canvas.AspectRatio.R16_9, 1080))   // == the default sentinel by value
        session.apply(AddVideoClipCommand(vertical()))
        assertEquals(1920, session.project.canvas.width)
        assertEquals(1080, session.project.canvas.height)
        assertTrue(session.project.canvasChosen)
    }

    @Test
    fun `untouched canvas is still defined by the first clip`() {
        val session = EditingSession(empty())
        session.apply(AddVideoClipCommand(vertical()))
        assertEquals(1080, session.project.canvas.width)
        assertEquals(1920, session.project.canvas.height)
        assertFalse(session.project.canvasChosen)
    }

    @Test
    fun `undoing a canvas choice restores the not-chosen flag`() {
        val session = EditingSession(empty())
        session.apply(SetCanvasCommand(Canvas.AspectRatio.R16_9, 1080))
        session.undo()
        assertFalse(session.project.canvasChosen)
    }

    private fun clip(id: String, start: Long, dur: Long, enabled: Boolean = true) = VideoClip(
        id = id, trackId = "t", sourceRef = "s", sourceInUs = 0, sourceOutUs = dur,
        timelineStartUs = start, enabled = enabled,
    )

    @Test
    fun `rendered duration ignores disabled tail clip and hidden tracks`() {
        val tl = Timeline(
            videoTracks = listOf(
                VideoTrack("t", clips = listOf(clip("a", 0, 4_000_000), clip("b", 4_000_000, 6_000_000, enabled = false))),
                VideoTrack("h", clips = listOf(clip("c", 0, 20_000_000)), hidden = true),
            ),
        )
        // durationUs stays the STRUCTURAL end of the last clip (editing math / serialization) — it
        // deliberately still counts the hidden track's 20 s clip and the disabled tail.
        assertEquals(20_000_000L, tl.durationUs)
        // Disabled tail clip (4–10 s) and the hidden track are skipped: only clip "a"
        // (0–4 s) renders — exactly what preview + export produce.
        assertEquals(4_000_000L, tl.renderedDurationUs)
    }
}
