package app.clipforge.media.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * P2.10: the audio-decode helper math shared by `AudioContributionDecoder` (export) and the
 * preview's feeder — PCM frame counting and per-sample float conversion for BOTH encodings
 * (16-bit PCM ÷32768 and native FLOAT read as-is), with guarded (containsKey) format reads.
 */
@RunWith(RobolectricTestRunner::class)
class AudioPcmDecodeHelpersTest {

    // ───────────────────── Frame counting ─────────────────────

    @Test
    fun `frame count divides by bytes-per-sample x channels for both encodings`() {
        // 16-bit PCM, stereo: 960 bytes = 240 frames.
        assertEquals(240, AudioPcmDecodeHelpers.frameCount(infoSize = 960, channels = 2, pcmFloat = false))
        // FLOAT PCM, stereo: 1920 bytes = 240 frames.
        assertEquals(240, AudioPcmDecodeHelpers.frameCount(infoSize = 1920, channels = 2, pcmFloat = true))
        // Mono float: 480 bytes = 120 frames.
        assertEquals(120, AudioPcmDecodeHelpers.frameCount(infoSize = 480, channels = 1, pcmFloat = true))
        // Odd/partial tails never produce negative counts.
        assertEquals(119, AudioPcmDecodeHelpers.frameCount(infoSize = 479, channels = 1, pcmFloat = true))
        assertEquals(0, AudioPcmDecodeHelpers.frameCount(infoSize = 0, channels = 2, pcmFloat = true))
    }

    // ───────────────────── Sample conversion ─────────────────────

    @Test
    fun `16-bit PCM samples divide by 32768`() {
        assertEquals(-1f, AudioPcmDecodeHelpers.shortSample(-32768), 1e-6f)
        assertEquals(0f, AudioPcmDecodeHelpers.shortSample(0), 1e-6f)
        assertEquals(32767 / 32768f, AudioPcmDecodeHelpers.shortSample(32767), 1e-6f)
    }

    @Test
    fun `float PCM samples pass through unclamped`() {
        // Float decoders output values beyond ±1.0 on misbehaving sources — the mixdown's own
        // final pass clamps; the read itself must not silently clip.
        assertEquals(1.7f, AudioPcmDecodeHelpers.floatSample(1.7f), 0f)
        assertEquals(-2.3f, AudioPcmDecodeHelpers.floatSample(-2.3f), 0f)
    }

    @Test
    fun `a native-order float buffer reads interleaved stereo frames`() {
        val bb = ByteBuffer.allocate(8 * 4).order(ByteOrder.nativeOrder())
        val floats = floatArrayOf(0.1f, 0.2f, 0.3f, 0.4f, 0.5f, 0.6f, 0.7f, 0.8f)
        floats.forEach { bb.putFloat(it) }
        bb.flip()
        val fb = bb.asFloatBuffer()
        val l = AudioPcmDecodeHelpers.channelSample(fb, null, frame = 1, channel = 0, channels = 2)
        val r = AudioPcmDecodeHelpers.channelSample(fb, null, frame = 1, channel = 1, channels = 2)
        assertEquals(0.3f, l, 1e-6f)
        assertEquals(0.4f, r, 1e-6f)
    }

    @Test
    fun `a short buffer reads interleaved stereo frames`() {
        val bb = ByteBuffer.allocate(4 * 2).order(ByteOrder.nativeOrder())
        // frames: [1000, 2000], [3000, 4000] (16-bit little-endian native).
        shortArrayOf(1000, 2000, 3000, 4000).forEach { bb.putShort(it) }
        bb.flip()
        val sb = bb.asShortBuffer()
        val l = AudioPcmDecodeHelpers.channelSample(null, sb, frame = 1, channel = 0, channels = 2)
        val r = AudioPcmDecodeHelpers.channelSample(null, sb, frame = 1, channel = 1, channels = 2)
        assertEquals(3000 / 32768f, l, 1e-6f)
        assertEquals(4000 / 32768f, r, 1e-6f)
    }

    // ───────────────────── Sample-rate update math ─────────────────────

    @Test
    fun `the resampler ratio follows a decoder rate change`() {
        // PreviewAudioEngine: ratio = srcRate * speed / 48k. 44.1k→48k announcement mid-stream:
        val oldRatio = 44_100.0 * 1.0 / 48_000
        val newRatio = 48_000.0 * 1.0 / 48_000
        assertEquals(0.91875, oldRatio, 1e-6)
        assertEquals(1.0, newRatio, 1e-9)
        // A genuine CHANGE swaps the ratio; the same rate keeps it (no reset glitch).
        assertTrue(AudioPcmDecodeHelpers.rateChanged(44_100, 48_000))
        assertFalse(AudioPcmDecodeHelpers.rateChanged(48_000, 48_000))
        assertFalse(AudioPcmDecodeHelpers.rateChanged(48_000, 0))   // garbage candidate: keep the old
    }

    @Test
    fun `guarded format reads never crash on missing keys`() {
        // The containsKey-guard contract: a missing key falls back, never getInteger-crashes.
        val format = android.media.MediaFormat()   // empty format
        assertEquals(
            AudioMixdown.DEFAULT_SRC_RATE,
            AudioPcmDecodeHelpers.sampleRateOr(format, AudioMixdown.DEFAULT_SRC_RATE),
        )
        assertEquals(1, AudioPcmDecodeHelpers.channelCountOr(format, 1))
        // A populated format reads through.
        val populated = android.media.MediaFormat().apply {
            setInteger(android.media.MediaFormat.KEY_SAMPLE_RATE, 44_100)
            setInteger(android.media.MediaFormat.KEY_CHANNEL_COUNT, 2)
        }
        assertEquals(44_100, AudioPcmDecodeHelpers.sampleRateOr(populated, AudioMixdown.DEFAULT_SRC_RATE))
        assertEquals(2, AudioPcmDecodeHelpers.channelCountOr(populated, 1))
    }

    @Test
    fun `float encoding detection needs the explicit key`() {
        val withoutKey = android.media.MediaFormat()
        assertFalse(AudioPcmDecodeHelpers.isPcmFloat(withoutKey))
        val withFloat = android.media.MediaFormat().apply {
            setInteger(
                android.media.MediaFormat.KEY_PCM_ENCODING,
                android.media.AudioFormat.ENCODING_PCM_FLOAT,
            )
        }
        assertTrue(AudioPcmDecodeHelpers.isPcmFloat(withFloat))
        val with16 = android.media.MediaFormat().apply {
            setInteger(
                android.media.MediaFormat.KEY_PCM_ENCODING,
                android.media.AudioFormat.ENCODING_PCM_16BIT,
            )
        }
        assertFalse(AudioPcmDecodeHelpers.isPcmFloat(with16))
    }
}
