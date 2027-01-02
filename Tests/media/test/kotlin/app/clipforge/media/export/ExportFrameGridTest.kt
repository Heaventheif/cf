package app.clipforge.media.export

import app.clipforge.core.model.media.AudioSampleRate
import app.clipforge.core.model.timeline.Fps
import app.clipforge.core.model.timeline.FrameTimeMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import app.clipforge.core.model.export.EncoderConfigPolicy

/**
 * Plan R2/2.3 — ExportFrameGrid contract tests (renamed from MasterClockTest; the grid math
 * now lives in FrameTimeMath and is merely FACADED here): the deterministic CFR grid,
 * monotonic rational PTS, exact sample math and the EOS gate — pure JVM, no codecs.
 */
class ExportFrameGridTest {

    // frame grid

    @Test
    fun `frame duration is the ceil integer estimate`() {
        assertEquals(33_334L, ExportFrameGrid.frameDurationUs(30))
        assertEquals(40_000L, ExportFrameGrid.frameDurationUs(25))
        assertEquals(41_667L, ExportFrameGrid.frameDurationUs(24))
        assertEquals(8_334L, ExportFrameGrid.frameDurationUs(120))
        assertEquals(1_000_000L, ExportFrameGrid.frameDurationUs(1))
    }

    @Test
    fun `total frames cover a 5000ms timeline exactly at 30fps`() {
        // 5_000_000µs * 30 / 1e6 = 150 exactly.
        assertEquals(150L, ExportFrameGrid.totalFrames(5_000_000L, 30))
        // Last frame instant < duration (half-open grid).
        val last = ExportFrameGrid.frameTimeUs(149L, 30, 5_000_000L)
        assertTrue(last in 0 until 5_000_000L)
        // A frame AT the duration is NOT part of the grid.
        assertEquals(5_000_000L, ExportFrameGrid.frameTimeUs(150L, 30, 5_000_000L))
    }

    @Test
    fun `non-integer frame counts round UP so the grid covers the duration`() {
        // 4_999_000µs at 30fps = 149.97 frames → 150 frames (ceil), never 149
        // (which would leave the last 1ms unrendered).
        assertEquals(150L, ExportFrameGrid.totalFrames(4_999_000L, 30))
        // 5_001_000µs at 30fps = 150.03 → 151 frames.
        assertEquals(151L, ExportFrameGrid.totalFrames(5_001_000L, 30))
    }

    @Test
    fun `degenerate durations yield one frame not zero`() {
        assertEquals(1L, ExportFrameGrid.totalFrames(0L, 30))
        assertEquals(1L, ExportFrameGrid.totalFrames(-5L, 30))
    }

    // Rational (NTSC) grid

    @Test
    fun `2997 over 3 hours has NO drift - every frame at its exact rational instant`() {
        val fps = Fps.NTSC_29_97
        val threeHoursUs = 3L * 3_600 * 1_000_000
        val total = ExportFrameGrid.totalFrames(threeHoursUs, fps)
        // 3h * 30000/1001 = 323,676.32… → ceil.
        assertEquals(323_677L, total)
        for (n in listOf(1L, 2L, 3L, 7L, 100L, 9_999L, 100_000L, total - 1L)) {
            // The plan formula: frame N timestamp == round(N * 1001 * 1e6 / 30000).
            val expected = (n * 1001L * 1_000_000L + 15_000L) / 30_000L
            assertEquals("frame $n", expected, ExportFrameGrid.videoPtsUs(n, fps))
            // …and the SAMPLING instant is the same rational grid instant.
            assertEquals("frame $n sample", expected, ExportFrameGrid.frameTimeUs(n, fps, threeHoursUs))
        }
        // The last frame is strictly inside the timeline.
        assertTrue(ExportFrameGrid.frameTimeUs(total - 1L, fps, threeHoursUs) < threeHoursUs)
    }

