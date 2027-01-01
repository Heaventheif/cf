package app.clipforge.media.export

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.util.Log
import app.clipforge.core.model.media.AudioSampleRate
import app.clipforge.media.rendering.gl.MuxPlan
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile

/**
 * DEFECT D's pure decision: the consecutive-idle stall rule for a step-loop draining an
 * encoder to EOS. A TOTAL-step cap would be WRONG (encoding the whole audio track
 * legitimately needs thousands of productive steps); only CONSECUTIVE no-progress steps
 * (no input consumed, no output drained) mean the codec is dead.
 *
 * Usage: `val stall = AacIdleStepGuard(); while (!step(...)) stall.record(madeProgress)`.
 */
internal class AacIdleStepGuard(
    private val limit: Int = AacTrackEncoder.EOS_DRAIN_LIMIT,
    private val onStall: () -> Nothing = {
        throw IllegalStateException(
            "the AAC encoder stalled: ${AacTrackEncoder.EOS_DRAIN_LIMIT} consecutive steps " +
                "consumed no input and drained no output",
        )
    },
) {
    private var idleSteps = 0

    /** Records one step's outcome: true = progress (input or output moved). */
    fun record(madeProgress: Boolean) {
        if (madeProgress) idleSteps = 0 else if (++idleSteps >= limit) onStall()
    }

    /** Consecutive idle steps so far (for tests). */
    val consecutiveIdle: Int get() = idleSteps
}

/**
 * The export's audio track: an AAC encoder fed from the mixdown WAV (44-byte RIFF header,
 * 16-bit stereo PCM) plus a silence tail up to the timeline duration. The feed and drain logic
 * is the one the two-pass path has always run; both export paths call this class, so they
 * produce the same audio samples.
 *
 * Each [step] feeds at most one input buffer and drains the encoder once. Encoded samples are
 * handed to [onSample] while the codec buffer is still valid, so the callback must consume or
 * copy them before returning.
 */
