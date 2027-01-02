package app.clipforge.media.audio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Test

/** The peak-per-bucket fold reads PCM from the buffer offset the decoder names, in either sample layout. */
class WaveformBucketStateTest {

    private fun pcm16(vararg samples: Int): ByteArray =
        ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            .also { bb -> samples.forEach { bb.putShort(it.toShort()) } }.array()

    private fun pcmFloat(vararg samples: Float): ByteArray =
        ByteBuffer.allocate(samples.size * 4).order(ByteOrder.LITTLE_ENDIAN)
            .also { bb -> samples.forEach { bb.putFloat(it) } }.array()

    @Test
    fun `sixteen bit samples start at the buffer offset not at zero`() {
        // 8 leading bytes the decoder does not own, then 4 frames of mono PCM-16: 0, 0.5, -1, 0.25.
        val buffer = ByteBuffer.wrap(ByteArray(8) + pcm16(0, 16384, -32768, 8192))
        val state = WaveformProvider.BucketState(peaks = FloatArray(2), samplesPerBucket = 2)
        state.consume(buffer, offset = 8, size = 8, channels = 1, floatPcm = false)
        assertEquals(0.5f, state.peaks[0], 1e-6f)
        assertEquals(1f, state.peaks[1], 1e-6f)
    }

    @Test
    fun `float samples are read as four byte values`() {
        // The bytes are little-endian PCM while the buffer's own order is big-endian (the default
        // of a wrapped or allocated buffer): the read must not depend on that order.
        val buffer = ByteBuffer.wrap(pcmFloat(0.25f, -0.75f, 0.1f, 0.6f))
        val state = WaveformProvider.BucketState(peaks = FloatArray(2), samplesPerBucket = 2)
        state.consume(buffer, offset = 0, size = 16, channels = 1, floatPcm = true)
        assertEquals(0.75f, state.peaks[0], 1e-6f)
        assertEquals(0.6f, state.peaks[1], 1e-6f)
    }

    @Test
    fun `stereo frames fold the first channel and a short tail is ignored`() {
        val buffer = ByteBuffer.wrap(pcm16(16384, 0, -32768, 0, 4096 /* a lone sample: no full frame */))
        val state = WaveformProvider.BucketState(peaks = FloatArray(2), samplesPerBucket = 2)
        state.consume(buffer, offset = 0, size = 10, channels = 2, floatPcm = false)
        assertEquals(1f, state.peaks[0], 1e-6f)
        // One frame folded into the second bucket: it is not full, so it stays unwritten.
        assertEquals(0f, state.peaks[1], 0f)
    }

    @Test
    fun `a full bucket set stops consuming`() {
        val buffer = ByteBuffer.wrap(pcm16(100, 100, 100, 100, 32000, 32000))
        val state = WaveformProvider.BucketState(peaks = FloatArray(1), samplesPerBucket = 2)
        state.consume(buffer, offset = 0, size = 12, channels = 1, floatPcm = false)
        // Only the first two samples belong to the one bucket; the loud tail is never folded.
        assertEquals(100f / 32768f, state.peaks[0], 1e-6f)
    }
}
