package app.clipforge.media.export

import app.clipforge.core.model.serialization.TestProjects
import app.clipforge.core.model.probe.DeviceCapabilities
import app.clipforge.core.model.probe.VideoEncoderLimits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import app.clipforge.core.model.export.ExportSettings

/**
 * The encoder resolution gate is ORIENTATION-AGNOSTIC and PER-MIME:
 * a 1920×1080-capped hardware encoder accepts 720p/1080p in BOTH landscape and portrait
 * (the old minOf(maxW, maxH) scalar rejected 1920×1080 outright), 1440p/2160p stay gated,
 * and a VP9/HEVC encoder's ceiling never loosens the H.264 gate.
 */
class ExportEncoderSizeGateTest {

    /** The standard 1080p-capped phone: hardware AVC encoder at 1920×1080. */
    private val caps1080p = DeviceCapabilities(
        hardwareDecoderMimeTypes = setOf("video/avc", "video/hevc"),
        hardwareEncoderMimeTypes = setOf("video/avc"),
        maxHardwareEncodeWidth = 1920,
        maxHardwareEncodeHeight = 1080,
        perMimeEncoderLimits = mapOf("video/avc" to VideoEncoderLimits(1920, 1080)),
    )

    // ───────────────────── ExportSettings.sizeProblem: orientation ─────────────────────

    @Test
    fun `landscape 1080p and 720p pass the long-side gate on a 1080p encoder`() {
        // 1920×1080 canvas → 1920×1080 output; 1280×720 short-side → 1280×720.
        assertNull(
            ExportSettings(shortSidePx = 1080).sizeProblem(1920, 1080, maxSupported = 1920),
        )
        assertNull(
            ExportSettings(shortSidePx = 720).sizeProblem(1920, 1080, maxSupported = 1920),
        )
    }

    @Test
    fun `portrait 1080p output passes the long-side gate on a 1080p encoder`() {
        // 9:16 canvas, 1080 short side → 1080×1920 output — same long side, equally valid.
        assertNull(
            ExportSettings(shortSidePx = 1080).sizeProblem(1080, 1920, maxSupported = 1920),
        )
    }

    @Test
    fun `1440p and 4K landscape outputs are still gated`() {
        assertEquals(
            2560,
            ExportSettings(shortSidePx = 1440).outputSize(1920, 1080).first,
        )
        assertTrue(
            ExportSettings(shortSidePx = 1440)
                .sizeProblem(1920, 1080, maxSupported = 1920)!!.contains("exceeds"),
        )
        assertTrue(
            ExportSettings(shortSidePx = 2160)
                .sizeProblem(1920, 1080, maxSupported = 1920)!!.contains("exceeds"),
        )
    }

    // ───────────────────── VideoEncoderLimits.supportsSize ─────────────────────

    @Test
    fun `supportsSize accepts both orientations within bounds`() {
        val l = VideoEncoderLimits(1920, 1080)
        assertTrue(l.supportsSize(1920, 1080))
        assertTrue(l.supportsSize(1080, 1920))
        assertTrue(l.supportsSize(1280, 720))
        assertFalse(l.supportsSize(3840, 2160))
        assertFalse(l.supportsSize(2160, 3840))
        assertFalse(l.supportsSize(0, 1080))
    }

