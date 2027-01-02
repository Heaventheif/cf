package app.clipforge.core.model.animation

import app.clipforge.core.model.project.Keyframe
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The identity-key sorted-view cache must stay correct under concurrent evaluation and eviction.
 */
class KeyframeEvaluatorConcurrencyTest {

    private val p = Keyframe.KeyframeProperty.OPACITY

    private fun curve(seed: Int): List<Keyframe> {
        val rnd = Random(seed)
        return (0 until rnd.nextInt(1, 12))
            .map {
                Keyframe(
                    p,
                    rnd.nextLong(0L, 10_000_000L),
                    rnd.nextDouble(),
                    Keyframe.Interpolation.entries.random(rnd),
                )
            }
            .sortedBy { it.timeUs }
    }

    private fun reference(kfs: List<Keyframe>, t: Long): Double {
        val sorted = kfs.sortedBy { it.timeUs }
        if (sorted.isEmpty()) return Double.NaN
        if (t <= sorted.first().timeUs) return sorted.first().value
        if (t >= sorted.last().timeUs) return sorted.last().value
        val next = sorted.first { it.timeUs > t }
        val prev = sorted.last { it.timeUs <= t }
        val span = (next.timeUs - prev.timeUs).coerceAtLeast(1)
        val x = (t - prev.timeUs).toDouble() / span
        val e =
            when (next.interpolation) {
                Keyframe.Interpolation.LINEAR -> x
                Keyframe.Interpolation.EASE_IN -> x * x
                Keyframe.Interpolation.EASE_OUT -> 1 - (1 - x) * (1 - x)
                Keyframe.Interpolation.EASE_IN_OUT -> (1 - kotlin.math.cos(x * Math.PI)) / 2
            }
        return prev.value + (next.value - prev.value) * e
    }

    @Test
    fun `concurrent evaluation over more lists than the cache holds matches a plain recompute`() {
        val lists =
            (1 until 400).map { curve(it) } // 400 lists > 128 slots: eviction runs constantly
        val pool = Executors.newFixedThreadPool(4)
        val ready = CountDownLatch(4)
        val go = CountDownLatch(1)
        val failure = AtomicReference<String?>(null)
        repeat(4) { thread ->
            pool.submit {
                ready.countDown()
                go.await()
                val rnd = Random(thread.toLong())
                try {
                    repeat(4_000) {
                        val kfs = lists[rnd.nextInt(lists.size)]
                        val t = rnd.nextLong(0L, 10_000_000L)
                        val expected = reference(kfs, t)
                        val actual = KeyframeEvaluator.evaluate(kfs, p, t, 0.5)
                        assertEquals("thread $thread", expected, actual, 1e-12)
                    }
                } catch (e: Throwable) {
                    failure.compareAndSet(null, e.toString())
                }
            }
        }
        assertTrue(ready.await(10, TimeUnit.SECONDS))
        go.countDown()
        pool.shutdown()
        assertTrue(pool.awaitTermination(60, TimeUnit.SECONDS))
        assertEquals(null, failure.get())
    }

    @Test
    fun `two equal-content but distinct lists never share a cached view`() {
        val a = listOf(Keyframe(p, 0L, 0.0), Keyframe(p, 1_000L, 1.0))
        val b = a.toList()
        assertEquals(0.25, KeyframeEvaluator.evaluate(a, p, 250L, 0.0), 1e-12)
        assertEquals(0.25, KeyframeEvaluator.evaluate(b, p, 250L, 0.0), 1e-12)
        val c = listOf(Keyframe(p, 0L, 0.0), Keyframe(p, 1_000L, 0.4))
        assertEquals(0.1, KeyframeEvaluator.evaluate(c, p, 250L, 0.0), 1e-12)
    }
}
