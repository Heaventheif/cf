package app.clipforge.core.model.command

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections

/**
 * Regressions for defects 3.3 / 4.1 / 4.2: the session + autosave coordination contract that
 * RoomProjectRepository delegates to.
 */
class SessionAutosaveCoordinatorTest {

    /** Records every persist issued, in order. */
    private class Recorder {
        val saves = Collections.synchronizedList(mutableListOf<String>())
        var failNext = false
        suspend fun save(pid: String) {
            if (failNext) { failNext = false; throw java.io.IOException("disk full") }
            saves += pid
        }
    }

    /** A coordinator whose debounce is 0ms (fires as soon as the clock runs). */
    private fun coordinator(scope: CoroutineScope): SessionAutosaveCoordinator =
        SessionAutosaveCoordinator(scope, 0L)

    @Test
    fun `autosave fires for its own session`() = runTest(UnconfinedTestDispatcher()) {
        val rec = Recorder()
        val c = coordinator(this)
        c.openSession("A") { pid -> rec.save(pid) }
        c.scheduleAutosave { pid -> rec.save(pid) }
        // UnconfinedTestDispatcher ran the task eagerly up to delay(0).
        // Give the virtual clock a beat to finish the post-delay part.
        testScheduler.runCurrent()
        assertTrue(rec.saves.contains("A"))
        assertEquals(SessionAutosaveCoordinator.State.SAVED, c.state)
    }

    @Test
    fun `switching projects flushes the outgoing session`() = runTest(UnconfinedTestDispatcher()) {
        val rec = Recorder()
        val c = coordinator(this)
        c.openSession("A") { pid -> rec.save(pid) }
        c.scheduleAutosave { pid -> rec.save(pid) }   // pending for A
        // Switch before the debounce elapses: A's edits must be flushed, not silently dropped
        // (lost-edit race).
        c.openSession("B") { pid -> rec.save(pid) }
        testScheduler.runCurrent()
        assertTrue("the outgoing project A must have been saved on switch", rec.saves.contains("A"))
        assertEquals("B", c.activeProjectId)
    }

    @Test
    fun `stale autosave task never writes after a session swap`() = runTest(UnconfinedTestDispatcher()) {
        val rec = Recorder()
        val c = coordinator(this)
        c.openSession("A") { pid -> rec.save(pid) }
        // Schedule with a LONG debounce; swap before it fires.
        c.scheduleAutosave(debounceMs = 10_000) { pid -> rec.save(pid) }
        c.openSession("B") { pid -> rec.save(pid) }   // cancels/flushes A
        rec.saves.clear()
        testScheduler.advanceTimeBy(20_000)           // the stale task fires now
        testScheduler.runCurrent()
        assertFalse("a stale task must not save anything after the swap", rec.saves.contains("A"))
        // Only B may ever be written by the new session's tasks.
        c.scheduleAutosave { pid -> rec.save(pid) }
        testScheduler.runCurrent()
        assertEquals(listOf("B"), rec.saves)
    }

    @Test
    fun `rename cannot be reverted by a pending autosave`() = runTest(UnconfinedTestDispatcher()) {
        // The REPOSITORY applies rename via saveNow() after updating the session; any previously
        // scheduled autosave must be cancelled by that saveNow, otherwise it fires later and persists
        // the OLD state.
        val rec = Recorder()
        val c = coordinator(this)
        c.openSession("A") { pid -> rec.save(pid) }
        c.scheduleAutosave(debounceMs = 10_000) { pid -> rec.save(pid) }  // pre-rename task
        // rename flow: immediate save (the one carrying the NEW name)…
        c.saveNow { pid -> rec.save(pid) }
        // …then the user edits, scheduling a NEW autosave — the OLD one must be gone; exactly one more
        // save may happen, for A, after now.
        val savesBefore = rec.saves.size
        c.scheduleAutosave { pid -> rec.save(pid) }
        testScheduler.advanceTimeBy(20_000)
        testScheduler.runCurrent()
        // No duplicate saves from the cancelled pre-rename task.
        assertTrue(rec.saves.size <= savesBefore + 1)
        assertTrue(rec.saves.all { it == "A" })
    }

    @Test
    fun `delete discards the session without saving it`() = runTest(UnconfinedTestDispatcher()) {
        val rec = Recorder()
        val c = coordinator(this)
        c.openSession("A") { pid -> rec.save(pid) }
        c.scheduleAutosave { pid -> rec.save(pid) }
        testScheduler.runCurrent()
        rec.saves.clear()
        c.discardSession("A")
        testScheduler.advanceTimeBy(20_000)
        testScheduler.runCurrent()
        assertTrue("a discarded session must not be saved", rec.saves.isEmpty())
        assertNull(c.activeProjectId)
    }

    @Test
    fun `reopen same project id invalidates the old handle`() = runTest(UnconfinedTestDispatcher()) {
        val rec = Recorder()
        val c = coordinator(this)
        c.openSession("A") { pid -> rec.save(pid) }
        c.scheduleAutosave(debounceMs = 10_000) { pid -> rec.save(pid) }
        c.openSession("A") { pid -> rec.save(pid) }   // reopen: NEW handle
        rec.saves.clear()
        testScheduler.advanceTimeBy(20_000)           // old task fires: no-op
        testScheduler.runCurrent()
        assertTrue(rec.saves.isEmpty())
        assertEquals("A", c.activeProjectId)
    }

    @Test
    fun `saveNow is immediate and resets pending state`() = runTest(UnconfinedTestDispatcher()) {
        val rec = Recorder()
        val c = coordinator(this)
        c.openSession("A") { pid -> rec.save(pid) }
        c.scheduleAutosave(debounceMs = 10_000) { pid -> rec.save(pid) }
        assertFalse(c.state == SessionAutosaveCoordinator.State.SAVED)
        c.saveNow { pid -> rec.save(pid) }
        assertEquals(SessionAutosaveCoordinator.State.SAVED, c.state)
        assertTrue(rec.saves.contains("A"))
        testScheduler.advanceTimeBy(20_000)
        testScheduler.runCurrent()
        // Exactly one save: the debounce task was cancelled by saveNow.
        assertEquals(1, rec.saves.count { it == "A" })
    }

    @Test
    fun `save failure propagates to the caller`() = runTest(UnconfinedTestDispatcher()) {
        val rec = Recorder().apply { failNext = true }
        val c = coordinator(this)
        c.openSession("A") { pid -> rec.save(pid) }
        var thrown = false
        try {
            c.saveNow { pid -> rec.save(pid) }
        } catch (e: java.io.IOException) {
            thrown = true
        }
        assertTrue("save failures must not be swallowed", thrown)
    }

    @Test
    fun `scheduling with no session is a no-op`() = runTest(UnconfinedTestDispatcher()) {
        val rec = Recorder()
        val c = coordinator(this)
        c.scheduleAutosave { pid -> rec.save(pid) }
        testScheduler.advanceTimeBy(60_000)
        testScheduler.runCurrent()
        assertTrue(rec.saves.isEmpty())
        assertEquals(SessionAutosaveCoordinator.State.IDLE, c.state)
    }
}
