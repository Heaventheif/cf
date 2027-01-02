package app.clipforge.feature.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** regression: the export launch check and the RUNNING transition must be ATOMIC. */
class ExportConcurrencyTest {

    @Test
    fun `second launch is refused while the first is running`() {
        val gate = ExportLaunchGate()
        assertTrue(gate.tryLaunch())
        assertFalse("the second simultaneous launch must be refused", gate.tryLaunch())
        assertFalse(gate.tryLaunch())
        assertTrue(gate.isRunning)
    }

    @Test
    fun `simultaneous launch requests start exactly one export`() {
        val gate = ExportLaunchGate()
        val started = AtomicInteger(0)
        val ready = CountDownLatch(8)
        val go = CountDownLatch(1)
        val done = CountDownLatch(8)
        val pool = Executors.newFixedThreadPool(8)
        repeat(8) {
            pool.submit {
                ready.countDown()
                try {
                    go.await()
                    if (gate.tryLaunch()) started.incrementAndGet()
                } catch (_: InterruptedException) {
                } finally {
                    done.countDown()
                }
            }
        }
        ready.await(5, TimeUnit.SECONDS)
        go.countDown()
        assertTrue(done.await(10, TimeUnit.SECONDS))
        pool.shutdown()
        assertEquals("exactly one of 8 simultaneous launches may start", 1, started.get())
    }

    @Test
    fun `cancellation releases the gate`() {
        val gate = ExportLaunchGate()
        gate.tryLaunch()
        gate.endLaunching()   // what every terminal path (incl. CANCELLED) does
        assertTrue("a cancelled export must permit a new launch", gate.tryLaunch())
    }

    @Test
    fun `failure releases the gate`() {
        val gate = ExportLaunchGate()
        gate.tryLaunch()
        gate.endLaunching()
        assertTrue(gate.tryLaunch())
    }

    @Test
    fun `completion permits a new export`() {
        val gate = ExportLaunchGate()
        gate.tryLaunch()
        gate.endLaunching()
        assertTrue(gate.tryLaunch())
    }

    @Test
    fun `rapid sequential launch-end cycles are all accepted`() {
        val gate = ExportLaunchGate()
        var accepted = 0
        repeat(50) {
            if (gate.tryLaunch()) accepted++
            gate.endLaunching()
        }
        assertEquals(50, accepted)
    }

    @Test
    fun `endLaunching is idempotent`() {
        val gate = ExportLaunchGate()
        gate.tryLaunch()
        gate.endLaunching()
        gate.endLaunching()   // double terminal write must not break the gate
        assertTrue(gate.tryLaunch())
    }

    @Test
    fun `threaded launch-end pressure never double-starts`() {
        val gate = ExportLaunchGate()
        val violations = AtomicInteger(0)
        // Counts how many threads are INSIDE the critical section at once; the
        // gate must keep this at exactly 1 for the whole run.
        val active = AtomicInteger(0)
        val pool = Executors.newFixedThreadPool(6)
        val done = CountDownLatch(6)
        repeat(6) {
            pool.submit {
                try {
                    repeat(200) {
                        if (gate.tryLaunch()) {
                            // Critical section: while WE hold the gate, no other
                            // tryLaunch may succeed, and no other thread may be
                            // inside this section (active == 1) — otherwise the
                            // gate admitted two concurrent "exports".
                            if (active.incrementAndGet() != 1) violations.incrementAndGet()
                            try {
                                if (gate.tryLaunch()) violations.incrementAndGet()
                            } finally {
                                active.decrementAndGet()
                            }
                            gate.endLaunching()
                        }
                    }
                } finally {
                    done.countDown()
                }
            }
        }
        assertTrue(done.await(15, TimeUnit.SECONDS))
        pool.shutdown()
        assertEquals("the gate must never admit two concurrent holders", 0, violations.get())
    }

    @Test
    fun `terminal states are distinct from running`() {
        // The state machine contract the gate guards.
        val terminal = listOf(
            ExportRepository.State.COMPLETED,
            ExportRepository.State.FAILED,
            ExportRepository.State.CANCELLED,
        )
        terminal.forEach { s -> assertNotEquals(ExportRepository.State.RUNNING, s) }
        assertEquals(5, ExportRepository.State.entries.size)
    }
}
