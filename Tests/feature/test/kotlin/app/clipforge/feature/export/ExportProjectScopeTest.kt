package app.clipforge.feature.export

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The fix: ExportState carries the projectId, and entering the screen for a different project
 * resets terminal states ([ExportProjectScope.shouldResetFor] — the same pure-helper pattern
 * as ExportLaunchGate, so the RULE is JVM-tested even though the repository itself needs a
 * device).
 */
class ExportProjectScopeTest {

    private fun state(
        state: ExportRepository.State,
        projectId: String?,
    ) = ExportRepository.ExportState(state = state, projectId = projectId)

    @Test
    fun `a terminal state from another project is reset`() {
        for (terminal in listOf(
            ExportRepository.State.COMPLETED,
            ExportRepository.State.FAILED,
            ExportRepository.State.CANCELLED,
        )) {
            val stale = state(terminal, "project-a")
            assertTrue(
                "$terminal from project A must reset when B enters",
                ExportProjectScope.shouldResetFor(stale, "project-b"),
            )
        }
    }

    @Test
    fun `the same project's terminal state survives re-entry`() {
        for (terminal in listOf(
            ExportRepository.State.COMPLETED,
            ExportRepository.State.FAILED,
            ExportRepository.State.CANCELLED,
        )) {
            assertFalse(
                ExportProjectScope.shouldResetFor(state(terminal, "project-a"), "project-a"),
            )
        }
    }

    @Test
    fun `a RUNNING export is never cleared - even for another project`() {
        // The launch gate serializes exports process-wide; clearing the visible
        // RUNNING state would not stop the job — it would only hide it.
        assertFalse(
            ExportProjectScope.shouldResetFor(
                state(ExportRepository.State.RUNNING, "project-a"), "project-b",
            )
        )
        assertFalse(
            ExportProjectScope.shouldResetFor(
                state(ExportRepository.State.RUNNING, "project-a"), "project-a",
            )
        )
    }

    @Test
    fun `a legacy state without a project id is kept`() {
        // Pre-1.4 states (and the pristine IDLE) carry a null projectId — they
        // must be reset-eligible only by their own semantics, never by this rule.
        assertFalse(
            ExportProjectScope.shouldResetFor(
                state(ExportRepository.State.IDLE, null), "project-b",
            )
        )
        assertFalse(
            ExportProjectScope.shouldResetFor(
                state(ExportRepository.State.COMPLETED, null), "project-b",
            )
        )
    }

    @Test
    fun `IDLE of another project is reset too`() {
        // A leftover IDLE from another project is just as stale: entering B
        // must produce a state scoped to B.
        assertTrue(
            ExportProjectScope.shouldResetFor(
                state(ExportRepository.State.IDLE, "project-a"), "project-b",
            )
        )
    }
}
