package app.clipforge.media.rendering.gl

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The EXPORT decoder's frame-selection rule — the pure decision [VideoFrameDecoder] applies
 * when a decoded frame's pts arrives.
 *
 * THE defect: the export decoder rendered the FIRST frame with pts >= the wanted source time,
 * while the PREVIEW uses the FrameSelector/FreezeFrameRule nearest-frame window
 * (pts <= target + half frame). The two backends therefore show DIFFERENT frames whenever a
 * target falls between two source frames — and every GL export frame choice shifted by up to
 * half a frame.
 *
 * The fix routes the render decision through [FreezeFrameRule.decide] — the same rule the
 * preview applies — via the pure [VideoFrameDecoder.shouldRenderFrame] (graduated to the
 * default via [VideoFrameDecoder.PARITY_FRAME_SELECTION]; see [VideoFrameDecoder]).
 */
class VideoFrameDecoderSelectionTest {

    // ───────────────────── 29.97 fps (NTSC): frameDur 33367µs, half 16683µs ─────────────────────

    @Test
    fun `ntsc frame before the window start renders - it is the nearest frame`() {
        // Target 500_000µs; half window 16683µs. A frame at 483_333µs (the 14th NTSC frame)
        // is within [.., 516_667] — the nearest frame to 500_000. The OLD rule
        // (pts >= target) SKIPPED it and took 516_700 instead — one frame late.
        val half = FreezeFrameRule.halfWindowUs(FreezeFrameRule.frameDurationUs(30))
        assertTrue(VideoFrameDecoder.shouldRenderFrame(ptsUs = 483_333L, targetUs = 500_000L, half))
    }

    @Test
    fun `ntsc frame inside the window renders`() {
        val half = FreezeFrameRule.halfWindowUs(FreezeFrameRule.frameDurationUs(30))
        assertTrue(VideoFrameDecoder.shouldRenderFrame(ptsUs = 500_000L, targetUs = 500_000L, half))
        assertTrue(VideoFrameDecoder.shouldRenderFrame(ptsUs = 510_000L, targetUs = 500_000L, half))
    }

    @Test
    fun `ntsc frame past the window does not render`() {
        val half = FreezeFrameRule.halfWindowUs(FreezeFrameRule.frameDurationUs(30))
        // 516_700 > 500_000 + 16_683 = 516_683 — just past the window: stop here.
        assertFalse(VideoFrameDecoder.shouldRenderFrame(ptsUs = 516_700L, targetUs = 500_000L, half))
    }

    // ───────────────────── 24 fps: frameDur 41667µs, half 20833µs ─────────────────────

    @Test
    fun `24fps frame before the target renders when within the half window`() {
        val half = FreezeFrameRule.halfWindowUs(FreezeFrameRule.frameDurationUs(24))
        // Target 1_000_000µs; the 24 fps frames around it: 979_167 and 1_020_833. The
        // nearest is 1_020_833 (20_833 away) vs 979_167 (20_833 away) — a TIE; the window
        // rule takes the EARLIEST within the window (preview semantics: Hold, then Stop).
        assertTrue(VideoFrameDecoder.shouldRenderFrame(ptsUs = 979_167L, targetUs = 1_000_000L, half))
        assertFalse(VideoFrameDecoder.shouldRenderFrame(ptsUs = 1_020_834L, targetUs = 1_000_000L, half))
    }

    @Test
    fun `24fps sequence straddling the target - exactly the in-window frames render`() {
        val half = FreezeFrameRule.halfWindowUs(FreezeFrameRule.frameDurationUs(24))
        val target = 1_250_000L
        // Frames .. 1_208_333, 1_250_000, 1_291_667 .. — window ends at 1_270_833.
        assertTrue(VideoFrameDecoder.shouldRenderFrame(1_208_333L, target, half))   // inside
        assertTrue(VideoFrameDecoder.shouldRenderFrame(1_250_000L, target, half))   // exact
        assertFalse(VideoFrameDecoder.shouldRenderFrame(1_291_667L, target, half))  // past
    }

    // ───────────────────── the parity delta the fix closes ─────────────────────

    @Test
    fun `the old pts-greater-or-equal rule differs from the window rule - the delta`() {
        // For a target at 500_000 with NTSC frames 483_333/516_700: OLD picks 516_700
        // (first pts >= target), the window rule picks 483_333 (nearest). Both cannot be
        // right — the preview shows 483_333 (FrameSelector), so the export must too.
        val half = FreezeFrameRule.halfWindowUs(FreezeFrameRule.frameDurationUs(30))
        val oldRuleRenders = 516_700L >= 500_000L
        val windowRuleRenders = VideoFrameDecoder.shouldRenderFrame(516_700L, 500_000L, half)
        assertTrue(oldRuleRenders)                 // the old rule took this frame…
        assertFalse(windowRuleRenders)              // …but the window rule rejects it.
    }

    // ───────────────────── the FreezeFrameRule equivalence (the ONE rule) ─────────────────────

    @Test
    fun `shouldRenderFrame is exactly FreezeFrameRule decide-hold`() {
        // The decision must BE the preview rule — not a reimplementation. Hold ⇒ render the
        // candidate; Stop ⇒ don't.
        val half = FreezeFrameRule.halfWindowUs(FreezeFrameRule.frameDurationUs(30))
        listOf(0L, 100_000L, 483_333L, 500_000L, 516_683L, 516_700L, 900_000L).forEach { pts ->
            val decision = FreezeFrameRule.decide(pts, 500_000L, half)
            val renders = VideoFrameDecoder.shouldRenderFrame(pts, 500_000L, half)
            assertEquals(
                "pts $pts",
                decision == FreezeFrameRule.Action.Hold,
                renders,
            )
        }
    }

    private fun assertEquals(msg: String, expected: Boolean, actual: Boolean) {
        org.junit.Assert.assertEquals(msg, expected, actual)
    }

    // ───────────────────── the flag ─────────────────────

    @Test
    fun `the parity flag is graduated ON - the window rule is the default`() {
        // PARITY_FRAME_SELECTION graduated to true: the window rule now ships as the
        // default (device parity re-verified; see documents/VERIFICATION.md). The flag
        // remains as an emergency rollback switch.
        assertTrue(VideoFrameDecoder.PARITY_FRAME_SELECTION)
    }
}