    @Test
    fun `square 1920x1920 is rejected on a 1920x1080 encoder limit`() {
        // THE regression for the long-side-only check: a 1920×1920 OUTPUT (square canvas,
        // short side 1920) fits the long-side bound (1920) but blows the SHORT side (1080) —
        // a real width/height check must refuse it, while 1920×1080 (landscape) and
        // 1080×1920 (portrait) outputs both pass.
        val limits = VideoEncoderLimits(1920, 1080)
        assertFalse(limits.supportsSize(1920, 1920))
        val problem = ExportSettings(shortSidePx = 1920)
            .sizeProblem(1920, 1920, maxSupported = 1920, encoderLimits = limits)
        assertTrue(problem!!.contains("1920×1920"))
        assertTrue(problem.contains("1920×1080"))
        // Both orientations of the encoder's OWN max pass with real limits:
        assertNull(
            ExportSettings(shortSidePx = 1080)
                .sizeProblem(1920, 1080, maxSupported = 1920, encoderLimits = limits),
        )
        assertNull(
            ExportSettings(shortSidePx = 1080)
                .sizeProblem(1080, 1920, maxSupported = 1920, encoderLimits = limits),
        )
        // A 1080×1080 square output is INSIDE the bounds (short side 1080) — still allowed:
        assertNull(
            ExportSettings(shortSidePx = 1080)
                .sizeProblem(1920, 1920, maxSupported = 1920, encoderLimits = limits),
        )
    }

    // ───────────────────── DeviceCapabilities per-MIME lookup ─────────────────────

    @Test
    fun `per-MIME bounds never leak across codecs`() {
        // HEVC encoder reaches 3840×2160, AVC stays 1920×1080: the AVC gate must stay tight.
        val mixed = caps1080p.copy(
            hardwareEncoderMimeTypes = setOf("video/avc", "video/hevc"),
            maxHardwareEncodeWidth = 3840,
            maxHardwareEncodeHeight = 2160,
            perMimeEncoderLimits = mapOf(
                "video/avc" to VideoEncoderLimits(1920, 1080),
                "video/hevc" to VideoEncoderLimits(3840, 2160),
            ),
        )
        assertTrue(mixed.canHardwareEncodeSize("video/avc", 1920, 1080))
        assertFalse(mixed.canHardwareEncodeSize("video/avc", 3840, 2160))
        assertTrue(mixed.canHardwareEncodeSize("video/hevc", 3840, 2160))
        assertEquals("1920×1080", mixed.encoderLimitsFor("video/avc")!!.describe)
    }

    @Test
    fun `no per-MIME entry gates as unknown, never another codec's bound`() {
        // AVC has a per-MIME entry; HEVC has a hardware encoder but NO entry: HEVC's limits
        // must NOT be fabricated from the AVC entry (another codec's ceiling).
        val avcOnlyEntry = caps1080p.copy(
            hardwareEncoderMimeTypes = setOf("video/avc", "video/hevc"),
            perMimeEncoderLimits = mapOf("video/avc" to VideoEncoderLimits(1920, 1080)),
        )
        // The legacy aggregate pair is the fallback ONLY because video/hevc IS in
        // hardwareEncoderMimeTypes — and it is the aggregate over all hardware encoders,
        // not another single codec's per-MIME entry:
        assertEquals(1920, avcOnlyEntry.encoderLimitsFor("video/hevc")!!.maxWidth)
        // A mime with NO hardware encoder at all never gets limits:
        assertNull(avcOnlyEntry.encoderLimitsFor("video/xyz"))
        // And the tight per-MIME entry still gates AVC exactly:
        assertFalse(avcOnlyEntry.canHardwareEncodeSize("video/avc", 2560, 1440))
    }

    @Test
    fun `legacy snapshots fall back to the aggregate scalar pair`() {
        // Old call sites build DeviceCapabilities without perMimeEncoderLimits: the aggregate
        // pair (1920×1080) gates the mime, still orientation-agnostic.
        val legacy = DeviceCapabilities(
            hardwareDecoderMimeTypes = setOf("video/avc"),
            hardwareEncoderMimeTypes = setOf("video/avc"),
            maxHardwareEncodeWidth = 1920,
            maxHardwareEncodeHeight = 1080,
        )
        val limits = legacy.encoderLimitsFor("video/avc")
        assertEquals(1920, limits!!.maxWidth)
        assertEquals(1080, limits.maxHeight)
        assertTrue(limits.supportsSize(1920, 1080))
        assertTrue(limits.supportsSize(1080, 1920))
        assertFalse(limits.supportsSize(2560, 1440))
    }

