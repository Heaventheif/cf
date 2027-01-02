package app.clipforge.feature.editor

import androidx.test.core.app.ApplicationProvider
import app.clipforge.core.model.command.EditingSession
import app.clipforge.core.model.serialization.TestProjects
import app.clipforge.feature.home.ProjectThumbnailCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * UI/UX plan round — pure-logic regression guards:
 *
 *  1. updateTrimIn clamp: the Trim Start slider can never cross Trim End (applyTrim silently
 *     discarded such edits before).
 *  2. snapTrimDelta: magnetic trim snapping to playhead/neighbor edges, bounds-safe.
 *  3. slicePeaks: the in-memory full-envelope → clip-window slice (zero re-decode on trim).
 *  4. ProjectThumbnailCache versioned key: same cover path, regenerated file → fresh decode.
 */
@RunWith(RobolectricTestRunner::class)
class UiUxPlanPureLogicTest {

    private val scope = CoroutineScope(SupervisorJob())

    @After
    fun tearDown() {
        scope.cancel()
    }

    // ───────────────────── 1. Trim Start clamp ─────────────────────

    private class TrimHarness(
        val controller: TimelineInteractionController,
        val state: MutableStateFlow<UiState>,
    )

    private fun trimHarness(): TrimHarness {
        val session = EditingSession(TestProjects.sampleProject())
        val state = MutableStateFlow(UiState())
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val controller = TimelineInteractionController(
            session = TestEditorSession.of(session),
            env = editorContextForTest(context),
            freezeFrame = app.clipforge.media.rendering.gl.FreezeFrameExtractor(context),
            scope = scope,
            state = state,
            inspector = TimelineSelectionInspector(),
            edits = FakeEditCommands(),
            selection = FakeSelectionAccess(),
            // updateTrimIn falls back to trimWindowUs
            playback = FakePlaybackAccess(
                positionUs = { state.value.positionUs },
                frameDuration = { 33_333L },
            ),
        )
        return TrimHarness(controller, state)
    }

    @Test
    fun `trim start slider cannot cross the trim out point`() {
        val h = trimHarness()
        // Fallback window: 10 s. Out point at 4 s — dragging Start to 100 % must clamp to 3.999 s
        // (applyTrim silently discarded a Start-past-End edit before; the visible value IS the
        // committed value).
        h.state.value = h.state.value.copy(
            trimWindowUs = 10_000_000L,
            trimInUs = 0L,
            trimOutUs = 4_000_000L,
        )

        h.controller.updateTrimIn(1.0f)
        assertEquals(3_999_999L, h.state.value.trimInUs)
    }

    @Test
    fun `trim start slider stays free below the out point`() {
        val h = trimHarness()
        h.state.value = h.state.value.copy(
            trimWindowUs = 10_000_000L,
            trimInUs = 0L,
            trimOutUs = 4_000_000L,
        )

        h.controller.updateTrimIn(0.2f)   // 2 s — below the out point, untouched.
        assertEquals(2_000_000L, h.state.value.trimInUs)
    }

    // ───────────────────── 2. Magnetic trim snap ─────────────────────

    @Test
    fun `trim edge snaps to the playhead within the pixel threshold`() {
        // 100 px/s ⇒ threshold 12 px = 120 ms. Candidate edge 80 ms below the playhead snaps;
        // the returned delta lands the edge EXACTLY on it.
        val snap = snapTrimDelta(
            isStart = true,
            candidateDeltaUs = 820_000f,          // edge would be at 0.82 s
            timelineStartUs = 0L,
            durationUs = 4_000_000L,
            sourceInUs = 0L,
            speed = 1.0,
            snapPointsUs = listOf(900_000L),      // the playhead at 0.9 s
            thresholdPx = 12f,
            pxPerSecondPx = 100f,
        )
        assertEquals(900_000f, snap.deltaUs)
        assertEquals(900_000L, snap.snapPointUs)
    }

    @Test
    fun `out-of-bounds snap target is rejected`() {
        // The playhead sits 100 ms LEFT of the clip's in-point (still INSIDE the 300 ms catch
        // threshold): the snapper catches it, but snapping there would push the in-point before
        // the timeline origin (maxLeft = 0) — the clamp bounds must reject the snap.
        val snap = snapTrimDelta(
            isStart = true,
            candidateDeltaUs = 0f,
            timelineStartUs = 1_000_000L,
            durationUs = 4_000_000L,
            sourceInUs = 0L,
            speed = 1.0,
            snapPointsUs = listOf(900_000L),
            thresholdPx = 30f,                     // 300 ms at 100 px/s — catches the 100 ms gap
            pxPerSecondPx = 100f,
        )
        assertEquals(0f, snap.deltaUs)
        assertNull(snap.snapPointUs)
    }

    @Test
    fun `free drag away from targets returns the clamped candidate`() {
        val snap = snapTrimDelta(
            isStart = false,
            candidateDeltaUs = 800_000f,
            timelineStartUs = 2_000_000L,
            durationUs = 4_000_000L,
            sourceInUs = 0L,
            speed = 1.0,
            snapPointsUs = listOf(20_000_000L),   // far away
            thresholdPx = 12f,
            pxPerSecondPx = 100f,
        )
        assertEquals(800_000f, snap.deltaUs)
        assertNull(snap.snapPointUs)
    }

