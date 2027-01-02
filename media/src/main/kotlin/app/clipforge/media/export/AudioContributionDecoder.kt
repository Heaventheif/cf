package app.clipforge.media.export

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import app.clipforge.core.model.export.ExportErrorCodes
import app.clipforge.core.model.media.AudioSampleRate
import app.clipforge.media.api.AudioSourceException
import app.clipforge.media.audio.dsp.AudioDspChain
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.RandomAccessFile
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import kotlin.math.ceil
import kotlin.math.min

/**
 * Decodes one [AudioMixdown.Contribution] into the shared float accumulator: opens the
 * audio track, configures the platform decoder, handles mid-stream output format changes
 * (rate, channels, float PCM) and feeds the resampler/anti-alias path. Output frames stay
 * on the single 48 kHz timeline grid; bounds and guards are unchanged from the original
 * mixdown loop.
 */
internal object AudioContributionDecoder {

    private const val TIMEOUT_US = 10_000L
    private const val CHUNK_FRAMES = 16_384

    /** ~2s of empty 10ms dequeues before declaring the decoder stalled. */
    private const val MAX_STALL_SPINS = 200

    suspend fun decode(
        context: Context,
        c: AudioMixdown.Contribution,
        raf: RandomAccessFile,
        totalFrames: Long,
    ): Boolean {
        val name = c.label.ifBlank { c.uri }
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            val track = openAudioTrack(extractor, context, c, name)
                ?: return false
            extractor.selectTrack(track.index)
            extractor.seekTo(c.sourceInUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

            val decoder = MediaCodec.createDecoderByType(track.format.getString(MediaFormat.KEY_MIME)!!)
            codec = decoder
            decoder.configure(track.format, null, null, 0)
            decoder.start()

            val srcRate = AudioPcmDecodeHelpers.sampleRateOr(
                track.format, AudioMixdown.DEFAULT_SRC_RATE,
            )
            val srcChannels = AudioPcmDecodeHelpers.channelCountOr(track.format, 1)
            return DecoderRun(c, name, extractor, decoder, raf, totalFrames, srcRate, srcChannels).run()
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private class AudioTrack(val index: Int, val format: MediaFormat)

    private fun openAudioTrack(
        extractor: MediaExtractor,
        context: Context,
        c: AudioMixdown.Contribution,
        name: String,
    ): AudioTrack? {
        try {
            extractor.setDataSource(context, Uri.parse(c.uri), null)
        } catch (e: Exception) {
            // Named failures — a source the project requires must not silently vanish from the mix.
            throw AudioSourceException(
                "Could not open audio source '$name': ${e.message}", e,
                ExportErrorCodes.AUDIO_OPEN_FAILED,
            )
        }
        for (i in 0 until extractor.trackCount) {
            val f = extractor.getTrackFormat(i)
            if ((f.getString(MediaFormat.KEY_MIME) ?: "").startsWith("audio/")) {
                return AudioTrack(i, f)
            }
        }
        // REQUIRED sources without an audio track FAIL the export; a video legitimately without audio
        // (required=false) is skipped.
        if (c.required) {
            throw AudioSourceException(
                "Required audio source '$name' has no audio track.", null,
                ExportErrorCodes.AUDIO_SOURCE_NO_TRACK,
            )
        }
        return null
    }

    /**
     * State for one contribution decode: feeds the codec, consumes PCM output, applies
     * format changes and writes resampled stereo frames through [PcmSink].
     */
    private class DecoderRun(
        private val c: AudioMixdown.Contribution,
        private val name: String,
        private val extractor: MediaExtractor,
        private val decoder: MediaCodec,
        raf: RandomAccessFile,
        totalFrames: Long,
        srcRate: Int,
        srcChannels: Int,
    ) {
        private val speed = if (c.speed > 0.0) c.speed else 1.0
        private var srcRate = srcRate
        private var srcChannels = srcChannels
        private var pcmFloat = false

        private val antiAlias = AntiAliasFilter(speed * srcRate / AudioSampleRate.HZ)

        // One audio effect chain per contribution (fresh state at the start of the span).
        private val dsp = AudioDspChain.forEffects(c.dspEffects).also { it.reset() }

        private var havePrev = false
        private var prevL = 0f
        private var prevR = 0f
        private var prevT = 0.0
        private var outIndex = ceil(c.startUs * AudioSampleRate.HZ / 1_000_000.0).toLong()
            .coerceAtLeast(0L)   // a clip before 0 must not seek the raf to a negative frame
        private val endOutIndex = min(
            totalFrames,
            ceil((c.startUs + c.durationUs) * AudioSampleRate.HZ / 1_000_000.0).toLong(),
        )

        private val sink = PcmSink(raf, outIndex)
        private val info = MediaCodec.BufferInfo()
        private var inputDone = false
        private var outputDone = false
        private var stallSpins = 0

        suspend fun run(): Boolean {
            while (!outputDone) {
                currentCoroutineContext().ensureActive()
                // Feed EVERY free input slot and drain EVERY available output
                // buffer per cycle (non-blocking once the first arrives). The old one-in/one-out
                // shape spent up to 10 ms per tiny buffer on codecs that emit small PCM chunks —
                // slow-but-correct became just fast; EOS semantics unchanged.
                if (!inputDone) feedInput()
                drainOutput()
            }
            sink.flush()
            return sink.wrote
        }

        private fun feedInput() {
            while (true) {
                val inIdx = decoder.dequeueInputBuffer(TIMEOUT_US)
                if (inIdx < 0) return
                val inBuf = decoder.getInputBuffer(inIdx)!!
                val size = extractor.readSampleData(inBuf, 0)
                val sampleTime = extractor.sampleTime
                if (size < 0 || sampleTime > c.sourceOutUs + 500_000L) {
                    decoder.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    inputDone = true
                    return
                }
                decoder.queueInputBuffer(inIdx, 0, size, sampleTime, 0)
                extractor.advance()
            }
        }

        private fun drainOutput() {
            // Drain all buffers available NOW; the first dequeue keeps the blocking timeout
            // (waiting for the decoder to catch up), the rest are non-blocking.
            var drained = 0
            while (!outputDone) {
                val outIdx = decoder.dequeueOutputBuffer(info, if (drained == 0) TIMEOUT_US else 0L)
                when {
                    outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        // Bounded stall guard (mirrors VideoFrameDecoder): a corrupt
                        // decoder that never emits again must not hang the export.
                        stallSpins++
                        if (stallSpins >= MAX_STALL_SPINS) throw stalled()
                        break
                    }
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        stallSpins = 0
                        applyFormatChange()
                    }
                    outIdx >= 0 -> {
                        stallSpins = 0
                        consumeBuffer(outIdx)
                    }
                }
                drained++
            }
        }

        private fun stalled(): AudioSourceException = AudioSourceException(
            "Audio source '$name' stalled while decoding.", null,
            ExportErrorCodes.AUDIO_SOURCE_DECODE,
        )

        private fun applyFormatChange() {
            // P2.10: guarded reads (some decoders omit keys) + the REAL
            // sample rate / channel count / PCM encoding from the output
            // format — the track format's values can be stale.
            val updated = AudioPcmDecodeHelpers.applyOutputFormat(
                decoder.outputFormat,
                AudioPcmDecodeHelpers.DecodedPcmFormat(srcRate, srcChannels, pcmFloat),
            )
            srcRate = updated.sampleRate
            srcChannels = updated.channels
            pcmFloat = updated.pcmFloat
            // Phase 2.3: the rate change moves the resampling step — re-size the
            // anti-alias window (the ring resets; a fresh window re-primes in ≤ 64 samples).
            antiAlias.configure(speed * srcRate / AudioSampleRate.HZ)
        }

        private fun consumeBuffer(outIdx: Int) {
            val out = decoder.getOutputBuffer(outIdx)
            if (out != null && info.size > 0) {
                out.order(ByteOrder.nativeOrder())
                out.position(info.offset)
                out.limit(info.offset + info.size)
                // P2.10: read FLOAT PCM as floats (a float-decoding source
                // read through asShortBuffer produced garbage/half-rate noise);
                // 16-bit PCM divides by 32768 as before.
                val frames = AudioPcmDecodeHelpers.frameCount(info.size, srcChannels, pcmFloat)
                val fb = if (pcmFloat) out.asFloatBuffer() else null
                val shorts = if (!pcmFloat) out.asShortBuffer() else null
                consumeFrames(fb, shorts, frames)
            }
            decoder.releaseOutputBuffer(outIdx, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
        }

        private fun consumeFrames(fb: FloatBuffer?, shorts: ShortBuffer?, frames: Int) {
            var i = 0
            while (i < frames && !outputDone) {
                val ts = info.presentationTimeUs + i * 1_000_000.0 / srcRate
                val lRaw = readFrameSample(fb, shorts, i * srcChannels)
                val rRaw = if (srcChannels > 1) {
                    readFrameSample(fb, shorts, i * srcChannels + 1)
                } else {
                    lRaw
                }
                i++
                processSourceFrame(ts, lRaw, rRaw)
            }
        }

        private fun readFrameSample(fb: FloatBuffer?, shorts: ShortBuffer?, index: Int): Float =
            if (fb != null) fb.get(index) else shorts!!.get(index) / 32768f

        private fun processSourceFrame(ts: Double, lRaw: Float, rRaw: Float) {
            when {
                ts < c.sourceInUs -> Unit
                ts > c.sourceOutUs + 100_000L -> outputDone = true
                else -> processInRangeSample(ts, lRaw, rRaw)
            }
        }

        private fun processInRangeSample(ts: Double, lRaw: Float, rRaw: Float) {
            // Phase 2.3: filter the pair through the (possibly
            // bypassing) anti-alias window before interpolation.
            antiAlias.push(lRaw, rRaw)
            val l = antiAlias.outL
            val r = antiAlias.outR
            if (!havePrev) {
                prevL = l; prevR = r; prevT = ts; havePrev = true
            } else {
                outIndex = AudioMixResampler.resampleSpan(
                    c, outIndex, endOutIndex, speed,
                    AudioMixResampler.SpanInput(prevT, prevL, prevR, ts, l, r), dsp,
                ) { index, lv, rv -> sink.emit(index, lv, rv) }
                prevL = l; prevR = r; prevT = ts
                if (outIndex >= endOutIndex) outputDone = true
            }
        }
    }

    /** Contiguous stereo output frame buffer flushed into the accumulator in chunks. */
    private class PcmSink(private val raf: RandomAccessFile, startFrame: Long) {
        private val buf = FloatArray(CHUNK_FRAMES * 2)
        private var bufStart = startFrame
        private var bufCount = 0
        var wrote = false
            private set

        fun emit(index: Long, l: Float, r: Float) {
            if (index != bufStart + bufCount) {
                flush()
                bufStart = index
            }
            if (bufCount == CHUNK_FRAMES) {
                flush()
                bufStart = index
            }
            buf[bufCount * 2] = l          // raw float: no clamping before the final pass
            buf[bufCount * 2 + 1] = r
            bufCount++
        }

        fun flush() {
            if (bufCount > 0) {
                AudioMixAccumulator.accumulate(raf, bufStart, buf, bufCount)
                wrote = true
                bufStart += bufCount
                bufCount = 0
            }
        }
    }
}
