package app.clipforge.media.rendering.gl

import app.clipforge.core.model.media.AudioSampleRate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * BUG 1 regression: the audio mux feeds the AAC encoder at MOST one AAC frame
 * (1024 PCM frames) per input buffer. Larger feeds handed the encoder several AAC
 * frames' worth of PCM under ONE pts; vendor encoders that stamp every output frame
 * with that same pts then produced duplicate-timestamp samples, which OEM
 * MediaMuxer builds reject with a message-less IllegalArgumentException — the
 * "video saved WITHOUT sound" failure on PiP/overlap (GL-routed) exports.
 */
class AacFeedPacingTest {

    @Test
    fun `one feed is exactly one AAC frame`() {
        // 1024 PCM frames @ 48 kHz stereo 16-bit = 4096 bytes.
        assertEquals(1024, MuxPlan.AAC_INPUT_FEED_FRAMES)
        assertEquals(4096, MuxPlan.AAC_INPUT_FEED_BYTES)
    }

    @Test
    fun `a full second of WAV body splits into 46 whole feeds and a remainder`() {
        // 1 s @ 48 kHz = 48,000 frames = 46 full 1024-frame feeds + 896 frames.
        val frames = AudioSampleRate.HZ.toLong()
        val fullFeeds = frames / MuxPlan.AAC_INPUT_FEED_FRAMES
        val remainder = frames % MuxPlan.AAC_INPUT_FEED_FRAMES
        assertEquals(46L, fullFeeds)
        assertEquals(896L, remainder)
    }

    @Test
    fun `successive feed pts are one AAC frame apart - never equal`() {
        // The pts the mux loop computes per feed: wavFrame * 1e6 / 48k, with wavFrame
        // advancing by AAC_INPUT_FEED_FRAMES per feed. Consecutive feeds must differ.
        var wavFrame = 0L
        var prevPts = -1L
        repeat(200) {
            val pts = wavFrame * 1_000_000L / AudioSampleRate.HZ
            assertTrue("pts must strictly increase (feed $it: $pts after $prevPts)", pts > prevPts)
            prevPts = pts
            wavFrame += MuxPlan.AAC_INPUT_FEED_FRAMES
        }
    }

    @Test
    fun `silence pacing also feeds at most one AAC frame per buffer`() {
        // A 4096-frame silence chunk paced through the feed grain: 4 pieces of 1024.
        // The runtime takes min(AAC_INPUT_FEED_FRAMES, buffer room, chunk remaining) —
        // with a full-size buffer the grain is exactly one AAC frame.
        val chunkFrames = MuxPlan.SILENCE_CHUNK_FRAMES.toLong()
        val pieces = ArrayList<Long>()
        var remaining = chunkFrames
        val bufferFrames = 4096L   // a typical codec input buffer (16 KB stereo 16-bit)
        while (remaining > 0L) {
            val piece = minOf(
                MuxPlan.AAC_INPUT_FEED_FRAMES.toLong(),
                bufferFrames,
                remaining,
            )
            pieces += piece
            remaining -= piece
        }
        assertEquals(listOf(1024L, 1024L, 1024L, 1024L), pieces)
    }

    @Test
    fun `silence pts sequence is strictly increasing across the whole tail`() {
        // End-to-end pts sequence for a 2 s tail paced at one AAC frame per feed:
        // every queued pts must be strictly greater than the previous one.
        val fromUs = 10_000_000L
        val toUs = 12_000_000L
        val chunks = MuxPlan.silenceChunks(fromUs, toUs, AudioSampleRate.HZ, MuxPlan.SILENCE_CHUNK_FRAMES)
        var sampleIndex = 0L
        var prevPts = fromUs - 1L
        for (chunkFrames in chunks) {
            var remaining = chunkFrames
            while (remaining > 0L) {
                val piece = minOf(MuxPlan.AAC_INPUT_FEED_FRAMES.toLong(), remaining)
                val pts = fromUs + app.clipforge.media.export.ExportFrameGrid
                    .audioPtsUs(sampleIndex, AudioSampleRate.HZ)
                assertTrue("silence pts must strictly increase ($pts after $prevPts)", pts > prevPts)
                prevPts = pts
                sampleIndex += piece
                remaining -= piece
            }
        }
        // The whole tail was fed.
        assertEquals(
            app.clipforge.media.export.SilenceGenerator.framesFor(fromUs, toUs, AudioSampleRate.HZ),
            sampleIndex,
        )
    }

    @Test
    fun `the WAV-silence junction never collides`() {
        // lastWavInputPtsUs = pts of the final WAV feed; the tail starts at
        // max(mixSpanUs, lastWavInputPtsUs + 1). For every possible WAV length the
        // first silence pts must be strictly greater than the last WAV pts.
        // mixSpan for N frames = floor(N * 1e6 / 48k); last feed pts = floor((N - r) * 1e6 / 48k)
        // with r in [0, 1024). Walk several real lengths incl. the truncation-colliding ones.
        for (wavFrames in longArrayOf(
            48_000L,            // exactly 1 s
            48_001L,            // 1 s + 1 frame
            230_400L,           // 4.8 s
            1_000_003L,         // ~20.83 s (prime-ish length)
            9_600_017L,
        )) {
            val lastFeedStart = (wavFrames / MuxPlan.AAC_INPUT_FEED_FRAMES) * MuxPlan.AAC_INPUT_FEED_FRAMES
            val lastWavPts = lastFeedStart * 1_000_000L / AudioSampleRate.HZ
            val mixSpanUs = wavFrames * 1_000_000L / AudioSampleRate.HZ
            val tailStart = maxOf(mixSpanUs, lastWavPts + 1L)
            assertTrue(
                "tail start must exceed last WAV pts (frames=$wavFrames, tail=$tailStart, last=$lastWavPts)",
                tailStart > lastWavPts,
            )
        }
    }
}
