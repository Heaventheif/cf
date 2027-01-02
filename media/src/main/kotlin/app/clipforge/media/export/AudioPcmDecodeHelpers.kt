package app.clipforge.media.export

import android.media.MediaFormat
import java.nio.FloatBuffer
import java.nio.ShortBuffer

/**
 * P2.10 — the shared, PURE audio-decode math used by [AudioContributionDecoder] (export) and the
 * preview's `PreviewAudioEngine.SourceFeeder`:
 *  - PCM frame counting for BOTH encodings (16-bit and FLOAT);
 *  - per-sample channel reads (ShortBuffer ÷ 32768, FloatBuffer as-is);
 *  - guarded `MediaFormat` reads (containsKey — some decoders omit keys on the output format);
 *  - float-PCM detection (KEY_PCM_ENCODING == ENCODING_PCM_FLOAT);
 *  - the decoder-rate-change predicate the preview's resampler ratio follows.
 */
internal object AudioPcmDecodeHelpers {

    /** PCM frames in an output buffer of [infoSize] bytes at [channels] and [pcmFloat] encoding. */
    fun frameCount(infoSize: Int, channels: Int, pcmFloat: Boolean): Int {
        val bytesPerSample = if (pcmFloat) 4 else 2
        val denom = bytesPerSample * channels.coerceAtLeast(1)
        return (infoSize.coerceAtLeast(0) / denom).coerceAtLeast(0)
    }

    /** A 16-bit PCM sample normalized to −1..1 (÷32768). */
    fun shortSample(raw: Short): Float = raw / 32768f

    /** A float-PCM sample, passed through UNCLAMPED (the mixdown's final pass clamps). */
    fun floatSample(raw: Float): Float = raw

    /**
     * The sample of [channel] in [frame] from whichever buffer is set (exactly one):
     * mono sources duplicate channel 0 into every channel.
     */
    fun channelSample(
        fb: FloatBuffer?,
        sb: ShortBuffer?,
        frame: Int,
        channel: Int,
        channels: Int = 1,
    ): Float = when {
        fb != null -> fb.get(frame * channels + channel)
        sb != null -> shortSample(sb.get(frame * channels + channel))
        else -> 0f
    }

    /** MediaFormat.getInteger(KEY_SAMPLE_RATE) with a safe fallback for missing keys. */
    fun sampleRateOr(format: MediaFormat, fallback: Int): Int =
        if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
            format.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(1)
        } else fallback

    /** MediaFormat.getInteger(KEY_CHANNEL_COUNT) with a safe fallback for missing keys. */
    fun channelCountOr(format: MediaFormat, fallback: Int): Int =
        if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
            format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
        } else fallback

    /** True when the format explicitly announces float PCM. */
    fun isPcmFloat(format: MediaFormat): Boolean =
        format.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
            format.getInteger(MediaFormat.KEY_PCM_ENCODING) == android.media.AudioFormat.ENCODING_PCM_FLOAT

    /**
     * True when a NEW sample rate [candidate] genuinely differs from [current] (and is valid) —
     * the preview's resampler ratio must follow exactly these changes, never a reset glitch on
     * a repeated/garbage value.
     */
    fun rateChanged(current: Int, candidate: Int): Boolean =
        candidate > 0 && candidate != current

    /** The decoder's current PCM layout while a source is being decoded. */
    data class DecodedPcmFormat(
        val sampleRate: Int,
        val channels: Int,
        val pcmFloat: Boolean,
    )

    /**
     * Applies a decoder OUTPUT format announcement to the current layout. Rate and channel count
     * keep their previous value when the key is absent; float PCM is true only when the new
     * format explicitly announces ENCODING_PCM_FLOAT.
     */
    fun applyOutputFormat(format: MediaFormat, current: DecodedPcmFormat): DecodedPcmFormat =
        DecodedPcmFormat(
            sampleRate = sampleRateOr(format, current.sampleRate),
            channels = channelCountOr(format, current.channels),
            pcmFloat = isPcmFloat(format),
        )
}
