package app.clipforge.media.export

import android.media.MediaCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Interleaving rules of the single-pass muxer over a recording fake (no MediaMuxer): track
 * order, video-first start, the audio lead window, strictly increasing timestamps and the
 * final flush. See documents/DESIGN_single_pass_export.md.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class InterleavedMuxWriterTest {

    private class FakeMux : MuxSink<String> {
        val added = mutableListOf<String>()
        var started = false
        val log = mutableListOf<Pair<String, Long>>()
        override fun addTrack(format: String): Int {
            added += format
            return added.size - 1
        }

        override fun start() {
            started = true
        }

        override fun writeSampleData(trackIndex: Int, byteBuf: java.nio.ByteBuffer, bufferInfo: MediaCodec.BufferInfo) {
            log += added[trackIndex] to bufferInfo.presentationTimeUs
        }
    }

    private fun writer(mux: FakeMux, leadUs: Long = 1_000_000L) =
        InterleavedMuxWriter<String>(mux, audioLeadUs = leadUs)

    private fun bytes(n: Int) = ByteArray(n)

    /** Both formats announced: the muxer has started with tracks video=0, audio=1. */
    private fun ready(w: InterleavedMuxWriter<String>): InterleavedMuxWriter<String> {
        w.onFormat(MuxTrack.AUDIO, "audio")
        w.onFormat(MuxTrack.VIDEO, "video")
        return w
    }

    @Test
    fun `waits for every expected format, adds video first, then starts`() {
        val mux = FakeMux()
        val w = writer(mux)
        w.onFormat(MuxTrack.AUDIO, "audio")
        assertFalse("audio alone must not start the muxer", w.started)
        assertTrue(w.onFormat(MuxTrack.VIDEO, "video"))
        assertEquals(listOf("video", "audio"), mux.added)
        assertTrue(mux.started)
    }

    @Test
    fun `samples offered before the start are queued and written in time order`() {
        val mux = FakeMux()
        val w = writer(mux)
        w.offer(MuxTrack.AUDIO, bytes(1), 0L, 0)
        w.offer(MuxTrack.AUDIO, bytes(1), 21_000L, 0)
        assertEquals(2, w.pendingCount)
        assertTrue("nothing is written before the muxer starts", mux.log.isEmpty())
        w.onFormat(MuxTrack.AUDIO, "audio")
        assertTrue("still waiting for the video format", mux.log.isEmpty())
        assertTrue(w.onFormat(MuxTrack.VIDEO, "video"))
        // Both samples are inside the lead window, so the start flushes them in order.
        assertEquals(listOf("audio" to 0L, "audio" to 21_000L), mux.log)
    }

    @Test
    fun `writes the smallest presentation time first`() {
        val mux = FakeMux()
        val w = ready(writer(mux))
        // 30 fps video against ~21 ms audio frames: each track in its own order.
        w.offer(MuxTrack.VIDEO, bytes(1), 0L, 0)
        w.offer(MuxTrack.AUDIO, bytes(1), 21_000L, 0)
        w.offer(MuxTrack.AUDIO, bytes(1), 42_000L, 0)
        w.offer(MuxTrack.VIDEO, bytes(1), 33_000L, 0)
        w.offer(MuxTrack.VIDEO, bytes(1), 66_000L, 0)
        w.pump()
        assertEquals(
            listOf(
                "video" to 0L, "video" to 33_000L, "audio" to 21_000L,
                "audio" to 42_000L, "video" to 66_000L,
            ).sortedBy { it.second },
            mux.log,
        )
        assertEquals(3, mux.log.count { it.first == "video" })
        assertEquals(2, mux.log.count { it.first == "audio" })
    }

    @Test
    fun `audio waits when it runs more than the lead ahead of video`() {
        val mux = FakeMux()
        val w = ready(writer(mux, leadUs = 1_000_000L))
        // Video at 0.5 s: audio up to 1.5 s is due, 1.6 s is not.
        w.offer(MuxTrack.VIDEO, bytes(1), 500_000L, 0)
        w.offer(MuxTrack.AUDIO, bytes(1), 1_500_000L, 0)
        w.offer(MuxTrack.AUDIO, bytes(1), 1_600_000L, 0)
        w.pump()
        assertEquals(
            listOf("video" to 500_000L, "audio" to 1_500_000L),
            mux.log,
        )
        assertTrue(w.audioIsAhead())
        // Video advances: the held sample becomes due.
        w.offer(MuxTrack.VIDEO, bytes(1), 700_000L, 0)
        w.pump()
        assertEquals("audio" to 1_600_000L, mux.log.last())
        assertEquals(1_600_000L, w.lastAudioPtsUs())
        assertFalse(w.audioIsAhead())
    }

    @Test
    fun `audio is not held once video has ended`() {
        val mux = FakeMux()
        val w = ready(writer(mux))
        w.offer(MuxTrack.AUDIO, bytes(1), 9_000_000L, 0)
        w.pump()
        assertTrue("9 s of audio with no video yet is held", mux.log.isEmpty())
        assertTrue(w.audioIsAhead())
        w.trackEnded(MuxTrack.VIDEO)
        assertFalse(w.audioIsAhead())
        assertEquals(listOf("audio" to 9_000_000L), mux.log)
    }

    @Test
    fun `a timestamp that does not increase is bumped by one microsecond, not dropped`() {
        val mux = FakeMux()
        val w = ready(writer(mux))
        w.offer(MuxTrack.VIDEO, bytes(1), 33_000L, 0)
        w.offer(MuxTrack.VIDEO, bytes(1), 33_000L, 0)
        w.offer(MuxTrack.VIDEO, bytes(1), 10_000L, 0)
        w.offer(MuxTrack.VIDEO, bytes(1), -5L, 0)
        w.pump()
        assertEquals(
            listOf("video" to 33_000L, "video" to 33_001L, "video" to 33_002L, "video" to 33_003L),
            mux.log,
        )
        assertEquals(mapOf(MuxTrack.VIDEO to 4L), w.written)
    }

    @Test
    fun `finish writes what is left in time order and reports leftovers`() {
        val mux = FakeMux()
        val w = ready(writer(mux))
        w.offer(MuxTrack.VIDEO, bytes(1), 2_000_000L, 0)
        w.offer(MuxTrack.AUDIO, bytes(1), 5_000_000L, 0)
        w.pump()
        assertEquals("the tail audio waits for the flush", listOf("video" to 2_000_000L), mux.log)
        w.trackEnded(MuxTrack.AUDIO)
        w.trackEnded(MuxTrack.VIDEO)
        assertTrue("the flush writes everything once both tracks ended", w.finish())
        assertEquals(0, w.pendingCount)
        assertEquals(listOf("video" to 2_000_000L, "audio" to 5_000_000L), mux.log)
    }

    @Test
    fun `an audio track that failed before its format is dropped and never added`() {
        val mux = FakeMux()
        val w = writer(mux)
        w.onFormat(MuxTrack.AUDIO, "audio")
        w.drop(MuxTrack.AUDIO)
        assertTrue("no audio sample ever existed", w.lastAudioPtsUs() == null)
        assertTrue(w.onFormat(MuxTrack.VIDEO, "video"))
        assertEquals(listOf("video"), mux.added)
        assertNull(w.lastAudioPtsUs())
        assertFalse(w.audioIsAhead())
        w.offer(MuxTrack.VIDEO, bytes(1), 0L, 0)
        w.pump()
        assertEquals(listOf("video" to 0L), mux.log)
    }

    @Test
    fun `a video-only export starts on the video format alone`() {
        val mux = FakeMux()
        val w = InterleavedMuxWriter<String>(mux, expected = listOf(MuxTrack.VIDEO))
        w.offer(MuxTrack.VIDEO, bytes(1), 0L, 0)
        assertTrue(w.onFormat(MuxTrack.VIDEO, "video"))
        assertEquals(listOf("video" to 0L), mux.log)
    }

    /**
     * DEFECT B (hasAudio == false): the export used to build the writer with the DEFAULT
     * expected = [VIDEO, AUDIO] while nothing ever called drop(AUDIO) — the muxer waited for
     * an audio format that never arrived, never started, and finish() reported every sample
     * unwritten. The single-pass wiring for an audio-less project is: expected = [VIDEO],
     * the video sink announces the format, offers samples, ends the track and finishes —
     * exactly SinglePassVideoSink's calls when its audio argument is null.
     */
    @Test
    fun `video-only sink wiring starts, writes every sample and finishes cleanly`() {
        val mux = FakeMux()
        // The wiring exportSinglePass builds for hasAudio == false.
        val w = InterleavedMuxWriter<String>(
            mux,
            expected = listOf(MuxTrack.VIDEO),
        )
        // SinglePassVideoSink.onFormat (no audio track will ever announce itself).
        assertTrue("the video format alone must start the muxer", w.onFormat(MuxTrack.VIDEO, "video"))
        assertTrue(mux.started)
        assertEquals(listOf("video"), mux.added)

        // Three frames' samples + the per-frame pump, then onVideoEnded/trackEnded(VIDEO).
        for (pts in longArrayOf(0L, 33_333L, 66_667L)) {
            w.offer(MuxTrack.VIDEO, bytes(1), pts, 0)
            w.pump()
        }
        w.trackEnded(MuxTrack.VIDEO)

        assertTrue("finish() must write everything (was the failing symptom)", w.finish())
        assertEquals(0, w.pendingCount)
        assertEquals(listOf("video" to 0L, "video" to 33_333L, "video" to 66_667L), mux.log)
        assertEquals(mapOf(MuxTrack.VIDEO to 3L), w.written)
    }
}