    @Test
    fun `rational PTS stays strictly monotonic at NTSC rates`() {
        val fps = Fps.NTSC_29_97
        var prev = -1L
        for (n in 0L until 5_000L) {
            val pts = ExportFrameGrid.videoPtsUs(n, fps)
            assertTrue(pts > prev)
            prev = pts
        }
        // And the per-frame deviation from the exact period never exceeds 0.5µs.
        // (max |pts(n) - n*1001*1e6/30000| < 0.5 — checked on a sample below.)
        for (n in listOf(1L, 41L, 617L, 4_049L)) {
            val exactNum = n * 1001L * 1_000_000L
            val pts = ExportFrameGrid.videoPtsUs(n, fps)
            // |pts - exact| <= 0.5 → |2*pts*30000 - exact*2| <= 30000
            val diff2 = Math.abs(2L * pts * 30_000L - 2L * exactNum)
            assertTrue("frame $n deviation", diff2 <= 30_000L)
        }
    }

    @Test
    fun `integer rates 24 30 60 are unchanged`() {
        assertEquals(Fps.of(24), Fps.fromProbed(24.0))
        assertEquals(Fps.of(30), Fps.fromProbed(30.0))
        assertEquals(Fps.of(60), Fps.fromProbed(60.0))
        // Grid math for integer rates matches the classic exact values.
        assertEquals(108_000L, ExportFrameGrid.totalFrames(3_600_000_000L, 30))
        assertEquals(86_400L, ExportFrameGrid.totalFrames(3_600_000_000L, 24))
        assertEquals(216_000L, ExportFrameGrid.totalFrames(3_600_000_000L, 60))
        assertEquals(0L, ExportFrameGrid.videoPtsUs(0L, 60))
        assertEquals(1_000_000L, ExportFrameGrid.videoPtsUs(60L, 60))
    }

    // monotonic PTS

    @Test
    fun `video PTS is strictly monotonic and never resets`() {
        var prev = -1L
        for (n in 0L until 150L) {
            val pts = ExportFrameGrid.videoPtsUs(n, 30)
            assertTrue(pts > prev)
            prev = pts
        }
        // 152nd frame of the 200ms-defect case: the PTS grid is unaffected
        // by clip boundaries — frame n ALWAYS maps to round(n / fps seconds).
        assertEquals(5_066_667L, ExportFrameGrid.videoPtsUs(152L, 30))
    }

    // audio grid

    @Test
    fun `audio PTS is strictly monotonic and sample-exact`() {
        val rate = AudioSampleRate.HZ
        assertEquals(0L, ExportFrameGrid.audioPtsUs(0L, rate))
        // 480 samples of the 48 kHz grid = 10ms exactly.
        assertEquals(10_000L, ExportFrameGrid.audioPtsUs(480L, rate))
        var prev = -1L
        for (s in 0L until 5_000L) {
            val pts = ExportFrameGrid.audioPtsUs(s, rate)
            assertTrue(pts > prev)
            prev = pts
        }
    }

    @Test
    fun `audio samples exactly cover a millisecond-aligned timeline`() {
        // 5000ms at the one app rate (48kHz) = 240_000 samples exactly.
        assertEquals(240_000L, ExportFrameGrid.audioSamplesFor(5_000_000L, AudioSampleRate.HZ))
        // The math stays rate-generic — a 44.1 kHz grid still computes exact counts.
        assertEquals(220_500L, ExportFrameGrid.audioSamplesFor(5_000_000L, 44_100))
        // Non-aligned durations round UP (never under-fill → never short).
        assertEquals(24_005L, ExportFrameGrid.audioSamplesFor(500_100L, AudioSampleRate.HZ))
        assertEquals(22_055L, ExportFrameGrid.audioSamplesFor(500_100L, 44_100))
    }

    @Test
    fun `audio sample grid sums match the frame grid over the timeline`() {
        // samples-per-frame grid — the audio grid and the video grid agree on the timeline duration
        // they both cover.
        val durationUs = 5_000_000L
        val samples = ExportFrameGrid.audioSamplesFor(durationUs, 48_000)
        // Last sample's PTS lands inside the timeline (audio never runs past
        // the muxer's duration, never under-fills either).
        val lastPts = ExportFrameGrid.audioPtsUs(samples - 1L, 48_000)
        assertTrue(lastPts < durationUs)
        val nextPts = ExportFrameGrid.audioPtsUs(samples, 48_000)
        assertTrue(nextPts >= durationUs)
    }

