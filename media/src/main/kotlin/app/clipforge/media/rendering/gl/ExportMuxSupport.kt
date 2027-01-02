package app.clipforge.media.rendering.gl

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import app.clipforge.media.export.AacIdleStepGuard
import app.clipforge.media.export.AacTrackEncoder
import app.clipforge.media.export.MuxerSession
import java.io.File

/** Stream-copy buffer for the rename fallback. */
private const val DEFAULT_COPY_BUFFER_BYTES = 64 * 1024

/** Audio-track mux bookkeeping: the started audio track index and the last written pts. */
private class AudioMuxState {
    var track = -1
    var lastPtsUs = Long.MIN_VALUE
}

/**
 * Adds the AAC track (from the encoder's format change) and writes each encoded audio sample
 * with strictly increasing pts. A vendor encoder that stamps several output frames with the
 * same input pts would hand the muxer duplicates — bump by 1 µs instead of dropping (no
 * audio frame is lost, and the skew is far below audibility).
 */
private fun writeAudioSample(
    session: MuxerSession,
    codec: MediaCodec,
    state: AudioMuxState,
    buf: java.nio.ByteBuffer,
    info: MediaCodec.BufferInfo,
) {
    if (info === AacTrackEncoder.FORMAT_CHANGED) {
        // The encoder's REAL format (csd) — add the audio track from THIS. Only the first
        // format change starts the muxer (a second addTrack/start would throw).
        if (!session.started) {
            state.track = session.addTrack(codec.outputFormat)
            session.start()
        }
    } else if (session.started && state.track >= 0) {
        var pts = info.presentationTimeUs.coerceAtLeast(0L)
        if (pts <= state.lastPtsUs) pts = state.lastPtsUs + 1L
        info.presentationTimeUs = pts
        session.writeSampleData(state.track, buf, info)
        state.lastPtsUs = pts
    }
}

/**
 * Track 0 is NOT assumed to be video — the intermediate file is ours, but the track layout is
 * the muxer's choice; select by MIME so an audio-first layout cannot make the copy loop copy
 * audio samples into the video track.
 */
private fun videoTrackIndex(extractor: MediaExtractor): Int =
    (0 until extractor.trackCount)
        .firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
        }
        ?: throw IllegalStateException(
            "No video/ track found in the intermediate file (tracks: " +
                (0 until extractor.trackCount).joinToString {
                    extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME) ?: "null"
                } + ").",
        )

/**
 * Video passthrough: copies every video sample with its original pts. A DIRECT ByteBuffer is
 * required by some builds (MediaExtractor.readSampleData's documented contract — a heap buffer
 * returned 0 forever on RMX3910), sized from `sampleSize` BEFORE the read and BOUNDED: a
 * sample beyond the bound fails the mux BY NAME (never a 1 GB allocation, never a silently
 * truncated sample).
 */
private class VideoCopyState {
    var buf = newDirectBuffer(MuxPlan.VIDEO_COPY_INITIAL_BYTES)
    var lastPtsUs = Long.MIN_VALUE
}

/** Copies ONE video sample; returns false when the extractor reached input EOS. */
private fun copyVideoSample(
    extractor: MediaExtractor,
    session: MuxerSession,
    videoTrack: Int,
    state: VideoCopyState,
): Boolean {
    if (MuxPlan.sampleExceedsCopyBound(extractor.sampleSize)) {
        throw IllegalStateException(
            "Video sample of ${extractor.sampleSize} bytes exceeds the " +
                "${MuxPlan.VIDEO_COPY_MAX_BYTES}-byte mux buffer bound (corrupt stream?).",
        )
    }
    val wanted = MuxPlan.videoCopyBufferBytes(state.buf.capacity(), extractor.sampleSize)
    if (wanted > state.buf.capacity()) {
        state.buf = newDirectBuffer(wanted)
    }
    var n = extractor.readSampleData(state.buf, 0)
    if (n == 0) {
        // Defensive: a zero-size read on some OEM builds still means "buffer too
        // small" — grow ONCE (bounded) and retry rather than looping forever.
        val grown = MuxPlan.videoCopyBufferBytes(
            state.buf.capacity(),
            (state.buf.capacity().toLong() + 1L) * 2L,
        )
        check(grown > state.buf.capacity()) {
            "Video sample could not be read into the ${MuxPlan.VIDEO_COPY_MAX_BYTES}-byte mux buffer bound."
        }
        state.buf = newDirectBuffer(grown)
        n = extractor.readSampleData(state.buf, 0)
    }
    if (n <= 0) return false
    val vPts = maxOf(extractor.sampleTime, 0L)
    if (vPts > state.lastPtsUs) {
        // MediaMuxer.writeSampleData wants MediaCodec.BUFFER_FLAG_* constants; the
        // extractor's SAMPLE_FLAG_* values are different numbers (lint WrongConstant).
        val vFlags = if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) {
            MediaCodec.BUFFER_FLAG_SYNC_FRAME
        } else {
            0
        }
        val vInfo = MediaCodec.BufferInfo().apply { set(0, n, vPts, vFlags) }
        // writeSampleData needs position 0..offset+size — an exact slice.
        state.buf.position(0)
        state.buf.limit(n)
        session.writeSampleData(videoTrack, state.buf, vInfo)
        state.lastPtsUs = vPts
    }
    state.buf.clear()
    extractor.advance()
    return true
}

private fun copyVideoTrack(extractor: MediaExtractor, session: MuxerSession, videoTrack: Int) {
    val state = VideoCopyState()
    while (copyVideoSample(extractor, session, videoTrack, state)) {
        // Copies samples until the extractor reports input EOS.
    }
}