    @Test
    fun `unknown mime with no encoder yields no limits`() {
        assertNull(caps1080p.encoderLimitsFor("video/xyz"))
        assertFalse(caps1080p.canHardwareEncodeSize("video/xyz", 1920, 1080))
    }

    // ───────────────────── ExportPreFlight: the integrated gate ─────────────────────

    @Test
    fun `1080p export is READY on a 1080p-capped encoder device`() {
        val verdict = ExportPreFlight.check(
            TestProjects.sampleProject(),
            emptyMap(),
            caps1080p,
            ExportSettings(shortSidePx = 1080),
        )
        assertTrue(verdict is app.clipforge.media.api.ExportPreflightResult.Ready)
    }

    @Test
    fun `720p export is READY on a 1080p-capped encoder device`() {
        val verdict = ExportPreFlight.check(
            TestProjects.sampleProject(),
            emptyMap(),
            caps1080p,
            ExportSettings(shortSidePx = 720),
        )
        assertTrue(verdict is app.clipforge.media.api.ExportPreflightResult.Ready)
    }

    @Test
    fun `1440p export is refused on a 1080p-capped encoder device`() {
        val verdict = ExportPreFlight.check(
            TestProjects.sampleProject(),
            emptyMap(),
            caps1080p,
            ExportSettings(shortSidePx = 1440),
        )
        assertTrue(verdict is app.clipforge.media.api.ExportPreflightResult.Failed)
        assertTrue((verdict as app.clipforge.media.api.ExportPreflightResult.Failed).reason.contains("exceeds"))
    }

    @Test
    fun `HEVC per-MIME ceiling does not loosen the AVC gate`() {
        val mixed = caps1080p.copy(
            hardwareEncoderMimeTypes = setOf("video/avc", "video/hevc"),
            maxHardwareEncodeWidth = 3840,
            maxHardwareEncodeHeight = 2160,
            perMimeEncoderLimits = mapOf(
                "video/avc" to VideoEncoderLimits(1920, 1080),
                "video/hevc" to VideoEncoderLimits(3840, 2160),
            ),
        )
        // H.264 1440p: still refused — the aggregate 4K pair must NOT gate the AVC export.
        val avc = ExportPreFlight.check(
            TestProjects.sampleProject(),
            emptyMap(),
            mixed,
            ExportSettings(shortSidePx = 1440, codec = ExportSettings.VideoCodec.H264),
        )
        assertTrue(avc is app.clipforge.media.api.ExportPreflightResult.Failed)
        // H.265 1440p: allowed — its OWN per-MIME bound (3840×2160) gates it.
        val hevc = ExportPreFlight.check(
            TestProjects.sampleProject(),
            emptyMap(),
            mixed,
            ExportSettings(shortSidePx = 1440, codec = ExportSettings.VideoCodec.H265),
        )
        assertTrue(hevc is app.clipforge.media.api.ExportPreflightResult.Ready)
    }

    // ───────────────────── Portrait timelines ─────────────────────

    @Test
    fun `portrait 1080p project passes the gate on a 1080p encoder`() {
        val portrait = TestProjects.sampleProject()
            .let { p ->
                p.copy(
                    canvas = p.canvas.copy(width = 1080, height = 1920),
                )
            }
        val verdict = ExportPreFlight.check(
            portrait,
            emptyMap(),
            caps1080p,
            ExportSettings(shortSidePx = 1080),
        )
        assertTrue(verdict is app.clipforge.media.api.ExportPreflightResult.Ready)
        val (w, h) = ExportSettings(shortSidePx = 1080).outputSize(1080, 1920)
        assertEquals(1080, w)
        assertEquals(1920, h)
    }