    // EOS gate

    @Test
    fun `EOS requires BOTH the timeline end AND a drained encoder`() {
        assertFalse(ExportFrameGrid.maySignalEos(4_900_000L, 5_000_000L, encoderDrained = true))
        assertFalse(ExportFrameGrid.maySignalEos(5_000_000L, 5_000_000L, encoderDrained = false))
        assertTrue(ExportFrameGrid.maySignalEos(5_000_000L, 5_000_000L, encoderDrained = true))
        assertTrue(ExportFrameGrid.maySignalEos(5_100_000L, 5_000_000L, encoderDrained = true))
    }

    // engine facade

    @Test
    fun `facade delegates to FrameTimeMath - same values from both entry points`() {
        val fps = Fps.NTSC_29_97
        assertEquals(
            FrameTimeMath.videoPtsUs(1234L, fps.num, fps.den),
            ExportFrameGrid.videoPtsUs(1234L, fps),
        )
        assertEquals(
            FrameTimeMath.totalFrames(7_500_000L, fps.num, fps.den),
            ExportFrameGrid.totalFrames(7_500_000L, fps),
        )
        assertEquals(
            FrameTimeMath.frameTimestampUs(999L, fps.num, fps.den),
            ExportFrameGrid.frameTimeUs(999L, fps, Long.MAX_VALUE / 2),
        )
    }
}

/**
 * ExportTelemetry: rendered-vs-expected accounting + the early-terminated track naming (the
 * diagnostics requirement).
 */
class ExportTelemetryTest {

    private fun tel() = ExportTelemetry(
        targetFps = 30,
        expectedDurationUs = 5_000_000L,
        expectedFrames = 150L,
    )

    @Test
    fun `full render has no early-terminated track`() {
        val t = tel()
        for (n in 0L until 150L) t.onFrameRendered(ExportFrameGrid.videoPtsUs(n, 30))
        assertNull(t.earlyTerminatedTrack())
        assertEquals(150L, t.framesRendered)
        assertTrue(t.report().contains("rendered=150"))
    }

    @Test
    fun `short video track is named in the diagnostic`() {
        val t = tel()
        // The 200ms defect: 6 frames rendered = 200.001ms of video out of 5s
        // (6 frames on the 30fps grid: last PTS 166667 + period 33334).
        for (n in 0L until 6L) t.onFrameRendered(ExportFrameGrid.videoPtsUs(n, 30))
        val diag = t.earlyTerminatedTrack()!!
        assertTrue(diag.contains("video track terminated early"))
        assertTrue(diag.contains("200ms"))
        assertTrue(diag.contains("6/150"))
        assertTrue(t.videoDurationUs < t.expectedDurationUs / 2)
    }

    @Test
    fun `short audio track is named when video is complete`() {
        val t = tel()
        for (n in 0L until 150L) t.onFrameRendered(ExportFrameGrid.videoPtsUs(n, 30))
        t.onAudioWritten(AudioSampleRate.HZ.toLong(), AudioSampleRate.HZ)   // 1s of audio only
        val diag = t.earlyTerminatedTrack()!!
        assertTrue(diag.contains("audio track terminated early"))
    }

    @Test
    fun `both-short case names both tracks`() {
        val t = tel()
        t.onFrameRendered(ExportFrameGrid.videoPtsUs(0L, 30))
        t.onAudioWritten(AudioSampleRate.HZ.toLong(), AudioSampleRate.HZ)
        assertTrue(t.earlyTerminatedTrack()!!.contains("both tracks"))
    }
}

/** EncoderConfigPolicy: macroblock alignment + bitrate floor + size estimate. */
class EncoderConfigPolicyTest {