internal fun muxAudioVideo(videoFile: File, mixFile: File, durationUs: Long): Boolean {
    // SAFETY (root cause of the 200ms-class truncation, from the RMX3910 bug reports): the AAC
    // encoder on that device DIES at configure() (mediametrics lifetime 33-44ms, zero buffers
    // converted) — it is opened first, before a sample or a track exists.
    val outTmp = File(videoFile.parentFile, videoFile.nameWithoutExtension + "_final.mp4")
    val videoExtractor = MediaExtractor()
    var audioEncoder: MediaCodec? = null
    var audio: AacTrackEncoder? = null
    var audioEosSeen = false
    var videoCopyDone = false
    val session: MuxerSession
    try {
        audioEncoder = AacTrackEncoder.openEncoder()
        session = MuxerSession(outTmp)
    } catch (e: Exception) {
        runCatching { audioEncoder?.release() }
        runCatching { videoExtractor.release() }
        throw e
    }
    var muxerFinished = false
    var ok = false
    try {
        videoExtractor.setDataSource(videoFile.absolutePath)
        val videoTrackIndex = videoTrackIndex(videoExtractor)
        videoExtractor.selectTrack(videoTrackIndex)
        val videoTrack = session.addTrack(videoExtractor.getTrackFormat(videoTrackIndex))
        // The mixdown WAV's REAL span (frames × 48 kHz), NOT an assumed == durationUs.
        val codec = audioEncoder!!
        val audioState = AudioMuxState()
        val trackAudio = AacTrackEncoder(
            mixFile,
            AacTrackEncoder.wavSpanUs(mixFile),
            durationUs,
            codec,
        ) { buf, info -> writeAudioSample(session, codec, audioState, buf, info) }
        audio = trackAudio
        // DEFECT D: no unbounded blind loop. A TOTAL-step cap would be wrong here (the
        // whole audio track is encoded through this loop — long audio needs thousands of
        // productive steps). Instead: abort after EOS_DRAIN_LIMIT CONSECUTIVE steps with
        // no progress (no input consumed, no output drained) — a healthy encoder always
        // does one or the other within a few 10 ms waits.
        val stall = AacIdleStepGuard()
        while (!trackAudio.step(10_000L, 10_000L)) {
            stall.record(trackAudio.madeProgress)
        }
        audioEosSeen = trackAudio.eosSeen
        copyVideoTrack(videoExtractor, session, videoTrack)
        videoCopyDone = true
        // THE RENAME GATE: the replacement is accepted ONLY when every stage completed — audio
        // EOS seen, video copy done, muxer started and stopped cleanly. Stop + release runs on
        // EVERY exit (finish releases even when stop fails); the old short-circuit chain skipped
        // it whenever audio EOS was missing and leaked the MediaMuxer.
        val muxed = session.started && session.finish()
        muxerFinished = true
        ok = audioEosSeen && videoCopyDone && muxed && outTmp.exists() && outTmp.length() > 0
    } finally {
        runCatching { audio?.close() }
        runCatching { audioEncoder?.stop() }
        runCatching { audioEncoder?.release() }
        runCatching { videoExtractor.release() }
        // An exception (encoder death, an oversized sample) or a failed stop: release the muxer
        // and remove the partial <name>_final.mp4 instead of leaking it into the exports folder.
        if (!muxerFinished) {
            runCatching { session.abandon() }
            ok = false
        }
        if (!ok) outTmp.delete()
    }
    // The original is destroyed ONLY after the replacement is committed — delete-then-rename
    // loses BOTH files when renameTo fails; a copy + delete fallback covers that path.
    var replaced = false
    if (ok) {
        replaced = runCatching { outTmp.renameTo(videoFile) }.getOrDefault(false) ||
            copyThenDelete(outTmp, videoFile)
    }
    if (!replaced) {
        outTmp.delete()
    }
    return ok && replaced
}

/**
 * Copy fallback when [File.renameTo] fails (cross-device, EACCES): stream bytes, then delete.
 * M15: copy to a SIBLING temp first and commit it over [dst] — a mid-copy failure used to
 * leave the original [dst] truncated while still reporting a successful export.
 */
internal fun copyThenDelete(src: File, dst: File): Boolean {
    return try {
        val tmp = File(dst.parentFile, dst.name + ".repl.tmp")
        src.inputStream().use { input ->
            tmp.outputStream().use { output ->
                input.copyTo(output, DEFAULT_COPY_BUFFER_BYTES)
            }
        }
        if (tmp.length() <= 0L) {
            tmp.delete()
            false
        } else {
            val committed = tmp.renameTo(dst) || runCatching {
                tmp.copyTo(dst, overwrite = true)
                tmp.delete()
                true
            }.getOrDefault(false)
            if (!committed) {
                tmp.delete()
                false
            } else {
                src.delete()
                true
            }
        }
    } catch (_: Exception) {
        false
    }
}

/**
 * P1.3: a fresh DIRECT ByteBuffer of [bytes] — MediaExtractor.readSampleData's buffer
 * contract (direct memory) on builds where heap buffers return 0 forever. The size is
 * always the caller's bounded decision (MuxPlan.videoCopyBufferBytes); allocation failures
 * (OOM) propagate as the export's named audio-mux failure, never a crash mid-mux.
 */
internal fun newDirectBuffer(bytes: Int): java.nio.ByteBuffer =
    java.nio.ByteBuffer.allocateDirect(bytes)
