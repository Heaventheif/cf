package app.clipforge.media.rendering.gl

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * The model-readiness state machine behind background removal: a present Play services is not a
 * ready model, so the editor needs preparing / ready / failed (with the reason) and a retry.
 */
class CutoutReadinessTest {

    @Test
    fun `with a segmenter the state starts preparing and one warm-up runs at a time`() {
        val r = CutoutReadiness()
        assertEquals(CutoutReadiness.State.PREPARING, r.status.state)
        assertTrue(r.beginWarmUp())
        assertFalse("second warm-up while the first runs", r.beginWarmUp())
        r.onInferenceSucceeded()
        assertEquals(CutoutReadiness.State.READY, r.status.state)
        assertTrue(r.isReady)
        assertFalse("ready: no warm-up needed", r.beginWarmUp())
    }

    @Test
    fun `a user retry bumps the attempt generation so the frame is inferred again`() {
        val r = CutoutReadiness()
        val before = r.attemptGeneration
        r.onInferenceFailed("no model")
        assertEquals(CutoutReadiness.State.FAILED, r.status.state)
        assertEquals("no failure of the model is a retry", before, r.attemptGeneration)
        r.resetForRetry()
        assertEquals(before + 1, r.attemptGeneration)
        assertEquals(CutoutReadiness.State.PREPARING, r.status.state)
        r.onInferenceSucceeded()
        assertEquals("success alone does not ask for a new attempt", before + 1, r.attemptGeneration)
    }

    @Test
    fun `without play services the state is unavailable and stays so`() {
        val r = CutoutReadiness(available = false)
        assertEquals(CutoutReadiness.State.UNAVAILABLE, r.status.state)
        assertTrue(r.isUnavailable)
        assertFalse(r.beginWarmUp())
        r.resetForRetry()
        assertEquals(CutoutReadiness.State.UNAVAILABLE, r.status.state)
    }

    @Test
    fun `a failed warm-up reports the reason and a retry prepares again`() {
        val r = CutoutReadiness()
        assertTrue(r.beginWarmUp())
        r.onInferenceFailed("Download failed")
        assertEquals(CutoutReadiness.State.FAILED, r.status.state)
        assertEquals("Download failed", r.status.reason)
        r.resetForRetry()
        assertEquals(CutoutReadiness.State.PREPARING, r.status.state)
        assertNull(r.status.reason)
        assertTrue("retry schedules a new warm-up", r.beginWarmUp())
        r.onInferenceSucceeded()
        assertTrue(r.isReady)
    }

    @Test
    fun `a later inference failure downgrades a ready model and a success recovers it`() {
        val r = CutoutReadiness()
        r.onInferenceSucceeded()
        r.onInferenceFailed(null)
        assertEquals(CutoutReadiness.State.FAILED, r.status.state)
        assertEquals("inference failed", r.status.reason)
        r.onInferenceFailed("   ")
        assertEquals("inference failed", r.status.reason)
        r.onInferenceSucceeded()
        assertEquals(CutoutReadiness.State.READY, r.status.state)
        assertNull(r.status.reason)
    }

    @Test
    fun `a warm-up that cannot start reports unavailable`() {
        val r = CutoutReadiness()
        r.beginWarmUp()
        r.onWarmUpUnavailable()
        assertEquals(CutoutReadiness.State.UNAVAILABLE, r.status.state)
        // Play services installed later: the next warm-up is accepted again.
        assertTrue(r.beginWarmUp())
    }

    @Test
    fun `listeners see every transition from the thread that made it`() {
        val r = CutoutReadiness()
        val seen = java.util.concurrent.CopyOnWriteArrayList<CutoutReadiness.Status>()
        r.addListener { seen += it }
        r.onInferenceSucceeded()
        r.onInferenceFailed("boom")
        r.onInferenceSucceeded()
        assertEquals(
            listOf(CutoutReadiness.State.READY, CutoutReadiness.State.FAILED, CutoutReadiness.State.READY),
            seen.map { it.state },
        )
    }

    @Test
    fun `concurrent outcomes never leave the state inconsistent`() {
        val r = CutoutReadiness()
        val done = CountDownLatch(2)
        val last = AtomicReference<CutoutReadiness.Status>()
        r.addListener { last.set(it) }
        repeat(2) { which ->
            Thread {
                repeat(200) {
                    if (which == 0) r.onInferenceSucceeded() else r.onInferenceFailed("x")
                }
                done.countDown()
            }.start()
        }
        assertTrue(done.await(10, TimeUnit.SECONDS))
        assertTrue(r.status.state == CutoutReadiness.State.READY || r.status.state == CutoutReadiness.State.FAILED)
        assertEquals(r.status, last.get())
    }
}