    @Test
    fun `the clips own edges are never snap targets`() {
        // The only targets ARE the dragged edge itself (delta 0 = the clip's own start) and its
        // far end — both must be filtered by selfEdgesUs (a "caught" own start would report a
        // non-null snapPoint at 0).
        val snap = snapTrimDelta(
            isStart = true,
            candidateDeltaUs = 0f,
            timelineStartUs = 0L,
            durationUs = 4_000_000L,
            sourceInUs = 0L,
            speed = 1.0,
            snapPointsUs = listOf(0L, 4_000_000L),
            thresholdPx = 12f,
            pxPerSecondPx = 100f,
        )
        assertEquals(0f, snap.deltaUs)
        assertNull(snap.snapPointUs)
    }

    @Test
    fun `small drag steps pull the trim edge away from a snap target`() {
        // The playhead sits on the clip's out edge; 100 px/s, 12 px snap = 120 ms.
        var raw = 0f
        var shown = 0f
        repeat(10) {
            val (next, snap) = stepTrimDrag(
                isStart = false,
                rawDeltaUs = raw,
                dragDeltaUs = -30_000f,            // 3 px per event
                timelineStartUs = 0L,
                durationUs = 4_000_000L,
                sourceInUs = 0L,
                speed = 1.0,
                snapPointsUs = listOf(4_000_001L), // playhead, 1 µs off the own edge
                thresholdPx = 12f,
                pxPerSecondPx = 100f,
            )
            raw = next
            shown = snap.deltaUs
        }
        assertEquals(-300_000f, shown, 1f)
    }

    // ───────────────────── 3. Envelope slicing ─────────────────────

    @Test
    fun `slice maps the window onto the envelope with max per bucket`() {
        // Full file: 4 s, 8 buckets of 0.5 s. Clip window: 1.0..2.5 s → 3 buckets.
        val envelope = floatArrayOf(0.1f, 0.2f, 0.3f, 0.4f, 0.5f, 0.6f, 0.7f, 0.8f)
        val sliced = slicePeaks(envelope, 4_000_000L, 1_000_000L, 1_500_000L, 3)
        assertEquals(3, sliced.size)
        // Bucket 0 covers 1.0..1.5 s → envelope bucket 2 (0.5..1.0 s) → 0.3.
        assertEquals(0.3f, sliced[0], 1e-6f)
        // Bucket 1 covers 1.5..2.0 s → envelope bucket 3 → 0.4.
        assertEquals(0.4f, sliced[1], 1e-6f)
        // Bucket 2 covers 2.0..2.5 s → envelope bucket 4 → 0.5.
        assertEquals(0.5f, sliced[2], 1e-6f)
    }

    @Test
    fun `slice clamps a window that runs past the file end`() {
        val envelope = floatArrayOf(0.5f, 0.5f, 0.5f, 0.5f)
        val sliced = slicePeaks(envelope, 2_000_000L, 1_500_000L, 4_000_000L, 4)
        assertEquals(4, sliced.size)
        // The first bucket starts inside the file: it maps onto envelope bucket
        // floor(1.5 s / 2 s × 4) = 3 (the same index rule the test above pins) and must
        // read it exactly; the buckets that run past the end must merely stay non-zero.
        assertEquals(0.5f, sliced[0], 1e-6f)
        assertTrue(sliced.all { it > 0f })
    }

    @Test
    fun `slice never throws on degenerate input`() {
        // Empty envelope / zero duration / zero window: all-zero buckets of the requested size.
        assertEquals(3, slicePeaks(FloatArray(0), 1_000L, 0L, 500L, 3).size)
        assertTrue(slicePeaks(FloatArray(0), 1_000L, 0L, 500L, 3).all { it == 0f })
        assertEquals(3, slicePeaks(FloatArray(4), 0L, 0L, 0L, 3).size)
        assertTrue(slicePeaks(FloatArray(4), 1_000_000L, 0L, 1_000_000L, 3).all { it == 0f })
    }

    // ───────────────────── 4. Cover cache version key ─────────────────────

    @Test
    fun `cover cache key includes the content version`() {
        val k1 = ProjectThumbnailCache.key("/covers/p1.jpg", 1L)
        val k2 = ProjectThumbnailCache.key("/covers/p1.jpg", 2L)
        val k3 = ProjectThumbnailCache.key("/covers/p1.jpg", 1L)
        // Same path, new version ⇒ NEW key (the stale-cover bug was a path-only key).
        assertNotEquals(k1, k2)
        // Same path + same version ⇒ stable key (no needless re-decode).
        assertEquals(k1, k3)
        assertFalse(ProjectThumbnailCache.key("/covers/p1.jpg", 1L) == ProjectThumbnailCache.key("/covers/p2.jpg", 1L))
    }
}
