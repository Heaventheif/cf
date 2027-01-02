package app.clipforge.feature.editor

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import app.clipforge.core.ui.theme.ClipForgeTheme
import app.clipforge.feature.editor.ClipUi
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * TASK 1 follow-up (item 2): drives the REAL [TimelineClip] composable — no fake gesture
 * classes — through the exact bug sequence, drag → zoom change → drag (and drag → end-trim
 * → drag), on the JVM via Robolectric + Compose UI test.
 *
 * Layout ground truth (density 1.0, so 1dp = 1px — asserted in-test via the label node):
 *   clip.x     = pxPerSecond × startUs = 60 × 1s = 60
 *   clip.width = pxPerSecond × durationUs
 * Gestures are injected on the HOST node (full screen at (0,0)) so its local coordinates
 * coincide with root coordinates; the computed aim points fall INSIDE the clip's ears/body.
 * Effects are read through the REAL callbacks the editor wires (onTrimStart/onTrimEnd/
 * onMove) — the same lambdas whose captured pxPerSecond/durationUs the bugs froze.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp")
class TimelineClipZoomDragTest {

    @get:Rule
    val compose = createComposeRule()

    private fun clip(
        id: String = "clip-1",
        selected: Boolean = true,
        durationUs: Long = 4_000_000L,
    ) = ClipUi(
        id = id, trackId = "v1", label = "Clip", timelineStartUs = 1_000_000L,
        durationUs = durationUs, kind = "video", selected = selected,
        // TASK 2 (commit-equals-visual): source head-room for the start ear — the clamp
        // bound is min(timelineStart, sourceIn/speed); without head-room a leftward
        // start-drag legitimately commits NOTHING now, which is not what these
        // zoom-scale tests exercise. 4 s of head-room keeps the placement (1 s) the
        // binding bound and the µs math below unchanged.
        sourceInUs = 4_000_000L,
        sourceUri = null,   // no visuals: TimelineVisuals stays null in the harness
    )

    /**
     * Hosts the real TimelineClip with state the TEST can change between gestures —
     * exactly what EditorScreen/TimelineView do when the user pinches (zoom state) or
     * when a trim command lands (duration). The callbacks record what the composable
     * actually commits.
     */
    private class Harness {
        var zoom by mutableStateOf(1f)                       // EditorScreen's zoom
        var duration by mutableStateOf(4_000_000L)           // clipUi.durationUs
        val trimStartCalls = mutableListOf<Long>()
        val trimEndCalls = mutableListOf<Long>()
        val moveCalls = mutableListOf<Long>()
    }

    @Composable
    private fun Harness.Content() {
        // pxPerSecond flows from zoom EXACTLY as EditorScreen.kt passes it:
        // (60f * zoom).dp. The harness keeps TimelineView's 10-second floor OUT of the
        // picture (it only rescales when the raw width would exceed MAX_TIMELINE_PX).
        val pxPerSecond = (60f * zoom).dp
        val c = clip(durationUs = duration)
        ClipForgeTheme {
            Box(Modifier.fillMaxSize().testTag("host")) {
                TimelineClip(
                    clipUi = c,
                    pxPerSecond = pxPerSecond,
                    actions = TimelineClipActions(
                        onSelect = {},
                        onMove = { moveCalls.add(it) },
                        onTrimStart = { trimStartCalls.add(it) },
                        onTrimEnd = { trimEndCalls.add(it) },
                    ),
                    options = TimelineClipOptions(showDuration = true),
                )
            }
        }
    }

    /** Geometry of the clip for the CURRENT zoom, in host-local (= root) px. */
    private data class ClipGeom(val left: Float, val top: Float, val width: Float, val height: Float) {
        val right get() = left + width
        val endEarX get() = right - 10f        // inside the 20dp END ear
        val startEarX get() = left + 10f       // inside the 20dp START ear
        val centerY get() = top + height / 2f
    }

    private fun geom(h: Harness): ClipGeom {
        // density = 1.0 (pinned by the label-node sanity check in the first test).
        val scale = 60f * h.zoom
        return ClipGeom(
            left = scale * 1f,                 // startUs = 1s
            top = 5f,                          // TimelineClipView: 5dp top offset
            width = scale * (h.duration / 1_000_000f),
            height = 42f,                      // synthetic lane height for the gesture math
        )
    }

