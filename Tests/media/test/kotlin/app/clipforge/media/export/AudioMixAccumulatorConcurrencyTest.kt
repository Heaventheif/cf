package app.clipforge.media.export

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Two mixes on two threads never share a scratch buffer: every accumulator holds exactly its own sums. */
class AudioMixAccumulatorConcurrencyTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun frames(file: File, count: Int): List<Float> =
        RandomAccessFile(file, "r").use { raf ->
            val bytes = ByteArray(count * AudioMixAccumulator.ACC_BYTES_PER_FRAME.toInt())
            raf.readFully(bytes)
            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).let { bb -> List(count * 2) { bb.float } }
        }

    @Test
    fun `concurrent accumulations into separate files stay exact`() {
        val threads = 4
        val perThread = 400
        val framesCount = 256
        val pool = Executors.newFixedThreadPool(threads)
        val start = CountDownLatch(1)
        val done = CountDownLatch(threads)
        val files = (0 until threads).map { i -> tmp.newFile("acc-$i.bin") }
        files.forEach { f ->
            RandomAccessFile(f, "rw").use { AudioMixAccumulator.prepare(it, framesCount.toLong()) }
        }
        val failures = mutableListOf<Throwable>()
        (0 until threads).forEach { t ->
            pool.submit {
                try {
                    RandomAccessFile(files[t], "rw").use { raf ->
                        // Whole-file contributions: every sample must end at perThread * (t + 1).
                        val chunk = FloatArray(framesCount * 2) { (t + 1).toFloat() }
                        start.await()
                        repeat(perThread) { AudioMixAccumulator.accumulate(raf, 0L, chunk, framesCount) }
                    }
                } catch (e: Throwable) {
                    synchronized(failures) { failures += e }
                } finally {
                    done.countDown()
                }
            }
        }
        start.countDown()
        assertTrue(done.await(60, TimeUnit.SECONDS))
        pool.shutdown()
        synchronized(failures) { if (failures.isNotEmpty()) throw AssertionError("a thread failed", failures.first()) }
        (0 until threads).forEach { t ->
            val values = frames(files[t], framesCount)
            for (i in values.indices) {
                assertEquals("thread $t sample $i", (t + 1) * perThread.toFloat(), values[i], 1e-3f)
            }
        }
    }
}
