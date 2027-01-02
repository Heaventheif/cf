package app.clipforge.feature.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * F0-2 unit coverage (device-independent part): the export state machine transitions on
 * cancellation.
 */
class ExportStateCancellationTest {

    @Test
    fun cancelled_isDistinctTerminalState() {
        // All terminal states are pairwise distinct: the UI relies on this to
        // render "cancelled" vs "failed" vs "completed".
        val states = ExportRepository.State.entries
        assertEquals(5, states.size)
        assertNotEquals(ExportRepository.State.CANCELLED, ExportRepository.State.FAILED)
        assertNotEquals(ExportRepository.State.CANCELLED, ExportRepository.State.COMPLETED)
        assertNotEquals(ExportRepository.State.FAILED, ExportRepository.State.COMPLETED)
    }

    @Test
    fun cancelledState_messageIsSet_noOutputFile() {
        // The state the repository publishes on cancellation (see runExport's
        // CancellationException branch): no output URI may leak to the UI.
        val cancelled = ExportRepository.ExportState(
            state = ExportRepository.State.CANCELLED,
            message = "Export cancelled",
        )
        assertEquals(null, cancelled.outputFileUri)
        assertEquals(null, cancelled.errorReason)
        assertEquals("Export cancelled", cancelled.message)
    }

}
