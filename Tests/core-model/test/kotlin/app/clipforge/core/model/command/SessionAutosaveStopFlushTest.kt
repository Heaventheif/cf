package app.clipforge.core.model.command

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * DEFECT #9 (HIGH): pending edits are lost on backgrounding or process death.
 *
 * The coordinator's flush path ([flushForStop], called from ON_STOP in a scope that outlives
 * the ViewModel) must retry a FAILED save with bounded backoff and surface a persistent error
 * state instead of silently dropping the edits.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionAutosaveStopFlushTest {

    private val maxRetries = 3
    private val backoffStepMs = 1_000L

    private fun TestScope.coordinator() = SessionAutosaveCoordinator(
        scope = CoroutineScope(coroutineContext + kotlinx.coroutines.SupervisorJob()),
        now = { testScheduler.currentTime },
    )

    @Test
    fun `stop flush saves pending work immediately`() = runTest {
        val c = coordinator()
        c.openSession("p1") { }
        val saves = mutableListOf<String>()
        c.scheduleAutosave(save = { pid -> saves += pid })

        c.flushForStop(maxRetries = maxRetries, backoffStepMs = backoffStepMs, save = { pid -> saves += pid })
        runCurrent()

        assertEquals(listOf("p1"), saves)
    }

    @Test
    fun `stop flush retries a failed save with bounded backoff until it succeeds`() = runTest {
        val c = coordinator()
        c.openSession("p1") { }
        c.scheduleAutosave { }        // pending work exists
        var attempts = 0
        val saves = mutableListOf<Int>()

        c.flushForStop(
            maxRetries = maxRetries,
            backoffStepMs = backoffStepMs,
            save = { _ ->
                attempts++
                if (attempts < 3) throw java.io.IOException("disk busy")   // fails twice, then ok
                saves += attempts
            },
        )
        // Let the retries (delayed by backoff) run to completion.
        advanceTimeBy(5_000L)
        runCurrent()

        assertEquals(listOf(3), saves)
        assertEquals(3, attempts)
    }

    @Test
    fun `stop flush gives up after max retries and reports the error`() = runTest {
        val c = coordinator()
        c.openSession("p1") { }
        c.scheduleAutosave { }
        var attempts = 0

        c.flushForStop(
            maxRetries = maxRetries,
            backoffStepMs = backoffStepMs,
            save = { _ ->
                attempts++
                throw java.io.IOException("disk full")
            },
        )
        advanceTimeBy(10_000L)
        runCurrent()

        // BOUNDED: maxRetries attempts total (1 initial + 2 retries here = 3), not forever.
        assertEquals(maxRetries, attempts)
        assertTrue("a failed flush must surface a persistent error state", c.state == SessionAutosaveCoordinator.State.ERROR)
    }

    @Test
    fun `failed flush keeps EDIT state pending so a project switch still saves it`() = runTest {
        val c = coordinator()
        c.openSession("p1") { }
        c.scheduleAutosave { }
        c.flushForStop(
            maxRetries = 1,
            backoffStepMs = 0L,
            save = { _ -> throw java.io.IOException("disk full") },
        )
        advanceTimeBy(1_000L)
        runCurrent()
        assertEquals(SessionAutosaveCoordinator.State.ERROR, c.state)
        assertTrue("a failed flush must still count as pending work", c.hasPendingWork())

        val saved = mutableListOf<String>()
        c.openSession("p2") { pid -> saved += pid }
        assertEquals(listOf("p1"), saved)
        assertEquals("p2", c.activeProjectId)
    }

    @Test
    fun `successful stop clears the error state back to saved`() = runTest {
        val c = coordinator()
        c.openSession("p1") { }
        // Leave a sticky error from a previous failed cycle…
        c.scheduleAutosave { throw java.io.IOException("first failure") }
        advanceTimeBy(2_000L)
        runCurrent()

        c.flushForStop(maxRetries = 1, backoffStepMs = 0L, save = { })
        runCurrent()

        assertEquals(SessionAutosaveCoordinator.State.SAVED, c.state)
    }

    @Test
    fun `stop flush with nothing pending does not save`() = runTest {
        val c = coordinator()
        c.openSession("p1") { }
        val saves = mutableListOf<String>()

        c.flushForStop(maxRetries = maxRetries, backoffStepMs = backoffStepMs, save = { pid -> saves += pid })
        runCurrent()

        assertEquals(0, saves.size)
    }
}