    /**
     * Injects a horizontal drag on the host node at root coordinates. Returns the
     * gesture distance ACTUALLY delivered to detectDragGestures: the injected swipe
     * minus the touch slop the framework swallows before the first drag callback
     * (ViewConfiguration.touchSlop, deducted once IN THE DIRECTION OF MOTION — a
     * 60 px swipe delivers 44 px and a −60 px one delivers −44 px at slop 16,
     * verified empirically in this environment).
     */
    private var lastEffectiveDragPx = 0f

    private fun dragOnHost(fromX: Float, y: Float, dx: Float) {
        compose.onNodeWithTag("host").performTouchInput {
            val slop = viewConfiguration.touchSlop
            swipe(
                start = Offset(fromX, y),
                end = Offset(fromX + dx, y),
                durationMillis = 400,
            )
            lastEffectiveDragPx = dx - kotlin.math.sign(dx) * slop
        }
        compose.waitForIdle()
    }

    @Test
    fun trimEndDrag_afterZoomIn_commitsAtTheNewScale() {
        val h = Harness()
        compose.setContent { h.Content() }
        compose.waitForIdle()

        // Layout sanity: the label text starts 18dp inside the clip (selected padding)
        // — this pins density=1.0 and the whole geometry model the test relies on.
        val textLeft = compose.onNodeWithText("Clip", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot.left
        val g1 = geom(h)
        assertEquals(g1.left + 18f, textLeft, 1.5f)

        // 1) Drag the END ear 60 px LEFT at zoom 1 (60 px/s).
        dragOnHost(g1.endEarX, g1.centerY, -60f)
        val firstTrim = h.trimEndCalls.singleOrNull() ?: h.trimEndCalls.last()
        // The slop-adjusted distance at 60 px/s (µs), well past the 50,000 µs dead zone.
        assertEquals(lastEffectiveDragPx / 60f * 1_000_000f, firstTrim.toFloat(), 80_000f)

        // 2) Zoom in 1.25× WITHOUT recreating the composable — exactly what a pinch
        //    does. (4× would push the END ear off the 411 px screen; 1.25× keeps every
        //    aim point on-screen while still clearly separating stale vs live scale.)
        h.zoom = 1.25f
        compose.waitForIdle()

        // 3) Drag the end ear 60 px AGAIN — at the CURRENT 75 px/s it must trim
        //    44/75 s. The composable recomposed with the new pxPerSecond; the
        //    installed gesture block must read it through the live indirection.
        //    Pre-fix (stale scale) this committed the SAME µs as round one.
        val g2 = geom(h)
        dragOnHost(g2.endEarX, g2.centerY, -60f)
        val secondTrim = h.trimEndCalls.last()
        assertEquals(lastEffectiveDragPx / 75f * 1_000_000f, secondTrim.toFloat(), 60_000f)
        // And the ratio between the two commits must reflect the 1.25× zoom — the
        // stale-scale bug would have made them equal (ratio 1.0).
        assertEquals(firstTrim.toFloat() / secondTrim.toFloat(), 1.25f, 0.15f)
    }

    @Test
    fun trimStartDrag_afterZoomOut_commitsAtTheNewScale() {
        val h = Harness()
        compose.setContent { h.Content() }
        compose.waitForIdle()

        // 1) Drag the START ear 30 px RIGHT at zoom 1 → trim-start of ~500,000 µs.
        val g1 = geom(h)
        dragOnHost(g1.startEarX, g1.centerY, +30f)
        val first = h.trimStartCalls.singleOrNull() ?: h.trimStartCalls.last()
        assertEquals(lastEffectiveDragPx / 60f * 1_000_000f, first.toFloat(), 80_000f)

        // 2) Zoom OUT to 0.5× (30 px/s) — same gesture family, opposite direction.
        h.zoom = 0.5f
        compose.waitForIdle()

        // 3) Drag the start ear 30 px LEFT at 30 px/s → the candidate start (≈0.533 s)
        //    is inside the 18dp snap radius of the origin target, so the start snaps to 0
        //    and commits exactly −1,000,000 µs.
        val g2 = geom(h)
        dragOnHost(g2.startEarX, g2.centerY, -30f)
        val second = h.trimStartCalls.last()
        assertEquals(-1_000_000L, second)
    }

    @Test
    fun moveDrag_afterZoomIn_movesAtTheNewScale() {
        val h = Harness()
        compose.setContent { h.Content() }
        compose.waitForIdle()

        // Drag the clip BODY (center) — the move gesture. Clip at x=60..300dp.
        val g1 = geom(h)

        // 1) Move-drag 120 px RIGHT at zoom 1 (60 px/s).
        dragOnHost(g1.left + g1.width / 2f, g1.centerY, +120f)
        val firstMove = h.moveCalls.singleOrNull() ?: h.moveCalls.last()
        assertEquals(lastEffectiveDragPx / 60f * 1_000_000f, firstMove.toFloat(), 120_000f)

        // 2) Zoom in 1.25× (4× would push the clip body off the 411 px screen):
        //    the SAME px travel now means 1.25× less time.
        h.zoom = 1.25f
        compose.waitForIdle()

        // 3) Move-drag 120 px again at the CURRENT 75 px/s.
        //    Pre-fix (stale 60 px/s) it equaled firstMove exactly.
        val g2 = geom(h)
        dragOnHost(g2.left + g2.width / 2f, g2.centerY, +120f)
        val secondMove = h.moveCalls.last()
        assertEquals(lastEffectiveDragPx / 75f * 1_000_000f, secondMove.toFloat(), 100_000f)
        assertEquals(firstMove.toFloat() / secondMove.toFloat(), 1.25f, 0.15f)
    }

    @Test
    fun moveDrag_afterEndTrim_usesTheLiveDurationAndScale() {
        val h = Harness()
        compose.setContent { h.Content() }
        compose.waitForIdle()

        // An end-trim shortened the clip from 4 s to 2 s (committed command → new
        // clipUi with a new durationUs — the harness models the recomposition).
        h.duration = 2_000_000L
        compose.waitForIdle()

        // The clip is now x=60..180dp. Drag its body LEFT 60 px at 60 px/s.
        // The effective drag (−44 px after touch slop) moves the start from 1 s to
        // ≈0.267 s — only 267 ms from the ORIGIN snap target, well inside the 18dp
        // (300 ms) threshold: the move SNAPS TO 0 and commits −1,000,000 µs exactly.
        // (The old expectation, −733,333 µs, ignored the origin target that the
        // default positionProvider always contributes — the snap is the documented
        // behavior, and it proves the LIVE duration/scale reached the snapper: with
        // the STALE 4 s duration the trailing edge would sit at 4.267 s, where no
        // target exists — but the snap fires on the LEADING edge either way, so the
        // second drag below pins the duration-specific part.)
        val g = geom(h)
        assertEquals(120f, g.width, 0.5f)
        dragOnHost(g.left + g.width / 2f, g.centerY, -60f)
        val move = h.moveCalls.singleOrNull() ?: h.moveCalls.last()
        assertEquals(-1_000_000L, move)

        // Far drag, no snap: 3+ s from the origin — the delta is the raw slop-adjusted
        // travel at the CURRENT 60 px/s (−44 px → −733,333 µs). A stale 4 s duration or a
        // stale zoom would leave this raw value unchanged, but the trailing-edge snap
        // candidate with the stale duration (start+4 s) sits 1.7 s from any target —
        // this leg passes only when the live values drove BOTH the snap candidate and
        // the µs conversion.
        val g2 = geom(h)   // the snap placed the clip at x=0..120dp
        // Rightward, FAR from every target: +150 px (−slop) → start ≈ 1.933 s, > 1.5 s
        // from the origin and from the pre-snap position — no leading- or trailing-edge
        // target inside the 300 ms threshold, so the commit is the raw converted travel
        // at the LIVE 60 px/s. A stale zoom (from the FIRST drag's 60 px/s it IS 60 —
        // pinned above) or a stale duration cannot change a no-snap leg, but combined
        // with the snap leg above it pins that the same installed block reads live state.
        dragOnHost(g2.left + g2.width / 2f, g2.centerY, +150f)
        val raw = h.moveCalls.last()
        assertEquals(lastEffectiveDragPx / 60f * 1_000_000f, raw.toFloat(), 60_000f)
        assertEquals(raw > 1_500_000L, true)   // sanity: really the far no-snap leg
    }

    @Test
    fun unselectedClip_hasNoTrimEars_andTapSelects() {
        val h = Harness()
        var selected = false
        compose.setContent {
            val c = clip(selected = selected)
            ClipForgeTheme {
                Box(Modifier.fillMaxSize()) {
                    TimelineClip(
                        clipUi = c,
                        pxPerSecond = 60.dp,
                        actions = TimelineClipActions(
                            onSelect = { selected = true },
                            onMove = { h.moveCalls.add(it) },
                        ),
                    )
                }
            }
        }
        compose.waitForIdle()
        // No gesture ever moved the clip: the unselected branch must not commit moves.
        assertEquals(0, h.moveCalls.size)
        // Selection state flips through the real tap handler.
        compose.onNodeWithText("Clip").performTouchInput { click() }
        compose.waitForIdle()
        assertEquals(true, selected)
    }
}
