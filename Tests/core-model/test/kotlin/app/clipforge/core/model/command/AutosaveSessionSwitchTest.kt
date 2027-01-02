package app.clipforge.core.model.command

import app.clipforge.core.model.command.SessionAutosaveCoordinator.State
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A save that finishes AFTER its session was replaced must not mark the new session saved. */
@OptIn(ExperimentalCoroutinesApi::class)
class AutosaveSessionSwitchTest {

    @Test
    fun `saveNow completing after a session switch keeps the new session pending`() =
        runTest(UnconfinedTestDispatcher()) {
            val coordinator = SessionAutosaveCoordinator(this)
            coordinator.openSession("A") {}
            val gate = CompletableDeferred<Unit>()
            var savesB = 0
            // saveNow(A) suspends inside its save; meanwhile B is opened and gets a pending
            // autosave.
            val saveNow = launch { coordinator.saveNow { gate.await() } }
            coordinator.openSessionPaired("B", {}, null)
            coordinator.scheduleAutosave(debounceMs = 60_000L) { savesB++ }
            assertEquals(State.PENDING, coordinator.state)
            assertTrue(coordinator.hasPendingWork())

            gate.complete(Unit)
            saveNow.join()

            // B's pending edit must still be visible as pending work.
            assertEquals(State.PENDING, coordinator.state)
            assertTrue(coordinator.hasPendingWork())
            advanceTimeBy(60_001L)
            assertEquals(1, savesB)
            assertEquals(State.SAVED, coordinator.state)
            assertFalse(coordinator.hasPendingWork())
        }
}