    // codec alignment (EncoderConfigPolicy.alignToCodec): align ONLY to the codec's OWN
    // width/height alignment — standard sizes are never silently expanded.

    /** The common modern-ARM64 hardware encoder: 2-pixel alignment in both axes. */
    @Test
    fun `1080p 720p and 360p pass through UNCHANGED on a 2-aligned encoder`() {
        // THE regression: the old blanket align16 silently turned 1920×1080 into 1920×1088
        // (and 640×360 into 640×368), stretching the canvas and exceeding 1080-capped devices.
        assertEquals(1920 to 1080, EncoderConfigPolicy.alignToCodec(1920, 1080, 2, 2))
        assertEquals(1080 to 1920, EncoderConfigPolicy.alignToCodec(1080, 1920, 2, 2))
        assertEquals(1280 to 720, EncoderConfigPolicy.alignToCodec(1280, 720, 2, 2))
        assertEquals(640 to 360, EncoderConfigPolicy.alignToCodec(640, 360, 2, 2))
        assertEquals(854 to 480, EncoderConfigPolicy.alignToCodec(854, 480, 2, 2))
    }

    /** A 4-aligned encoder also keeps every standard size (all are even × 2). */
    @Test
    fun `standard sizes pass through on a 4-aligned encoder`() {
        assertEquals(1920 to 1080, EncoderConfigPolicy.alignToCodec(1920, 1080, 4, 4))
        assertEquals(1280 to 720, EncoderConfigPolicy.alignToCodec(1280, 720, 4, 4))
        assertEquals(640 to 360, EncoderConfigPolicy.alignToCodec(640, 360, 4, 4))
    }

    /** A rare 16-aligned codec still gets macroblock-safe dimensions. */
    @Test
    fun `a 16-aligned codec nudges misaligned edges up to 16-multiples`() {
        assertEquals(640 to 368, EncoderConfigPolicy.alignToCodec(640, 360, 16, 16))
        assertEquals(1920 to 1088, EncoderConfigPolicy.alignToCodec(1920, 1080, 16, 16))
        assertEquals(1936 to 1088, EncoderConfigPolicy.alignToCodec(1925, 1081, 16, 16))
    }

    /** Odd/custom sizes on the common 2-aligned encoder: bumped to the next EVEN size. */
    @Test
    fun `odd sizes align up to the next multiple on a 2-aligned encoder`() {
        assertEquals(854 to 480, EncoderConfigPolicy.alignToCodec(853, 479, 2, 2))
        assertEquals(650 to 362, EncoderConfigPolicy.alignToCodec(649, 361, 2, 2))
        assertEquals(1922 to 1082, EncoderConfigPolicy.alignToCodec(1921, 1081, 2, 2))
    }

    @Test
    fun `alignment output is always a legal multiple within bounds`() {
        val dims = listOf(
            120 to 160, 240 to 320, 360 to 640, 540 to 960, 720 to 1280,
            1080 to 1920, 666 to 444, 999 to 777, 16 to 16, 17 to 17, 15 to 15,
        )
        dims.forEach { (w, h) ->
            listOf(2, 4, 16).forEach { a ->
                val (aw, ah) = EncoderConfigPolicy.alignToCodec(w, h, a, a)
                assertEquals("width must be a multiple of $a", 0, aw % a)
                assertEquals("height must be a multiple of $a", 0, ah % a)
                // Alignment rounds UP only — never below the request (except the clamps).
                assertTrue(aw >= w.coerceAtLeast(a))
                assertTrue(ah >= h.coerceAtLeast(a))
                assertTrue(aw in a..8192)
                assertTrue(ah in a..8192)
            }
        }
    }

    @Test
    fun `tiny and huge dimensions are clamped safely`() {
        assertEquals(2 to 2, EncoderConfigPolicy.alignToCodec(1, 1, 2, 2))
        assertEquals(16 to 16, EncoderConfigPolicy.alignToCodec(1, 1, 16, 16))
        assertEquals(8192 to 8192, EncoderConfigPolicy.alignToCodec(100_000, 100_000, 2, 2))
        assertEquals(8192 to 8192, EncoderConfigPolicy.alignToCodec(100_000, 100_000, 16, 16))
    }

