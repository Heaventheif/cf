package app.clipforge.media.rendering.gl

import android.media.MediaCodec
import android.media.MediaFormat
import app.clipforge.media.export.AacIdleStepGuard
import app.clipforge.media.export.AacTrackEncoder
import app.clipforge.media.export.InterleavedMuxWriter
import app.clipforge.media.export.MuxTrack
import app.clipforge.media.export.MuxerSession
import app.clipforge.media.export.TAG
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer

    /** One video encoder's samples as seen by the encode loop (two implementations below). */
    internal interface VideoSink : Closeable {
        /** Samples handed over so far. */
        val samples: Long

        /** True once the encoder announced its output format. */
        val ready: Boolean

        fun onFormat(format: MediaFormat)

        /** [byteBuf] is valid only during the call. */
        fun onSample(byteBuf: ByteBuffer, info: MediaCodec.BufferInfo)

        /** Called once per rendered frame with that frame's presentation time. */
        fun onFrameBoundary(videoPtsUs: Long) {}

        /** Releases the sink's muxer (default: nothing to release). */
        override fun close() {}

        /** Samples beyond [videoPtsUs] will not follow (video EOS). */
        fun onVideoEnded() {}

        /** Why a COMPLETED encode's output could not be finalized; null when fine. Valid after [close]. */
        val finalizeProblem: String?
            get() = null
    }

    /** Two-pass path: a muxer holding the video track alone, started at the format change. */
    internal class SoloVideoSink(private val session: MuxerSession) : VideoSink {
        override var samples = 0L
        override val ready: Boolean get() = session.started

        /** Set by onVideoEnded — ONLY a COMPLETED encode may finalize the muxer. */
        private var videoEnded = false

        override var finalizeProblem: String? = null
            private set

        override fun onFormat(format: MediaFormat) {
            if (session.started) return
            session.addTrack(format)
            session.start()
        }

        override fun onSample(byteBuf: ByteBuffer, info: MediaCodec.BufferInfo) {
            session.writeSampleData(0, byteBuf, info)
            samples++
        }

        override fun onVideoEnded() {
            videoEnded = true
        }

        override fun close() {
            // Finalize ONLY a completed encode. The old unconditional finish() ran on the
            // failure/cancellation paths too, writing a truncated moov onto a half-encoded
            // file and "successfully" producing a broken video — abandon() now releases and
            // DELETES the partial file instead.
            // A muxer that cannot stop leaves a file without its index: never report that as
            // a completed encode (the caller turns this into a failure and deletes the file).
            if (videoEnded) {
                if (!session.finish()) finalizeProblem = "The output file could not be finalized."
            } else {
                session.abandon()
            }
        }
    }

    /** Single-pass path: samples go to the interleaved writer; each frame steps the audio. */
    internal class SinglePassVideoSink(
        private val writer: InterleavedMuxWriter<MediaFormat>,
        private val audio: SinglePassAudio?,
    ) : VideoSink {
        private var formatSeen = false
        override var samples = 0L
        override val ready: Boolean get() = formatSeen

        override fun onFormat(format: MediaFormat) {
            // A duplicate INFO_OUTPUT_FORMAT_CHANGED (some encoders re-announce the format
            // mid-stream) would hit InterleavedMuxWriter.onFormat's started-check and
            // crash the export — the first announcement stands.
            if (formatSeen) return
            formatSeen = true
            writer.onFormat(MuxTrack.VIDEO, format)
        }

        override fun onSample(byteBuf: ByteBuffer, info: MediaCodec.BufferInfo) {
            val data = ByteArray(info.size)
            byteBuf.get(data)
            writer.offer(MuxTrack.VIDEO, data, info.presentationTimeUs, info.flags)
            samples++
            writer.pump()
        }

        override fun onFrameBoundary(videoPtsUs: Long) {
            audio?.pump()
            writer.pump()
        }

        override fun onVideoEnded() {
            writer.trackEnded(MuxTrack.VIDEO)
        }
    }

    /** The AAC encoder of the single-pass path; a failure keeps the video and records a reason. */
    internal class SinglePassAudio(
        private val writer: InterleavedMuxWriter<MediaFormat>,
        mixFile: File,
        durationUs: Long,
    ) : Closeable {
        private var encoder: MediaCodec? = null
        private var track: AacTrackEncoder? = null

        /** Why the audio track is missing or truncated (null = fine). */
        var failure: String? = null
            private set

        /** Set when the final drain was interrupted by cancellation. */
        var cancelled = false
            private set

        init {
            try {
                val codec = AacTrackEncoder.openEncoder()
                encoder = codec
                track = AacTrackEncoder(mixFile, AacTrackEncoder.wavSpanUs(mixFile), durationUs, codec) { buf, info ->
                    if (info === AacTrackEncoder.FORMAT_CHANGED) {
                        // The encoder's REAL format (csd) — the audio track is added from it.
                        writer.onFormat(MuxTrack.AUDIO, codec.outputFormat)
                    } else {
                        val data = ByteArray(info.size)
                        buf.get(data)
                        writer.offer(MuxTrack.AUDIO, data, info.presentationTimeUs, info.flags)
                    }
                }
            } catch (e: Exception) {
                fail(e)
            }
        }

        val failed: Boolean get() = failure != null

        /** Non-blocking: feeds and drains while audio runs at most one lead ahead of video. */
        fun pump() {
            val t = track ?: return
            if (t.eosSeen) return
            try {
                var rounds = 0
                while (rounds < PUMP_ROUNDS_PER_FRAME) {
                    if (t.step(0L, 0L) || writer.audioIsAhead()) break
                    rounds++
                }
                if (t.eosSeen) ended()
                writer.pump()
            } catch (e: Exception) {
                fail(e)
            }
        }

        /** Blocking drain to the encoder's EOS. Returns the failure reason, or null. */
        fun finish(isCancelled: () -> Boolean): String? {
            // pump() may have failed with the codec in an error state while `track` is
            // still non-null: spinning t.step() on the dead codec (up to the stall limit)
            // and invoking ended() a SECOND time (double trackEnded/drop on the writer)
            // helps nobody — the recorded reason is the answer.
            if (failure != null) return failure
            val t = track ?: return failure
            try {
                // Same idle-based stall rule as the two-pass mux loop (DEFECT D): abort after
                // EOS_DRAIN_LIMIT CONSECUTIVE no-progress steps — never a total-step cap, a
                // long audio track legitimately needs thousands of productive steps.
                val stall = AacIdleStepGuard()
                while (!t.step(10_000L, 10_000L)) {
                    if (isCancelled()) {
                        cancelled = true
                        return null
                    }
                    stall.record(t.madeProgress)
                }
                ended()
            } catch (e: Exception) {
                fail(e)
            }
            return failure
        }

        override fun close() {
            track?.close()
            val codec = encoder
            encoder = null
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
        }

        private fun ended() {
            if (writer.started) writer.trackEnded(MuxTrack.AUDIO) else writer.drop(MuxTrack.AUDIO)
        }

        private fun fail(e: Exception) {
            if (failure == null) {
                failure = "the audio track could not be encoded (${e.message ?: e.javaClass.simpleName})"
                android.util.Log.e(TAG, "single-pass audio failed: ${e.message}", e)
            }
            ended()
        }

        private companion object {
            /** AAC input/output rounds per video frame (about 21 ms of audio each). */
            const val PUMP_ROUNDS_PER_FRAME = 8
        }
    }
