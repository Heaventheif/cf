package app.clipforge.media.export

import android.media.AudioFormat
import android.media.MediaFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Mid-stream decoder OUTPUT format changes (MediaCodec.INFO_OUTPUT_FORMAT_CHANGED):
 * the sample rate, channel count and PCM encoding (16-bit vs float) must all follow the
 * announcement, while keys the decoder omits keep their previous value. This is the pure
 * state transition AudioContributionDecoder applies before re-sizing its resampler/anti-alias
 * window and choosing FloatBuffer vs ShortBuffer.
 */
@RunWith(RobolectricTestRunner::class)
class AudioMixdownFormatChangeTest {

    private fun format(
        sampleRate: Int? = null,
        channels: Int? = null,
        pcmEncoding: Int? = null,
    ): MediaFormat = MediaFormat().apply {
        sampleRate?.let { setInteger(MediaFormat.KEY_SAMPLE_RATE, it) }
        channels?.let { setInteger(MediaFormat.KEY_CHANNEL_COUNT, it) }
        pcmEncoding?.let { setInteger(MediaFormat.KEY_PCM_ENCODING, it) }
    }

    private val initial = AudioPcmDecodeHelpers.DecodedPcmFormat(
        sampleRate = 44_100,
        channels = 2,
        pcmFloat = false,
    )

    @Test
    fun `output format change updates rate channels and float pcm together`() {
        val updated = AudioPcmDecodeHelpers.applyOutputFormat(
            format(
                sampleRate = 48_000,
                channels = 1,
                pcmEncoding = AudioFormat.ENCODING_PCM_FLOAT,
            ),
            initial,
        )
        assertEquals(48_000, updated.sampleRate)
        assertEquals(1, updated.channels)
        assertTrue(updated.pcmFloat)
    }

    @Test
    fun `rate change alone keeps channels and switches back to 16-bit when pcm key is absent`() {
        val floatStereo = initial.copy(pcmFloat = true)
        val updated = AudioPcmDecodeHelpers.applyOutputFormat(
            format(sampleRate = 96_000),
            floatStereo,
        )
        assertEquals(96_000, updated.sampleRate)
        assertEquals(2, updated.channels)
        assertFalse("a format without KEY_PCM_ENCODING is 16-bit PCM", updated.pcmFloat)
    }

    @Test
    fun `channel change alone keeps the previous rate and float flag`() {
        val floatStereo = initial.copy(sampleRate = 48_000, pcmFloat = true)
        val updated = AudioPcmDecodeHelpers.applyOutputFormat(
            format(channels = 1, pcmEncoding = AudioFormat.ENCODING_PCM_FLOAT),
            floatStereo,
        )
        assertEquals(48_000, updated.sampleRate)
        assertEquals(1, updated.channels)
        assertTrue(updated.pcmFloat)
    }

    @Test
    fun `explicit 16-bit pcm switches a float decoder back to short samples`() {
        val floatMono = AudioPcmDecodeHelpers.DecodedPcmFormat(48_000, 1, pcmFloat = true)
        val updated = AudioPcmDecodeHelpers.applyOutputFormat(
            format(pcmEncoding = AudioFormat.ENCODING_PCM_16BIT),
            floatMono,
        )
        assertFalse(updated.pcmFloat)
        assertEquals(48_000, updated.sampleRate)
        assertEquals(1, updated.channels)
    }

    @Test
    fun `empty output format keeps rate and channels and clamps garbage to valid values`() {
        val unchanged = AudioPcmDecodeHelpers.applyOutputFormat(format(), initial)
        assertEquals(44_100, unchanged.sampleRate)
        assertEquals(2, unchanged.channels)
        assertFalse(unchanged.pcmFloat)

        val clamped = AudioPcmDecodeHelpers.applyOutputFormat(
            format(sampleRate = 0, channels = -3),
            initial,
        )
        assertEquals(1, clamped.sampleRate)
        assertEquals(1, clamped.channels)
    }

    @Test
    fun `float format frames are counted with 4 bytes per sample and read as floats`() {
        val updated = AudioPcmDecodeHelpers.applyOutputFormat(
            format(sampleRate = 48_000, channels = 2, pcmEncoding = AudioFormat.ENCODING_PCM_FLOAT),
            initial,
        )
        // 128 bytes = 16 stereo frames (4 bytes/sample) or 32 mono frames; 16-bit would be 32/64.
        assertEquals(16, AudioPcmDecodeHelpers.frameCount(128, updated.channels, updated.pcmFloat))
        assertEquals(32, AudioPcmDecodeHelpers.frameCount(128, channels = 1, pcmFloat = updated.pcmFloat))
        assertEquals(32, AudioPcmDecodeHelpers.frameCount(128, channels = 2, pcmFloat = false))
    }
}
