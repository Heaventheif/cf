package app.clipforge.media.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Test

import kotlin.math.abs

class AudioMixdownGainTest {

    private fun clip(volume: Double = 1.0, fadeIn: Long = 0L, fadeOut: Long = 0L) =
        AudioMixdown.Contribution(
            uri = "x", sourceInUs = 0, sourceOutUs = 10_000_000, startUs = 0,
            durationUs = 10_000_000, speed = 1.0, volume = volume,
            fadeInUs = fadeIn, fadeOutUs = fadeOut,
        )

    @Test
    fun plainVolume_isConstant() {
        assertEquals(0.5f, AudioMixdown.gainAt(3_000_000.0, clip(volume = 0.5)), 1e-6f)
    }

    @Test
    fun fadeIn_rampsFromZeroToFull() {
        val c = clip(fadeIn = 2_000_000)
        assertEquals(0f, AudioMixdown.gainAt(0.0, c), 1e-6f)
        assertEquals(0.5f, AudioMixdown.gainAt(1_000_000.0, c), 1e-6f)
        assertEquals(1f, AudioMixdown.gainAt(5_000_000.0, c), 1e-6f)
    }

    @Test
    fun fadeOut_rampsToZeroAtTheEnd() {
        val c = clip(fadeOut = 2_000_000)
        assertEquals(1f, AudioMixdown.gainAt(5_000_000.0, c), 1e-6f)
        assertEquals(0.5f, AudioMixdown.gainAt(9_000_000.0, c), 1e-6f)
        assertEquals(0f, AudioMixdown.gainAt(10_000_000.0, c), 1e-6f)
    }

    @Test
    fun softLimit_isIdentityBelowTheKnee() {
        assertEquals(0.5f, AudioMixdown.softLimit(0.5f), 0f)
        assertEquals(-0.9f, AudioMixdown.softLimit(-0.9f), 0f)
        assertEquals(0.95f, AudioMixdown.softLimit(0.95f), 0f)
    }

    @Test
    fun softLimit_neverExceedsFullScale() {
        listOf(1f, 1.5f, 5f, 100f, -3f, -100f).forEach {
            assertTrue("input $it", kotlin.math.abs(AudioMixdown.softLimit(it)) <= 1f)
        }
    }

    @Test
    fun softLimit_isMonotonicAndContinuousAtTheKnee() {
        var previous = -2f
        var x = -3f
        while (x <= 3f) {
            val y = AudioMixdown.softLimit(x)
            assertTrue("not monotonic at $x", y >= previous - 1e-6f)
            previous = y
            x += 0.01f
        }
        assertEquals(0.9501f, AudioMixdown.softLimit(0.9501f), 1e-3f)
    }

    // float accumulation

    private fun readWavSamples(wav: File): ShortArray {
        val bytes = wav.readBytes()
        assertEquals("RIFF", String(bytes, 0, 4))
        val body = ByteBuffer.wrap(bytes, 44, bytes.size - 44).order(ByteOrder.LITTLE_ENDIAN)
        return ShortArray((bytes.size - 44) / 2) { body.getShort() }
    }

    @Test
    fun overlappingLoudClips_sumInFloat_soThereIsNoZipperDistortion() {
        val acc = File.createTempFile("acc", ".bin")
        val wav = File.createTempFile("mix", ".wav")
        try {
            RandomAccessFile(acc, "rw").use { raf ->
                raf.setLength(4L * 8)                    // 4 stereo frames of float32
                val loud = FloatArray(8) { 0.8f }
                AudioMixdown.accumulate(raf, 0, loud, 4)
                AudioMixdown.accumulate(raf, 0, loud, 4)  // true sum = 1.6
                AudioMixdown.finalizeWav(raf, wav, 4)
            }
            val s = readWavSamples(wav)
            assertEquals(8, s.size)
            assertTrue(s.all { it == s[0] })
            assertTrue(s[0] in 30_000..32_767)
        } finally {
            acc.delete(); wav.delete()
        }
    }

    @Test
    fun accumulate_reusesScratchBuffer_acrossDifferentChunkSizes() {
        val acc = File.createTempFile("acc", ".bin")
        val wav = File.createTempFile("mix", ".wav")
        try {
            RandomAccessFile(acc, "rw").use { raf ->
                raf.setLength(6L * 8)
                // Large chunk first (grows the scratch buffer), then a smaller chunk at a
                // different offset; the tail of the old larger buffer must not leak in.
                val big = FloatArray(8) { 0.25f }
                AudioMixdown.accumulate(raf, 0, big, 4)
                val small = floatArrayOf(0.5f, -0.5f)
                AudioMixdown.accumulate(raf, 4, small, 1)
                AudioMixdown.finalizeWav(raf, wav, 5)
            }
            val s = readWavSamples(wav)
            assertEquals(10, s.size)
            // Frames 0..3 = 0.25; frame 4 = 0.5 (mixed from the smaller chunk).
            for (i in 0 until 8) assertTrue("sample $i=${s[i]}", abs(s[i] - 8191) <= 2)
            assertTrue(abs(s[8] - 16_383) <= 2)
            assertTrue(abs(s[9] + 16_383) <= 2)
            assertTrue(s.all { it.toInt() != 0 })
        } finally {
            acc.delete(); wav.delete()
        }
    }

    @Test
    fun quietMix_passesThroughUnchanged() {
        val acc = File.createTempFile("acc", ".bin")
        val wav = File.createTempFile("mix", ".wav")
        try {
            RandomAccessFile(acc, "rw").use { raf ->
                raf.setLength(2L * 8)
                val half = FloatArray(4) { 0.25f }
                AudioMixdown.accumulate(raf, 0, half, 2)
                AudioMixdown.accumulate(raf, 0, half, 2)  // sum = 0.5
                AudioMixdown.finalizeWav(raf, wav, 2)
            }
            val s = readWavSamples(wav)
            assertTrue(s.all { kotlin.math.abs(it - 16_383) <= 1 })
        } finally {
            acc.delete(); wav.delete()
        }
    }
}
