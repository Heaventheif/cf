package app.clipforge.media.transition

import app.clipforge.core.model.project.TransitionInstance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TransitionsTest {

    private val transition = TransitionInstance(id = "t1", typeId = "transition.fade", durationUs = 1_000_000L)

    @Test
    fun progressAcrossBoundary() {
        // Boundary at 5s, duration 1s: transition spans 4.5s..5.5s.
        assertEquals(0.0, Transitions.progressAt(transition, 5_000_000L, 4_000_000L), 0.001)
        assertEquals(0.5, Transitions.progressAt(transition, 5_000_000L, 5_000_000L), 0.001)
        assertEquals(1.0, Transitions.progressAt(transition, 5_000_000L, 6_000_000L), 0.001)
    }

    @Test
    fun visibilityComplements() {
        val time = 5_000_000L
        assertEquals(
            1.0,
            Transitions.outgoingVisibility(transition, 5_000_000L, time) +
                Transitions.incomingVisibility(transition, 5_000_000L, time),
            0.001,
        )
    }

    @Test
    fun incomingAndOutgoingWindowsStayInsideTheClip() {
        val startUs = 5_000_000L
        val endUs = 8_000_000L
        assertEquals(0.0, Transitions.progressWithinClip(transition, startUs, endUs, startUs, true)!!, 1e-9)
        assertEquals(0.5, Transitions.progressWithinClip(transition, startUs, endUs, startUs + 500_000L, true)!!, 1e-9)
        assertEquals(0.999999, Transitions.progressWithinClip(transition, startUs, endUs, startUs + 999_999L, true)!!, 1e-9)
        assertNull(Transitions.progressWithinClip(transition, startUs, endUs, startUs - 1L, true))
        assertNull(Transitions.progressWithinClip(transition, startUs, endUs, startUs + 1_000_000L, true))

        assertEquals(0.0, Transitions.progressWithinClip(transition, startUs, endUs, endUs - 1_000_000L, false)!!, 1e-9)
        assertEquals(0.5, Transitions.progressWithinClip(transition, startUs, endUs, endUs - 500_000L, false)!!, 1e-9)
        assertEquals(0.999999, Transitions.progressWithinClip(transition, startUs, endUs, endUs - 1L, false)!!, 1e-9)
        assertNull(Transitions.progressWithinClip(transition, startUs, endUs, endUs, false))
    }

    @Test
    fun transitionLongerThanClipIsClippedToTheClipDuration() {
        val shortClipStart = 2_000_000L
        val shortClipEnd = 2_400_000L
        assertEquals(0.0, Transitions.progressWithinClip(transition, shortClipStart, shortClipEnd, shortClipStart, true)!!, 1e-9)
        assertEquals(0.5, Transitions.progressWithinClip(transition, shortClipStart, shortClipEnd, 2_200_000L, true)!!, 1e-9)
        assertNull(Transitions.progressWithinClip(transition, shortClipStart, shortClipEnd, shortClipEnd, true))
    }

    @Test
    fun zeroDuration_immediate() {
        val instant = transition.copy(durationUs = 0L)
        assertEquals(0.0, Transitions.progressAt(instant, 5_000_000L, 4_999_999L), 0.001)
        assertEquals(1.0, Transitions.progressAt(instant, 5_000_000L, 5_000_000L), 0.001)
    }

    @Test
    fun spatialAndZoomVariants() {
        assertEquals(1.0, Transitions.spatialOffset("transition.slide", 0.0), 0.001)
        assertEquals(0.0, Transitions.spatialOffset("transition.slide", 1.0), 0.001)
        // Zoom peaks in the middle.
        assertTrue(Transitions.zoomScale("transition.zoom", 0.5) > Transitions.zoomScale("transition.zoom", 0.0))
        // Other transitions: neutral.
        assertEquals(1.0, Transitions.zoomScale("transition.fade", 0.5), 0.001)
    }

    @Test
    fun registry_hasAllDefaultTransitions() {
        Transitions.registerDefaults()
        listOf("fade", "dissolve", "slide", "zoom", "wipe", "blur", "cinematic").forEach { name ->
            assertTrue("missing transition.$name", app.clipforge.core.model.feature.FeatureRegistry.get("transition.$name") != null)
        }
    }

    @Test
    fun `blur visibility is a soft s-curve not fade's line`() {
        // At p=0.25: fade shows 0.25; blur shows 0.25²(3-2·0.25) = 0.15625.
        assertEquals(0.15625, Transitions.transitionVisibility("transition.blur", 0.25), 1e-9)
        assertNotEquals(
            "blur must differ from fade mid-transition",
            Transitions.transitionVisibility("transition.fade", 0.25),
            Transitions.transitionVisibility("transition.blur", 0.25),
            1e-6,
        )
        // Endpoints intact (fully visible/invisible).
        assertEquals(0.0, Transitions.transitionVisibility("transition.blur", 0.0), 1e-9)
        assertEquals(1.0, Transitions.transitionVisibility("transition.blur", 1.0), 1e-9)
    }

    @Test
    fun `cinematic visibility is a half-lifted ease between fade and blur`() {
        val p = 0.25
        val fade = Transitions.transitionVisibility("transition.fade", p)
        val blur = Transitions.transitionVisibility("transition.blur", p)
        val cinematic = Transitions.transitionVisibility("transition.cinematic", p)
        assertEquals(0.5 * p + 0.5 * blur, cinematic, 1e-9)
        // Distinct from BOTH (starts faster than blur, softer than fade).
        assertTrue(cinematic > blur + 1e-6)
        assertTrue(cinematic < fade - 1e-6)
    }

    @Test
    fun `all visibility curves are monotonic zero to one`() {
        for (id in listOf("transition.fade", "transition.blur", "transition.cinematic", "transition.dissolve")) {
            var prev = -1.0
            for (step in 0..20) {
                val v = Transitions.transitionVisibility(id, step / 20.0)
                assertTrue("$id monotonic at $step", v >= prev - 1e-12)
                assertTrue("$id in 0..1", v >= 0.0 && v <= 1.0)
                prev = v
            }
            assertEquals("$id starts invisible", 0.0, Transitions.transitionVisibility(id, 0.0), 1e-9)
            assertEquals("$id ends visible", 1.0, Transitions.transitionVisibility(id, 1.0), 1e-9)
        }
    }

    @Test
    fun `blur blooms and cinematic pushes in - zoom stays neutral`() {
        // Blur: bloom-zoom peaking at the transition middle (like zoom, softer).
        assertEquals(1.15, Transitions.zoomScale("transition.blur", 0.5), 1e-9)
        assertEquals(1.0, Transitions.zoomScale("transition.blur", 0.0), 1e-9)
        // Cinematic: scale RISES with progress (the push-in) and stays.
        assertEquals(1.0, Transitions.zoomScale("transition.cinematic", 0.0), 1e-9)
        assertEquals(1.06, Transitions.zoomScale("transition.cinematic", 1.0), 1e-9)
        assertTrue(Transitions.zoomScale("transition.cinematic", 0.75) > Transitions.zoomScale("transition.cinematic", 0.25))
        // Fade/dissolve/wipe stay neutral.
        assertEquals(1.0, Transitions.zoomScale("transition.fade", 0.5), 1e-9)
        assertEquals(1.0, Transitions.zoomScale("transition.wipe", 0.5), 1e-9)
    }
}
