package app.clipforge.media.rendering.gl

import app.clipforge.core.model.media.AudioSampleRate
import app.clipforge.media.export.SilenceGenerator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P1.3 regression tests: the audio-mux stage's pure planning math.
 *
 * The OLD code (a) leaked the codec input buffer whenever the silence tail was empty
 * (the millisecond-aligned normal case — `frames <= 0L` returned without consuming the
 * already-dequeued `firstInputIdx`), and (b) allocated the WHOLE silence tail as one
 * `ByteArray` (10 min ≈ 115 MB; multi-hour tails overflow Int frames). The chunk plan here
 * is the same math [CompositionExportService.queueSilenceInput] streams by — bounded chunks,
 * Long frame counts, an explicit empty-tail case (no chunks → EOS is queued immediately on
 * the first buffer by the caller's contract).
 */
class MuxPlanTest {

    // ───────────────────── Silence chunk plan ─────────────────────

    @Test
    fun `empty tail produces no chunks - EOS goes straight onto the first buffer`() {
        // mixSpan >= duration: the normal millisecond-aligned case. framesFor is 0 → no
        // chunks; queueSilenceInput must then consume firstInputIdx with the EOS flag
        // (the buffer-leak regression).
        assertTrue(MuxPlan.silenceChunks(5_000_000L, 5_000_000L).isEmpty())
        assertTrue(MuxPlan.silenceChunks(6_000_000L, 5_000_000L).isEmpty())
        assertEquals(0L, SilenceGenerator.framesFor(5_000_000L, 5_000_000L, AudioSampleRate.HZ))
    }

    @Test
    fun `a sub-chunk tail is one small chunk - never a whole-tail allocation`() {
        // 100 ms @ 48 kHz = 4800 frames: just over one 4096-frame chunk → [4096, 704].
        assertEquals(listOf(4096L, 704L), MuxPlan.silenceChunks(0L, 100_000L))
    }

    @Test
    fun `every chunk is bounded by the chunk size and the chunks sum to the tail`() {
        // A 10-minute tail: 600s × 48k = 28,800,000 frames. Every chunk ≤ 4096 frames
        // (16 KB) — the entire tail is streamed, never allocated at once (~115 MB the old way).
        val tailUs = 600L * 1_000_000
        val chunks = MuxPlan.silenceChunks(0L, tailUs)
        val totalFrames = SilenceGenerator.framesFor(0L, tailUs, AudioSampleRate.HZ)
        assertEquals(totalFrames, chunks.sum())
        assertTrue(chunks.all { it <= MuxPlan.SILENCE_CHUNK_FRAMES })
        assertEquals(28_800_000L / 4096 + 1, chunks.size.toLong())
    }

    @Test
    fun `multi-hour tails stay in Long math - no Int overflow`() {
        // 13 hours of padding: 2,246,400,000 frames — PAST Int.MAX_VALUE (2,147,483,647),
        // where the old `pcm(frames.toInt())` wrapped negative. The plan still sums exactly,
        // in bounded chunks, with the total held in Long the whole way.
        val tailUs = 13L * 3600 * 1_000_000
        val frames = SilenceGenerator.framesFor(0L, tailUs, AudioSampleRate.HZ)
        assertTrue(frames > Int.MAX_VALUE)
        assertEquals(frames, MuxPlan.silenceChunks(0L, tailUs).sum())
        // And the runtime never converts the TOTAL to Int anywhere — only per-chunk bytes
        // (max 16 KB) are Int.
        assertTrue(MuxPlan.silenceChunks(0L, tailUs).all { it <= MuxPlan.SILENCE_CHUNK_FRAMES })
    }

    @Test
    fun `the plan honors the fromUs offset`() {
        // Padding from 3s to 5s = 2s of frames (96,000): same total, first pts at 3s
        // (the caller adds fromUs — the pure plan only sizes the chunks).
        val chunks = MuxPlan.silenceChunks(3_000_000L, 5_000_000L)
        assertEquals(SilenceGenerator.framesFor(3_000_000L, 5_000_000L, AudioSampleRate.HZ), chunks.sum())
    }

    // ───────────────────── Video copy buffer growth ─────────────────────

    @Test
    fun `initial capacity covers ordinary samples`() {
        // 1 MB sample inside the 2 MB default: no growth.
        assertEquals(
            MuxPlan.VIDEO_COPY_INITIAL_BYTES,
            MuxPlan.videoCopyBufferBytes(MuxPlan.VIDEO_COPY_INITIAL_BYTES, 1_048_576L),
        )
    }

    @Test
    fun `a larger-than-2MB keyframe grows the buffer to the EXACT sample size`() {
        // THE regression: a 4K "Maximum"-quality keyframe of 2.5 MB. The old fixed 2 MB
        // buffer truncated (some builds) or crashed readSampleData (others); the fix sizes
        // the buffer from sampleSize BEFORE the read.
        assertEquals(
            2_621_440,
            MuxPlan.videoCopyBufferBytes(2 * 1024 * 1024, 2_621_440L),
        )
    }

    @Test
    fun `the buffer never shrinks`() {
        assertEquals(
            4_000_000,
            MuxPlan.videoCopyBufferBytes(4_000_000, 65536L),
        )
    }

    @Test
    fun `non-positive sample sizes keep the current capacity`() {
        assertEquals(
            MuxPlan.VIDEO_COPY_INITIAL_BYTES,
            MuxPlan.videoCopyBufferBytes(MuxPlan.VIDEO_COPY_INITIAL_BYTES, 0L),
        )
        assertEquals(
            4_000_000,
            MuxPlan.videoCopyBufferBytes(4_000_000, -1L),
        )
    }

    @Test
    fun `buffer growth is BOUNDED - a corrupt 1 GB sample never allocates 1 GB`() {
        // P1.3/OOM: the old ceiling was 1 shl 30 (1 GB) — a single corrupt sampleSize then
        // allocated a quarter of the heap. The clamp is 16 MB and the caller REFUSES the
        // sample outright (sampleExceedsCopyBound) instead of truncating or growing.
        assertTrue(MuxPlan.VIDEO_COPY_MAX_BYTES <= 16 * 1024 * 1024)
        assertEquals(
            MuxPlan.VIDEO_COPY_MAX_BYTES,
            MuxPlan.videoCopyBufferBytes(0, 1L shl 30),
        )
        assertTrue(MuxPlan.sampleExceedsCopyBound((MuxPlan.VIDEO_COPY_MAX_BYTES + 1).toLong()))
        assertFalse(MuxPlan.sampleExceedsCopyBound(MuxPlan.VIDEO_COPY_MAX_BYTES.toLong()))
        // Non-positive sizes are EOS/no-sample in the caller's loop — not a violation:
        assertFalse(MuxPlan.sampleExceedsCopyBound(0L))
        assertFalse(MuxPlan.sampleExceedsCopyBound(-1L))
    }

    // ───────────────────── P1.3 silence-buffer safety: chunk splits ─────────────────────

    @Test
    fun `a silence chunk larger than the codec buffer SPLITS - never truncates`() {
        // 4096-frame chunk through a 1024-frame (4 KB) input buffer: 4 exact pieces.
        // The OLD code fed minOf(remaining, chunkBytes) — the last 3072 frames of every
        // chunk were silently DROPPED and the audio tail came out 4× too short.
        assertEquals(
            listOf(1024L, 1024L, 1024L, 1024L),
            MuxPlan.silenceChunkSplits(chunkFrames = 4096L, bufferFrames = 1024),
        )
    }

    @Test
    fun `a chunk smaller than the buffer stays one piece`() {
        assertEquals(
            listOf(704L),
            MuxPlan.silenceChunkSplits(chunkFrames = 704L, bufferFrames = 4096),
        )
    }

    @Test
    fun `a partial final split carries the remainder - pieces sum to the chunk`() {
        // 4096+1024 frames through 4096-frame buffers: [4096, 1024] — the remainder is a
        // REAL feed, not a dropped tail.
        val pieces = MuxPlan.silenceChunkSplits(chunkFrames = 5120L, bufferFrames = 4096)
        assertEquals(listOf(4096L, 1024L), pieces)
        assertEquals(5120L, pieces.sum())
    }

    @Test
    fun `degenerate buffers yield no feeds`() {
        // Zero/negative capacity: nothing can be written, the caller consumes the buffer with
        // an empty payload and moves on — no infinite loop, no samples lost elsewhere.
        assertTrue(MuxPlan.silenceChunkSplits(chunkFrames = 4096L, bufferFrames = 0).isEmpty())
        assertTrue(MuxPlan.silenceChunkSplits(chunkFrames = 4096L, bufferFrames = -1).isEmpty())
        assertTrue(MuxPlan.silenceChunkSplits(chunkFrames = 0L, bufferFrames = 4096).isEmpty())
        // (A buffer with <4 bytes of capacity reaches the caller as bufferFrames = 0 —
        // remaining()/4 — so the zero-capacity branch above is the one it takes.)
    }

    @Test
    fun `tiny buffers split the WHOLE tail exactly`() {
        // A 100 ms tail (4800 frames) through 1-frame buffers would be 4800 pieces — the
        // exact sum still holds for any capacity (property-style check at a sane size).
        val frames = SilenceGenerator.framesFor(0L, 100_000L, AudioSampleRate.HZ)
        val pieces = MuxPlan.silenceChunkSplits(chunkFrames = frames, bufferFrames = 64)
        assertEquals(frames, pieces.sum())
        assertTrue(pieces.all { it <= 64L })
    }

    // ───────────────────── P2.9: OES conversion scratch sizing ─────────────────────

    @Test
    fun `scratch follows the quad's PIXEL aspect - square rect on 16x9 canvas is 1920x1080`() {
        // THE regression: a 16:9 clip at a square-ish rect (0.9×0.9) used to allocate a
        // 1920×1920 scratch (4/9 of the pixels wasted). The quad's pixel aspect is
        // (0.9·1920)/(0.9·1080) = 16/9 — the scratch is 1920×1080.
        val (w, h) = MuxPlan.oesScratchSize(0.9f, 0.9f, 1920, 1080)
        assertEquals(1920, w)
        assertEquals(1080, h)
    }

    @Test
    fun `a full-canvas rect maps to the full canvas size`() {
        val (w, h) = MuxPlan.oesScratchSize(1f, 1f, 1920, 1080)
        assertEquals(1920, w)
        assertEquals(1080, h)
    }

    @Test
    fun `a portrait-shaped rect keeps the pixel aspect with the long side on Y`() {
        // rect 0.5×1.0 (tall): aspect = (0.5·1920)/(1.0·1080) = 0.888 < 1 → the long side is
        // Y at maxOf(1920,1080)=1920 (full source resolution; an offscreen FBO may exceed the
        // canvas height), X follows the aspect: 1920·0.888 = 1706.
        val (w, h) = MuxPlan.oesScratchSize(0.5f, 1.0f, 1920, 1080)
        assertEquals(1920, h)
        assertEquals(1706, w)
    }

    @Test
    fun `degenerate rects and canvases stay bounded`() {
        // Zero rect: both px sizes clamp to 1e-6 → aspect ~1 → the long side pair (1,1) is
        // unreachable; the aspect<1 branch gives (1, 1920)? NO — aspect is ~1.0 but slightly
        // under/over depending on float noise; the helper coerces the short side to ≥1 either
        // way, so the invariant to pin is: both dims ≥ 1 and the pair is never (0, 0).
        val (w, h) = MuxPlan.oesScratchSize(0f, 0f, 1920, 1080)
        assertTrue(w >= 1 && h >= 1)
        assertEquals(1 to 1, MuxPlan.oesScratchSize(0.5f, 0.5f, 0, 0))
    }
}
