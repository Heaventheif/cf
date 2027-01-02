package app.clipforge.core.model.command

import app.clipforge.core.model.serialization.TestProjects
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F0-5 unit coverage: two consecutive trims through the SAME relative-window logic
 * EditorViewModel now uses (window resets to 0..newDuration after each applied trim).
 */
class ConsecutiveTrimTest {

    /** Mirrors EditorViewModel.applyTrim: absolute in/out + window reset. */
    private data class TrimWindow(var inUs: Long, var outUs: Long) {
        val durationUs: Long get() = outUs - inUs
    }

    private fun applyTrimFromFractions(
        session: EditingSession,
        clipId: String,
        window: TrimWindow,
        inFraction: Float,
        outFraction: Float,
    ) {
        val clip = session.project.timeline.videoTracks[0].clips.first { it.id == clipId }
        // Snapshot the window duration BEFORE mutating — mirrors the ViewModel
        // where durationUs is a stored field independent of trimInUs/trimOutUs.
        val duration = window.durationUs
        // Drag phase: fractions are relative to the CURRENT window.
        window.inUs = (inFraction * duration).toLong()
        window.outUs = (outFraction * duration).toLong().coerceAtLeast(window.inUs + 1)
        // Apply phase: convert to absolute source positions ONCE.
        val newIn = clip.sourceInUs + window.inUs
        val newOut = clip.sourceInUs + window.outUs
        session.apply(TrimClipCommand(clipId, newIn, newOut))
        // Window resets to the new trimmed region.
        val updated = session.project.timeline.videoTracks[0].clips.first { it.id == clipId }
        window.inUs = 0L
        window.outUs = updated.sourceOutUs - updated.sourceInUs
    }

    @Test
    fun twoConsecutiveTrims_secondTrimComputedFromFirstResult() {
        val session = EditingSession(TestProjects.sampleProject())
        val clipId = session.project.timeline.videoTracks[0].clips[0].id
        // Source: 0..10s.
        val window = TrimWindow(0L, 10_000_000L)

        // First trim: keep the middle 50%..100% → absolute 5s..10s.
        applyTrimFromFractions(session, clipId, window, inFraction = 0.5f, outFraction = 1.0f)
        var clip = session.project.timeline.videoTracks[0].clips[0]
        assertEquals(5_000_000L, clip.sourceInUs)
        assertEquals(10_000_000L, clip.sourceOutUs)
        assertEquals(5_000_000L, window.durationUs)   // window recomputed

        // Second trim: cut 20% off the start of the NEW window → 6s..10s.
        applyTrimFromFractions(session, clipId, window, inFraction = 0.2f, outFraction = 1.0f)
        clip = session.project.timeline.videoTracks[0].clips[0]
        assertEquals(6_000_000L, clip.sourceInUs)
        assertEquals(10_000_000L, clip.sourceOutUs)
        assertEquals(4_000_000L, window.durationUs)
    }

    @Test
    fun twoConsecutiveTrims_undoTwice_restoresOriginalClip() {
        val session = EditingSession(TestProjects.sampleProject())
        val clipId = session.project.timeline.videoTracks[0].clips[0].id
        val original = session.project.timeline.videoTracks[0].clips[0]
        val window = TrimWindow(0L, 10_000_000L)

        applyTrimFromFractions(session, clipId, window, 0.5f, 1.0f)
        applyTrimFromFractions(session, clipId, window, 0.2f, 0.9f)

        session.undo()
        session.undo()
        val restored = session.project.timeline.videoTracks[0].clips[0]
        assertEquals(original.sourceInUs, restored.sourceInUs)
        assertEquals(original.sourceOutUs, restored.sourceOutUs)
    }

    @Test
    fun trimWindow_neverExceedsSourceBounds() {
        val session = EditingSession(TestProjects.sampleProject())
        val clipId = session.project.timeline.videoTracks[0].clips[0].id
        val window = TrimWindow(0L, 10_000_000L)

        applyTrimFromFractions(session, clipId, window, 0.5f, 1.0f)
        // Third trim: fractions clamp inside the current window only.
        applyTrimFromFractions(session, clipId, window, 0.0f, 1.0f)
        val clip = session.project.timeline.videoTracks[0].clips[0]
        assertTrue(clip.sourceInUs >= 0L)
        assertTrue(clip.sourceOutUs <= 10_000_000L)
        assertTrue(clip.sourceOutUs > clip.sourceInUs)
    }
}