internal class AacTrackEncoder(
    mixFile: File,
    private val mixSpanUs: Long,
    private val durationUs: Long,
    private val encoder: MediaCodec,
    private val onSample: (java.nio.ByteBuffer, MediaCodec.BufferInfo) -> Unit,
) : Closeable {

    private val wavRaf = RandomAccessFile(mixFile, "r")
    private val wavReadBuf = ByteArray(MuxPlan.AAC_INPUT_FEED_BYTES)
    private val info = MediaCodec.BufferInfo()
    private var wavFrame = 0L
    private var drainTimeoutUs = 0L
    private var silenceQueued = false
    private var sawInputEOS = false
    private var outputEosSeen = false

    /**
     * DEFECT D: whether the LAST [step] made progress — an input buffer was consumed (WAV
     * data, silence or the EOS marker) or an output buffer was drained (sample/format/EOS).
     * A caller looping to EOS must abort after [EOS_DRAIN_LIMIT] CONSECUTIVE no-progress
     * steps; a TOTAL-step cap would be wrong (a long audio track legitimately needs
     * thousands of productive steps).
     */
    var madeProgress: Boolean = false
        private set

    /** Last input presentation time fed from the WAV body; the silence tail starts after it. */
    private var lastWavInputPtsUs = -1L

    init {
        wavRaf.seek(WAV_HEADER_BYTES)
    }

    /**
     * One feed-and-drain round. Waits up to [inputTimeoutUs] for an input buffer and
     * [outputTimeoutUs] for an output buffer (0 = never wait). Returns true once the encoder's
     * end-of-stream has been seen. [madeProgress] reports whether this round consumed an input
     * buffer or drained an output buffer (the stall detector's signal).
     */
    fun step(inputTimeoutUs: Long, outputTimeoutUs: Long): Boolean {
        if (outputEosSeen) {
            madeProgress = false
            return true
        }
        madeProgress = false
        if (!sawInputEOS) feedInput(inputTimeoutUs)
        drainTimeoutUs = outputTimeoutUs
        return drainOutput().also { outputEosSeen = it }
    }

    val eosSeen: Boolean get() = outputEosSeen

    override fun close() {
        runCatching { wavRaf.close() }
    }

    private fun feedInput(timeoutUs: Long) {
        val inIdx = encoder.dequeueInputBuffer(timeoutUs)
        if (inIdx < 0) return
        madeProgress = true
        val inBuf = encoder.getInputBuffer(inIdx)!!
        // The mixdown WAV is read in pieces that always fit the encoder's input buffer:
        // MediaExtractor.readSampleData on the WAV returned samples larger than the AAC input
        // buffer on some devices (RMX3910) -> IllegalArgumentException.
        val maxBytes = (minOf(inBuf.capacity(), wavReadBuf.size) / 4) * 4
        var n = -1
        var pts = 0L
        if (maxBytes >= 4) {
            val r = wavRaf.read(wavReadBuf, 0, maxBytes)
            val aligned = (r / 4) * 4
            if (aligned > 0) {
                if (r > aligned) wavRaf.seek(wavRaf.filePointer - (r - aligned))
                inBuf.clear()
                inBuf.put(wavReadBuf, 0, aligned)
                pts = wavFrame * 1_000_000L / AudioSampleRate.HZ
                wavFrame += aligned / 4
                n = aligned
            }
        }
        if (n < 0) {
            if (!silenceQueued) {
                silenceQueued = true
                // Feed the padding FIRST; it acquires more input buffers as needed and drains
                // output after every chunk so the codec never stalls. When the tail is empty
                // (the millisecond-aligned normal case) it queues the EOS on THIS buffer.
                // The tail starts AFTER the last WAV-fed microsecond so input timestamps stay
                // strictly increasing (OEM muxers reject duplicates).
                //
                // DEFECT C: sawInputEOS comes from what queueSilenceInput actually did — a
                // sub-frame gap (frames <= 0) queues the EOS inside, and the old re-derived
                // condition (mixSpanUs >= durationUs) missed exactly that case, so the next
                // exhausted read queued a SECOND EOS (IllegalStateException from the codec).
                sawInputEOS = queueSilenceInput(
                    inIdx,
                    fromUs = silenceFromUs(mixSpanUs, lastWavInputPtsUs),
                    toUs = durationUs,
                )
            } else {
                encoder.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                sawInputEOS = true
            }
        } else {
            // MediaMuxer rejects negative timestamps; clamp defensively.
            val inPts = maxOf(pts, 0L)
            lastWavInputPtsUs = inPts
            encoder.queueInputBuffer(inIdx, 0, n, inPts, 0)
        }
    }

    /** Drains at most one output buffer. Handles the format change, samples and EOS. */
    private fun drainOutput(): Boolean {
        var sawEos = false
        val outIdx = encoder.dequeueOutputBuffer(info, drainTimeoutUs)
        if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
            // The encoder's REAL format (csd). The muxer starts from it.
            madeProgress = true
            onSample(NO_BUFFER, FORMAT_CHANGED)
            return false
        }
        if (outIdx >= 0) {
            madeProgress = true
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                sawEos = true
            } else if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0) {
                val outBuf = encoder.getOutputBuffer(outIdx)
                if (outBuf != null) {
                    // Exact slice for the consumer — a reused codec buffer carries a stale
                    // position/limit otherwise.
                    outBuf.position(info.offset)
                    outBuf.limit(info.offset + info.size)
                    onSample(outBuf, info)
                }
            }
            encoder.releaseOutputBuffer(outIdx, false)
        }
        return sawEos
    }

    /**
     * Feeds silence for [fromUs]..[toUs] on [firstInputIdx] before the EOS. The first input
     * buffer is always consumed (EOS at once when there is nothing to pad). Silence streams in
     * a fixed 16 KB chunk, one AAC frame ([MuxPlan.AAC_INPUT_FEED_FRAMES]) per input buffer, so
     * input timestamps stay strictly increasing; a codec buffer smaller than the chunk splits
     * into buffer-sized pieces and no silence sample is lost.
     *
     * @return true when this call queued the end-of-stream marker (empty tail) — the caller's
     *   [sawInputEOS] must come from THIS, never from a re-derived condition. The best-effort
     *   exits (encoder stall, zero-capacity buffers) return FALSE: no EOS was queued yet, and
     *   the caller's next exhausted read must be allowed to queue it.
     */
    private fun queueSilenceInput(firstInputIdx: Int, fromUs: Long, toUs: Long): Boolean {
        val frames = SilenceGenerator.framesFor(fromUs, toUs, AudioSampleRate.HZ)
        if (frames <= 0L) {
            // Nothing to pad: the dequeued input buffer must still be consumed — EOS now (the
            // buffer leak stalled the audio encoder on every millisecond-aligned timeline).
            encoder.queueInputBuffer(firstInputIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            return true
        }
        if (toUs <= fromUs) return false
        // The chunk plan (per-chunk frame counts incl. the partial last chunk) is the SAME pure
        // math MuxPlan.silenceChunks computes — tested in MuxPlanTest.
        val chunks = MuxPlan.silenceChunks(fromUs, toUs, AudioSampleRate.HZ, MuxPlan.SILENCE_CHUNK_FRAMES)
        val chunk = ByteArray(MuxPlan.SILENCE_CHUNK_FRAMES * 4)
        var sampleIndex = 0L
        var pendingIdx: Int? = firstInputIdx
        var zeroCapacityFeeds = 0
        for (chunkFrames in chunks) {
            var pieceFramesRemaining = chunkFrames
            while (pieceFramesRemaining > 0L) {
                val inIdx = pendingIdx ?: run {
                    var acquired = encoder.dequeueInputBuffer(10_000)
                    var spins = 0
                    while (acquired < 0 && spins < EOS_DRAIN_LIMIT) {
                        acquired = encoder.dequeueInputBuffer(10_000)
                        spins++
                    }
                    acquired
                }
                if (inIdx < 0) return false   // encoder stalled: padding is best-effort, no EOS yet
                pendingIdx = null
                val inBuf = encoder.getInputBuffer(inIdx)!!
                inBuf.clear()
                val pieceFrames = minOf(
                    MuxPlan.AAC_INPUT_FEED_FRAMES.toLong(),
                    inBuf.remaining() / 4L,
                    pieceFramesRemaining,
                )
                if (pieceFrames <= 0L) {
                    // Zero-capacity buffer: consume it empty, but never reuse it forever.
                    encoder.queueInputBuffer(inIdx, 0, 0, 0, 0)
                    if (++zeroCapacityFeeds >= EOS_DRAIN_LIMIT) return false
                    continue
                }
                val n = (pieceFrames * 4L).toInt()
                inBuf.put(chunk, 0, n)
                val ptsUs = fromUs + ExportFrameGrid.audioPtsUs(sampleIndex, AudioSampleRate.HZ)
                encoder.queueInputBuffer(inIdx, 0, n, ptsUs, 0)
                sampleIndex += pieceFrames
                pieceFramesRemaining -= pieceFrames
                drainOutput()
            }
        }
        return false
    }

    companion object {
        /** Canonical RIFF header AudioMixdown writes. */
        const val WAV_HEADER_BYTES = 44L

        /** Bounded wait — after this many consecutive empty 10 ms dequeues the codec is stalled. */
        const val EOS_DRAIN_LIMIT = 500

        /**
         * DEFECT C's pure decision: where the silence tail starts. AFTER the last WAV-fed
         * microsecond so input timestamps stay strictly increasing (OEM muxers reject
         * duplicates) — and the special case that broke the EOS logic: a tail shorter than
         * ONE audio frame (ceil < 1 sample) is EMPTY, so the EOS is queued on the current
         * buffer.
         */
        fun silenceFromUs(mixSpanUs: Long, lastWavInputPtsUs: Long): Long =
            maxOf(mixSpanUs, lastWavInputPtsUs + 1L)

        /**
         * DEFECT C's pure decision: whether the silence tail carries any frames at all (the
         * sub-frame gap — 21 µs is under one 1024-frame AAC frame at 48 kHz). Mirrors the
         * queueSilenceInput frames<=0 branch the caller must trust for its sawInputEOS.
         */
        fun silenceTailIsEmpty(fromUs: Long, toUs: Long): Boolean =
            SilenceGenerator.framesFor(fromUs, toUs, AudioSampleRate.HZ) <= 0L

        /** Marker BufferInfo handed to [onSample] for the encoder's output format. */
        val FORMAT_CHANGED = MediaCodec.BufferInfo().apply { set(0, 0, 0, Int.MIN_VALUE) }
        private val NO_BUFFER: java.nio.ByteBuffer = java.nio.ByteBuffer.allocate(0)

        /**
         * The WAV mixdown's REAL audio span in µs — 16-bit stereo PCM at [AudioSampleRate.HZ]
         * behind the canonical 44-byte RIFF header.
         */
        fun wavSpanUs(file: File): Long {
            val dataBytes = (file.length() - WAV_HEADER_BYTES).coerceAtLeast(0L)
            return (dataBytes / 4L) * 1_000_000L / AudioSampleRate.HZ   // 2ch × 16-bit
        }


        /**
         * Opens + starts an AAC encoder, trying every candidate encoder with every
         * [AacEncoderPlan] variant until one accepts the format.
         */
        fun openEncoder(): MediaCodec {
            val deviceEncoders = runCatching {
                android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS).codecInfos
                    .filter { info ->
                        info.isEncoder && info.supportedTypes.any {
                            it.equals(MediaFormat.MIMETYPE_AUDIO_AAC, ignoreCase = true)
                        }
                    }
                    .map { it.name }
            }.getOrDefault(emptyList())
            val failures = mutableListOf<String>()
            for (name in AacEncoderPlan.candidateOrder(deviceEncoders)) {
                for (attempt in AacEncoderPlan.attempts) {
                    var codec: MediaCodec? = null
                    try {
                        val format = MediaFormat.createAudioFormat(
                            MediaFormat.MIMETYPE_AUDIO_AAC, AudioSampleRate.HZ, 2,
                        ).apply {
                            setInteger(MediaFormat.KEY_BIT_RATE, attempt.bitRate)
                            attempt.maxInputSize?.let { setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, it) }
                            if (attempt.profileLc) {
                                setInteger(
                                    MediaFormat.KEY_AAC_PROFILE,
                                    MediaCodecInfo.CodecProfileLevel.AACObjectLC,
                                )
                            }
                        }
                        codec = if (name == null) {
                            MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
                        } else {
                            MediaCodec.createByCodecName(name)
                        }
                        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                        codec.start()
                        return codec
                    } catch (e: Exception) {
                        runCatching { codec?.release() }
                        failures += "${name ?: "default"}/${attempt.label}: ${e.message ?: e.javaClass.simpleName}"
                    }
                }
            }
            Log.e(TAG, "no AAC encoder accepted any format: $failures")
            throw IllegalStateException("No AAC encoder accepted the audio format (${AacEncoderPlan.summarize(failures)})")
        }
    }
}
