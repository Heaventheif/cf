package app.clipforge.media.audio

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.AudioFormat
import android.media.MediaFormat
import android.util.Log
import app.clipforge.core.model.media.AudioSampleRate
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.abs

/**
 * Lightweight waveform: peak-per-bucket extraction from the audio track, computed in streaming
 * fashion (never the whole file in RAM) and cached on disk keyed by (uri, buckets, algorithm
 * version).
 */
class WaveformProvider(private val cacheDir: java.io.File) : app.clipforge.media.api.WaveformSource {

    private companion object {
        const val TAG = "ClipForgeWaveform"

        /** Consecutive 10 ms polls without any codec progress that count as a stalled decode. */
        const val MAX_IDLE_POLLS = 1_500
    }

    /** P3.15: disk-write counter for the bounded-cache prune gate. */
    @Volatile private var diskWriteCount = 0L

    /**
     * Peaks normalized to 0..1, one per bucket (bucket ≈ windowUs / buckets). [startUs] seeks into
     * the source first, so a clip's waveform window matches its sourceIn..sourceOut edit (spec
     * §6.5).
     *
     * P2.10: [isActive] is checked between decode steps — a cancelled caller (scrolled-away
     * clip, disposed timeline lane) ABORTS the decode early instead of burning the codec for the
     * whole file; an aborted call returns the all-zero array and nothing is cached.
     */
    override fun peaks(
        context: android.content.Context,
        uri: String,
        durationUs: Long,
        buckets: Int,
        startUs: Long,
        isActive: () -> Boolean,
    ): FloatArray {
        val cacheFile = File(cacheDir.apply { mkdirs() }, cacheKey(uri, buckets, startUs, durationUs))
        cacheFile.takeIf { it.exists() }?.let { f ->
            runCatching {
                val parts = f.readText().trim().split(',').map { it.toFloat() }
                if (parts.size == buckets) return parts.toFloatArray()
            }
        }

        // extractPeaks returns null on FAILURE (distinct from a legitimate all-zero result) — a
        // transient failure (file locked, codec busy) must not be persisted to the disk cache, or the
        // clip would show a flat waveform forever. Cancellation aborts BEFORE the codec is even
        // created.
        if (!isActive()) return FloatArray(buckets)
        val peaks = extractPeaks(context, uri, durationUs, buckets, startUs, isActive)
        if (peaks != null && isActive()) {
            // Locale.ROOT: a comma-decimal locale wrote "0,500", doubling the token count
            // so every subsequent read missed the cache (and splitting on ',' broke).
            runCatching {
                cacheFile.writeText(
                    peaks.joinToString(",") { "%.3f".format(java.util.Locale.ROOT, it) },
                )
            }
            // P3.15: bounded disk cache — every N-th write prunes the waveforms dir to the cap
            // (LRU by lastModified; the just-written file is never evicted).
            diskWriteCount++
            if (app.clipforge.media.cache.DiskCachePruner.shouldPrune(diskWriteCount)) {
                runCatching {
                    app.clipforge.media.cache.DiskCachePruner.prune(cacheDir, protectedFile = cacheFile)
                }
            }
            return peaks
        }
        return FloatArray(buckets)   // this call failed (or was cancelled); nothing is cached
    }

