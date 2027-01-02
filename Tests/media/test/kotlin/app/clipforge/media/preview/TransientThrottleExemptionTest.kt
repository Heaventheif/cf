package app.clipforge.media.preview

import app.clipforge.media.preview.core.TransportMachine
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import app.clipforge.core.model.rendering.TransientOverride

/**
 * Phase 2.1 KPI guard: live TransientOverride drags (PiP move/resize/rotate, panel sliders)
 * are EXEMPT from the conservative 12 fps edit cap exactly like scrubbing — they are cheap,
 * finger-bounded GL redraws on already-decoded textures. The two-argument form keeps its
 * documented behavior (backward compatibility).
 */
class TransientThrottleExemptionTest {

    private val idleStates = listOf(
        TransportMachine.State.Idle(),
        TransportMachine.State.Paused(0L),
        TransportMachine.State.Ended(0L),
        TransportMachine.State.Failed(0L, "x"),
        TransportMachine.State.Released(),
    )

    @Test
    fun `transient override drags skip the edit-time cap`() {
        idleStates.forEach { st ->
            assertFalse(
                "transient drag must not be throttled in ${st::class.simpleName}",
                editThrottleApplies(st, scrubbing = false, transientOverride = true),
            )
        }
    }

    @Test
    fun `plain edits still throttle without a transient override`() {
        idleStates.forEach { st ->
            assertTrue(editThrottleApplies(st, scrubbing = false, transientOverride = false))
        }
    }

    @Test
    fun `scrubbing stays exempt regardless of the transient flag`() {
        idleStates.forEach { st ->
            assertFalse(editThrottleApplies(st, scrubbing = true, transientOverride = false))
            assertFalse(editThrottleApplies(st, scrubbing = true, transientOverride = true))
        }
    }

    @Test
    fun `playback states are always exempt regardless of flags`() {
        val playbackStates = listOf(
            TransportMachine.State.Starting(0L),
            TransportMachine.State.Seeking(0L, resume = false, exact = true),
            TransportMachine.State.Playing(0L),
        )
        playbackStates.forEach { st ->
            assertFalse(editThrottleApplies(st, scrubbing = false, transientOverride = false))
            assertFalse(editThrottleApplies(st, scrubbing = false, transientOverride = true))
        }
    }

    @Test
    fun `the two-argument form is unchanged (default no transient)`() {
        assertTrue(editThrottleApplies(TransportMachine.State.Idle(), scrubbing = false))
        assertFalse(editThrottleApplies(TransportMachine.State.Idle(), scrubbing = true))
    }
}