    @Test
    fun `non-positive alignment falls back to no alignment`() {
        // Defensive: a bogus capability value must never divide by zero or shrink the frame.
        assertEquals(853 to 479, EncoderConfigPolicy.alignToCodec(853, 479, 0, 0))
        assertEquals(853 to 479, EncoderConfigPolicy.alignToCodec(853, 479, -4, -4))
    }

    // bitrate floor

    @Test
    fun `low-quality small frames never encode below 400 kbps`() {
        // LOW (0.04 bpp) at 640x360x30 = 276_480 raw → clamped to 400_000.
        val bitrate = EncoderConfigPolicy.safeBitrate(0.04, 640, 360, 30)
        assertEquals(400_000, bitrate)
        // The floor applies at any fps.
        assertEquals(400_000, EncoderConfigPolicy.safeBitrate(0.04, 320, 240, 12))
    }

    @Test
    fun `normal presets pass through the bits-per-pixel formula`() {
        // HIGH (0.10 bpp) at 1280x720x30 = 2_764_800 — within bounds.
        assertEquals(2_764_800, EncoderConfigPolicy.safeBitrate(0.10, 1280, 720, 30))
    }

    @Test
    fun `ceiling caps pathological resolutions`() {
        assertEquals(80_000_000, EncoderConfigPolicy.safeBitrate(0.16, 8192, 8192, 60))
    }

    // file size estimation

    @Test
    fun `size estimate uses bitrate plus audio over duration divided by 8`() {
        // 829_440 + 128_000 bps over 5s / 8 = 598_400 bytes.
        val bytes = EncoderConfigPolicy.estimatedSizeBytes(829_440, 5_000_000L, includeAudio = true)
        assertEquals(598_400L, bytes)
        // Audio excluded: 829_440 * 5 / 8 = 518_400.
        assertEquals(518_400L, EncoderConfigPolicy.estimatedSizeBytes(829_440, 5_000_000L, false))
    }

    @Test
    fun `short timelines never estimate zero`() {
        val bytes = EncoderConfigPolicy.estimatedSizeBytes(400_000, 250_000L, true)
        assertTrue("expected >0, was $bytes", bytes > 0L)
        // 528_000 bps × 0.25s / 8 = 16_500.
        assertEquals(16_500L, bytes)
    }
}

/** SilenceGenerator: PCM gap filling math. */
class SilenceGeneratorTest {

    @Test
    fun `silence frames exactly cover a millisecond-aligned gap`() {
        assertEquals(240_000L, SilenceGenerator.framesFor(0L, 5_000_000L, AudioSampleRate.HZ))
        assertEquals(48_000L, SilenceGenerator.framesFor(0L, 1_000_000L, AudioSampleRate.HZ))
    }

    @Test
    fun `non-aligned gaps round up to never under-fill`() {
        // 1000.1ms → ceil to 48_005 samples (never 48_000 — under-filling
        // shortens the audio track against the video).
        assertEquals(48_005L, SilenceGenerator.framesFor(0L, 1_000_100L, AudioSampleRate.HZ))
    }

    @Test
    fun `pcm buffers are zeroed stereo 16-bit`() {
        val pcm = SilenceGenerator.pcm(100)
        assertEquals(400, pcm.size)          // 100 frames × 2ch × 2 bytes
        assertTrue(pcm.all { it == 0.toByte() })
    }

    @Test
    fun `degenerate spans produce no silence`() {
        assertEquals(0L, SilenceGenerator.framesFor(5_000_000L, 5_000_000L, AudioSampleRate.HZ))
        assertEquals(0L, SilenceGenerator.framesFor(5_000_000L, 4_000_000L, AudioSampleRate.HZ))
        assertEquals(0L, SilenceGenerator.msFor(1_000_000L, 1_000_000L))
    }
}