    private fun extractPeaks(
        context: android.content.Context,
        uri: String,
        durationUs: Long,
        buckets: Int,
        startUs: Long = 0L,
        isActive: () -> Boolean = { true },
    ): FloatArray? {
        val extractor = MediaExtractor()
        return try {
            if (!isActive()) return null
            extractor.setDataSource(context, android.net.Uri.parse(uri), null)
            val audioTrack = audioTrack(extractor) ?: return null
            extractor.selectTrack(audioTrack.first)

            val trackFormat = audioTrack.second
            val mime = trackFormat.getString(MediaFormat.KEY_MIME)!!
            if (startUs > 0L) {
                // Land before the window start (keyframe-safe), the bucket math
                // below discards the few extra decoded samples.
                extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            }
            if (mime == MediaFormat.MIMETYPE_AUDIO_RAW) {
                // True PCM source (WAV): the sample data is already PCM (16-bit or float).
                val floatPcm =
                    intOr(trackFormat, MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT) ==
                        AudioFormat.ENCODING_PCM_FLOAT
                readDirectPcmPeaks(extractor, trackFormat, durationUs, buckets, startUs, floatPcm, isActive)
            } else {
                decodeToPcmPeaks(extractor, trackFormat, mime, durationUs, buckets, startUs, isActive)
            }
        } catch (e: Exception) {
            null   // failure — never cached
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun audioTrack(extractor: MediaExtractor): Pair<Int, MediaFormat>? {
        for (i in 0 until extractor.trackCount) {
            val f = extractor.getTrackFormat(i)
            if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) return i to f
        }
        return null
    }

    /** Running peak-per-bucket state, carried across PCM chunks. */
    internal class BucketState(
        val peaks: FloatArray,
        val samplesPerBucket: Int,
    ) {
        var currentBucket = 0
        var samplesInBucket = 0
        var peakInBucket = 0f

        /**
         * Folds [size] bytes of PCM starting at [offset] into the buckets. [floatPcm] selects the
         * 4-byte float sample layout (ENCODING_PCM_FLOAT) over the 2-byte 16-bit one. Both layouts
         * are read little-endian byte by byte: PCM always is, whatever order the buffer carries.
         */
        fun consume(buffer: ByteBuffer, offset: Int, size: Int, channels: Int, floatPcm: Boolean) {
            if (currentBucket >= peaks.size) return
            val bytesPerSample = if (floatPcm) 4 else 2
            val bytesPerFrame = bytesPerSample * channels.coerceAtLeast(1)
            val frames = size / bytesPerFrame
            for (f in 0 until frames) {
                val idx = offset + f * bytesPerFrame
                if (idx + bytesPerSample - 1 >= offset + size) break
                val sample = if (floatPcm) Float.fromBits(intLe(buffer, idx)) else shortLe(buffer, idx) / 32768f
                if (abs(sample) > peakInBucket) peakInBucket = abs(sample)
                samplesInBucket++
                if (samplesInBucket >= samplesPerBucket) {
                    peaks[currentBucket] = peakInBucket.coerceIn(0f, 1f)
                    currentBucket++
                    samplesInBucket = 0
                    peakInBucket = 0f
                    if (currentBucket >= peaks.size) return
                }
            }
        }
    }

    private fun bucketState(format: MediaFormat, durationUs: Long, buckets: Int): BucketState {
        // Fallback when the format lacks the rate: the app-standard 48 kHz.
        val sampleRate = intOr(format, MediaFormat.KEY_SAMPLE_RATE, AudioSampleRate.HZ)
        val samplesPerBucket = ((durationUs / 1_000_000.0) * sampleRate / buckets)
            .toInt().coerceAtLeast(1)
        return BucketState(FloatArray(buckets), samplesPerBucket)
    }

    /** Direct PCM (WAV) path: read extractor sample data as it is (16-bit or float PCM). */
    private fun readDirectPcmPeaks(
        extractor: MediaExtractor,
        format: MediaFormat,
        durationUs: Long,
        buckets: Int,
        startUs: Long = 0L,
        floatPcm: Boolean = false,
        isActive: () -> Boolean = { true },
    ): FloatArray {
        val maxInputSize = intOr(format, MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024)
        val buffer = ByteBuffer.allocate(maxInputSize.coerceAtLeast(4096))
        val channels = intOr(format, MediaFormat.KEY_CHANNEL_COUNT, 1)
        val state = bucketState(format, durationUs, buckets)
        while (state.currentBucket < buckets) {
            // A cancelled caller stops here too, exactly like the compressed path.
            if (!isActive()) break
            if (extractor.sampleTime in 0 until startUs) {
                // Landed before the requested window (SEEK_TO_PREVIOUS_SYNC).
                extractor.advance()
                continue
            }
            val size = extractor.readSampleData(buffer, 0)
            if (size < 0) break
            state.consume(buffer, 0, size, channels, floatPcm)
            extractor.advance()
        }
        return state.peaks
    }

    /**
     * Compressed path (AAC/MP3/…): MediaCodec decode → PCM16, streamed with bounded queues; peaks
     * accumulated chunk by chunk.
     */
    private fun decodeToPcmPeaks(
        extractor: MediaExtractor,
        format: MediaFormat,
        mime: String,
        durationUs: Long,
        buckets: Int,
        startUs: Long = 0L,
        isActive: () -> Boolean = { true },
    ): FloatArray {
        val codec = MediaCodec.createDecoderByType(mime)
        try {
            codec.configure(format, null, null, 0)
            codec.start()
            val info = MediaCodec.BufferInfo()
            val state = bucketState(format, durationUs, buckets)
            var inputDone = false
            var outputDone = false
            val channelsIn = intOr(format, MediaFormat.KEY_CHANNEL_COUNT, 1)
            var floatPcm = intOr(format, MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT) ==
                AudioFormat.ENCODING_PCM_FLOAT
            // Stall guard: a decoder that neither takes input nor produces output for this many
            // polls in a row is stuck; the peaks gathered so far are returned instead of hanging.
            var idlePolls = 0

            while (!outputDone && state.currentBucket < buckets) {
                // P2.10: a cancelled caller aborts the decode loop EARLY (the codec stops/
                // releases in the finally below) instead of decoding the whole file.
                if (!isActive()) return FloatArray(buckets)
                var progressed = false
                if (!inputDone) {
                    val inIndex = codec.dequeueInputBuffer(10_000L)
                    if (inIndex >= 0) {
                        progressed = true
                        val inBuf = codec.getInputBuffer(inIndex)!!
                        val size = extractor.readSampleData(inBuf, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(
                                inIndex, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                            )
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIndex, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                when (val outIndex = codec.dequeueOutputBuffer(info, 10_000L)) {
                    in 0..Int.MAX_VALUE -> {
                        progressed = true
                        // The payload starts at info.offset, which is not always 0; and the
                        // sample layout comes from the decoder's own output format.
                        if (info.size > 0 && info.presentationTimeUs >= startUs) {
                            val outBuf = codec.getOutputBuffer(outIndex)!!
                            val channels = intOr(codec.outputFormat, MediaFormat.KEY_CHANNEL_COUNT, channelsIn)
                            val current =
                                if (floatPcm) AudioFormat.ENCODING_PCM_FLOAT else AudioFormat.ENCODING_PCM_16BIT
                            floatPcm = intOr(codec.outputFormat, MediaFormat.KEY_PCM_ENCODING, current) ==
                                AudioFormat.ENCODING_PCM_FLOAT
                            state.consume(outBuf, info.offset, info.size, channels, floatPcm)
                        }
                        codec.releaseOutputBuffer(outIndex, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                            outputDone = true
                        }
                    }
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> progressed = true   // read via codec.outputFormat
                    else -> Unit   // TRY_AGAIN_LATER / INFO_OUTPUT_BUFFERS_CHANGED
                }
                idlePolls = if (progressed) 0 else idlePolls + 1
                if (idlePolls >= MAX_IDLE_POLLS) {
                    Log.w(TAG, "Waveform decode stalled; returning the peaks decoded so far.")
                    return state.peaks
                }
            }
            return state.peaks
        } finally {
            runCatching { codec.stop() }
            runCatching { codec.release() }
        }
    }

    /** MediaFormat.getInteger with default — the two-arg overload needs API 29 (minSdk 26). */
    private fun intOr(format: MediaFormat, key: String, default: Int): Int =
        if (format.containsKey(key)) format.getInteger(key) else default

    private fun cacheKey(uri: String, buckets: Int, startUs: Long, windowUs: Long): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest("$uri|$buckets|$startUs|$windowUs|v3".toByteArray())   // v3: window length is part of the key (trim changed the window but reused stale peaks)
            .take(10)
            .joinToString("") { "%02x".format(java.util.Locale.ROOT, it) }
        return "wave-$digest.txt"
    }
}

/** The signed 16-bit little-endian value at [idx], as a signed [Int] (-32768..32767). */
private fun shortLe(buffer: ByteBuffer, idx: Int): Int {
    val lo = buffer.get(idx).toInt() and 0xFF
    val hi = buffer.get(idx + 1).toInt()
    return (hi shl 8) or lo
}

/** The signed 32-bit little-endian value at [idx]. */
private fun intLe(buffer: ByteBuffer, idx: Int): Int {
    var value = 0
    for (byte in 3 downTo 0) value = (value shl 8) or (buffer.get(idx + byte).toInt() and 0xFF)
    return value
}