    @Test
    fun `square 1920x1920 output is REFUSED at pre-flight on a 1080p encoder`() {
        // THE pre-flight regression: a square canvas with shortSide=1920 asks for a 1920×1920
        // output; the long-side-only check passed it, the real width/height check must refuse
        // it on a 1920×1080 encoder while BOTH landscape 1920×1080 and portrait 1080×1920
        // outputs pass.
        val square = TestProjects.sampleProject()
            .let { p -> p.copy(canvas = p.canvas.copy(width = 1920, height = 1920)) }
        val verdict = ExportPreFlight.check(
            square,
            emptyMap(),
            caps1080p,
            ExportSettings(shortSidePx = 1920),
        )
        assertTrue(verdict is app.clipforge.media.api.ExportPreflightResult.Failed)
        val reason = (verdict as app.clipforge.media.api.ExportPreflightResult.Failed).reason
        assertTrue(reason.contains("1920×1920"))
        assertTrue(reason.contains("1920×1080"))
        // Landscape + portrait stay READY — the fix must not regress orientation support.
        assertTrue(
            ExportPreFlight.check(
                TestProjects.sampleProject(), emptyMap(), caps1080p, ExportSettings(shortSidePx = 1080),
            ) is app.clipforge.media.api.ExportPreflightResult.Ready,
        )
        assertTrue(
            ExportPreFlight.check(
                TestProjects.sampleProject().let { p ->
                    p.copy(canvas = p.canvas.copy(width = 1080, height = 1920))
                },
                emptyMap(),
                caps1080p,
                ExportSettings(shortSidePx = 1080),
            ) is app.clipforge.media.api.ExportPreflightResult.Ready,
        )
    }

    // ───────────────────── Post-alignment overflow (align16 fix, item 2) ─────────────────────

    /**
     * THE regression: a 1920×1080-capped encoder with 16-pixel alignment bumps a 1920×1080
     * request to 1920×1088 — pre-flight validated 1920×1080 (passes), but the ALIGNED size
     * exceeds the device limit. The post-alignment gate (sizeProblemForOutputSize, run by
     * the GL export service right after codec alignment) must refuse it loudly.
     */
    @Test
    fun `aligned size exceeding the encoder limit is refused by the post-alignment gate`() {
        val limits = VideoEncoderLimits(1920, 1080)
        val settings = ExportSettings(shortSidePx = 1080)
        // Pre-flight (canvas-derived size) passes…
        assertNull(settings.sizeProblem(1920, 1080, maxSupported = null, encoderLimits = limits))
        // …but the 16-aligned 1088 height overflows:
        val problem = settings.sizeProblemForOutputSize(1920, 1088, encoderLimits = limits)
        assertTrue(problem!!.contains("1920×1088"))
        assertTrue(problem.contains("1920×1080"))
        // A 2-aligned encoder (the modern norm) leaves 1080 untouched — no overflow, no gate hit:
        assertNull(settings.sizeProblemForOutputSize(1920, 1080, encoderLimits = limits))
    }

    /** A misaligned odd size that alignment repairs stays legal when it fits the limits. */
    @Test
    fun `aligned odd size inside the limits passes the post-alignment gate`() {
        val limits = VideoEncoderLimits(1920, 1088)
        val settings = ExportSettings(shortSidePx = 1080)
        // 1081 → 1082 on a 2-aligned encoder: inside the limit, passes.
        assertNull(settings.sizeProblemForOutputSize(1920, 1082, encoderLimits = limits))
        // Unknown limits (null): the gate stays OPEN (P1.1 semantics — never fabricate a bound).
        assertNull(settings.sizeProblemForOutputSize(1920, 1088, encoderLimits = null))
    }

    /** The aligned size can never be odd (encoders require even) or below the 16px floor. */
    @Test
    fun `post-alignment gate still enforces evenness and the 16px minimum`() {
        val settings = ExportSettings(shortSidePx = 1080)
        assertTrue(settings.sizeProblemForOutputSize(1081, 1080)!!.contains("not even"))
        assertTrue(settings.sizeProblemForOutputSize(8, 1080)!!.contains("16-pixel"))
    }
}

