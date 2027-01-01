package app.clipforge.media.export

import android.media.MediaCodec
import java.util.EnumMap

internal enum class MuxTrack { VIDEO, AUDIO }

/**
 * Feeds one container writer from two encoders, interleaved by presentation time. Pure Kotlin
 * over a [MuxSink], so the ordering rules are unit-tested without a MediaMuxer.
 *
 * Tracks are added together, video first, as soon as every expected format is known; the muxer
 * is started right after. Samples offered before that wait in per-track queues. Video is the
 * clock: audio is written only while it runs no more than [audioLeadUs] ahead of the newest
 * video sample. Presentation times must strictly increase per track; a sample that does not
 * increase the track's last time is bumped by one microsecond instead of dropped.
 */
internal class InterleavedMuxWriter<T : Any>(
    private val muxer: MuxSink<T>,
    expected: Collection<MuxTrack> = listOf(MuxTrack.VIDEO, MuxTrack.AUDIO),
    private val audioLeadUs: Long = DEFAULT_AUDIO_LEAD_US,
) {
    private class Pending(val data: ByteArray, val ptsUs: Long, val flags: Int)

    private val expected = expected.toCollection(LinkedHashSet())
    private val formats = HashMap<MuxTrack, T>()
    private val trackIndex = EnumMap<MuxTrack, Int>(MuxTrack::class.java)
    private val pending = EnumMap<MuxTrack, ArrayDeque<Pending>>(MuxTrack::class.java)
    private val lastPtsUs = HashMap<MuxTrack, Long>()
    private val ended = HashSet<MuxTrack>()
    private val writtenCounts = EnumMap<MuxTrack, Long>(MuxTrack::class.java)

    /** Largest video presentation time offered so far. */
    var videoClockUs: Long = 0L
        private set

    var started: Boolean = false
        private set

    val written: Map<MuxTrack, Long> get() = writtenCounts.toMap()
    val pendingCount: Int get() = pending.values.sumOf { it.size }

    /**
     * Announces an encoder's output format. Returns true once the muxer has been started by
     * this call (or an earlier one).
     */
    fun onFormat(track: MuxTrack, format: T): Boolean {
        check(!started) { "Format announced after the muxer started: $track" }
        formats[track] = format
        tryStart()
        return started
    }

    /**
     * Removes a track that failed before its format was known. Its queued samples are dropped
     * and it is never added; the muxer starts without it once the rest is ready.
     */
    fun drop(track: MuxTrack) {
        check(!started) { "Cannot drop a track after the muxer started: $track" }
        expected -= track
        formats.remove(track)
        ended += track
        pending.remove(track)
        tryStart()
    }

    /** Queues one encoded sample. [data] is copied; the caller keeps its buffer. */
    fun offer(track: MuxTrack, data: ByteArray, ptsUs: Long, flags: Int) {
        var pts = ptsUs.coerceAtLeast(0L)
        val last = lastPtsUs[track]
        if (last != null && pts <= last) pts = last + 1L
        lastPtsUs[track] = pts
        pending.getOrPut(track) { ArrayDeque() } += Pending(data, pts, flags)
        if (track == MuxTrack.VIDEO) videoClockUs = maxOf(videoClockUs, pts)
    }

    /** Presentation time of the newest audio sample offered (null when there is none). */
    fun lastAudioPtsUs(): Long? = lastPtsUs[MuxTrack.AUDIO]

    /** True when audio has run [audioLeadUs] ahead of video and its encoder should pause. */
    fun audioIsAhead(): Boolean {
        val videoEnded = MuxTrack.VIDEO in ended
        val audio = lastPtsUs[MuxTrack.AUDIO] ?: return false
        return !videoEnded && audio > videoClockUs + audioLeadUs
    }

    /** Writes every queued sample that is due; see the class doc for the rule. */
    fun pump() {
        if (!started) return
        while (true) {
            val due = MuxTrack.entries.mapNotNull { track ->
                pending[track]?.firstOrNull()?.takeIf { head ->
                    track == MuxTrack.VIDEO || MuxTrack.VIDEO in ended || head.ptsUs <= videoClockUs + audioLeadUs
                }?.let { track to it }
            }
            // Ties go to video: it is the clock.
            val (track, sample) = due.minByOrNull { (track, head) -> if (track == MuxTrack.VIDEO) head.ptsUs else head.ptsUs + 1L }
                ?: return
            write(track, sample)
        }
    }

    fun trackEnded(track: MuxTrack) {
        ended += track
        pump()
    }

    /** Final flush in presentation-time order. False when samples are left unwritten. */
    fun finish(): Boolean {
        pump()
        return pendingCount == 0
    }

    private fun tryStart() {
        if (started || expected.any { it !in formats }) return
        for (track in MuxTrack.entries) {
            if (track !in expected) continue
            val format = formats[track] ?: continue
            trackIndex[track] = muxer.addTrack(format)
        }
        muxer.start()
        started = true
        pump()
    }

    private fun write(track: MuxTrack, sample: Pending) {
        val info = MediaCodec.BufferInfo()
        info.set(0, sample.data.size, sample.ptsUs, sample.flags)
        muxer.writeSampleData(trackIndex.getValue(track), java.nio.ByteBuffer.wrap(sample.data), info)
        pending.getValue(track).removeFirst()
        writtenCounts[track] = (writtenCounts[track] ?: 0L) + 1L
    }

    companion object {
        /** Audio may run this far ahead of the newest video sample. */
        const val DEFAULT_AUDIO_LEAD_US = 1_000_000L
    }
}
