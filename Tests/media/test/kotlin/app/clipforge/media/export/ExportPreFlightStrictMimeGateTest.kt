package app.clipforge.media.export

import app.clipforge.core.model.serialization.TestProjects
import app.clipforge.core.model.probe.DeviceCapabilities
import app.clipforge.core.model.probe.VideoEncoderLimits
import org.junit.Assert.assertTrue
import org.junit.Test
import app.clipforge.core.model.export.ExportSettings

/**
 * P1.1 REGRESSION: the pre-flight encoder size gate is STRICTLY per-MIME.
 *
 * The old gate fabricated limits for codecs with none of their own — it fell back to
 * `VideoEncoderLimits(aggregate maxHardwareEncodeWidth/Height)` — so (a) a codec with only a
 * SOFTWARE encoder was gated by hardware limits it never has to obey, and (b) a device's
 * aggregate ceiling (largest over ALL hardware encoders, e.g. a 4K HEVC one) could refuse an
 * H.264 export whose own encoder caps at 1920×1080 — and vice versa, a codec whose OWN limits
 * were unknown was gated by another codec's bound. The fix: only
 * [DeviceCapabilities.encoderLimitsFor] decides — per-MIME entry, else the aggregate pair for
 * a mime that HAS a hardware encoder, else unknown → gate open.
 */
class ExportPreFlightStrictMimeGateTest {

    /** AVC capped at 1920×1080, HEVC capped at 3840×2160 — the divergence device. */
    private val mixedCaps = DeviceCapabilities(
        hardwareDecoderMimeTypes = setOf("video/avc", "video/hevc"),
        hardwareEncoderMimeTypes = setOf("video/avc", "video/hevc"),
        maxHardwareEncodeWidth = 3840,
        maxHardwareEncodeHeight = 2160,
        softwareEncoderMimeTypes = setOf("video/avc", "video/hevc"),
        perMimeEncoderLimits = mapOf(
            "video/avc" to VideoEncoderLimits(1920, 1080),
            "video/hevc" to VideoEncoderLimits(3840, 2160),
        ),
    )

    @Test
    fun `a software-only codec is never gated by hardware limits`() {
        // The device's ONLY hardware video encoder is AVC (1920×1080); HEVC exists solely as
        // a c2.android.hevc.encoder software encoder. The aggregate pair (1920×1080) must NOT
        // be applied to the HEVC export — software encoders have no hardware resolution cap.
        val softwareHevcOnly = DeviceCapabilities(
            hardwareDecoderMimeTypes = setOf("video/avc"),
            hardwareEncoderMimeTypes = setOf("video/avc"),
            maxHardwareEncodeWidth = 1920,
            maxHardwareEncodeHeight = 1080,
            softwareEncoderMimeTypes = setOf("video/hevc"),
        )
        // 4K H.265 export: hardware limits unknown for this MIME → gate open (software encode).
        assertTrue(
            ExportPreFlight.check(
                TestProjects.sampleProject(), emptyMap(), softwareHevcOnly,
                ExportSettings(shortSidePx = 2160, codec = ExportSettings.VideoCodec.H265),
            ) is app.clipforge.media.api.ExportPreflightResult.Ready,
        )
        // The SAME device still gates its OWN hardware AVC codec at 1920×1080:
        assertTrue(
            ExportPreFlight.check(
                TestProjects.sampleProject(), emptyMap(), softwareHevcOnly,
                ExportSettings(shortSidePx = 2160, codec = ExportSettings.VideoCodec.H264),
            ) is app.clipforge.media.api.ExportPreflightResult.Failed,
        )
    }

    @Test
    fun `an unknown codec with no limits of its own is never gated by another codec's bound`() {
        // No hardware encoders reported at all (unknown caps): even an 8K-class aggregate pair
        // must not gate anything — but here even the aggregate pair is the 1920×1080 default,
        // and the export must still be READY because the mime has NO hardware encoder entry.
        val noHardwareEncoders = DeviceCapabilities(
            hardwareDecoderMimeTypes = setOf("video/avc", "video/hevc"),
            hardwareEncoderMimeTypes = emptySet(),
            maxHardwareEncodeWidth = 1920,
            maxHardwareEncodeHeight = 1080,
        )
        assertTrue(
            ExportPreFlight.check(
                TestProjects.sampleProject(), emptyMap(), noHardwareEncoders,
                ExportSettings(shortSidePx = 2160),
            ) is app.clipforge.media.api.ExportPreflightResult.Ready,
        )
    }

    @Test
    fun `per-MIME limits gate each codec with its OWN bound - both orientations`() {
        // AVC at 1080p landscape/portrait: READY under AVC's own 1920×1080 bound…
        assertTrue(
            ExportPreFlight.check(
                TestProjects.sampleProject(), emptyMap(), mixedCaps,
                ExportSettings(shortSidePx = 1080, codec = ExportSettings.VideoCodec.H264),
            ) is app.clipforge.media.api.ExportPreflightResult.Ready,
        )
        assertTrue(
            ExportPreFlight.check(
                TestProjects.sampleProject().let { p ->
                    p.copy(canvas = p.canvas.copy(width = 1080, height = 1920))
                },
                emptyMap(), mixedCaps,
                ExportSettings(shortSidePx = 1080, codec = ExportSettings.VideoCodec.H264),
            ) is app.clipforge.media.api.ExportPreflightResult.Ready,
        )
        // …AVC 1440p is refused by AVC's OWN bound even though the device aggregates 4K…
        assertTrue(
            ExportPreFlight.check(
                TestProjects.sampleProject(), emptyMap(), mixedCaps,
                ExportSettings(shortSidePx = 1440, codec = ExportSettings.VideoCodec.H264),
            ) is app.clipforge.media.api.ExportPreflightResult.Failed,
        )
        // …and HEVC 1440p passes under HEVC's OWN 3840×2160 bound.
        assertTrue(
            ExportPreFlight.check(
                TestProjects.sampleProject(), emptyMap(), mixedCaps,
                ExportSettings(shortSidePx = 1440, codec = ExportSettings.VideoCodec.H265),
            ) is app.clipforge.media.api.ExportPreflightResult.Ready,
        )
    }

    @Test
    fun `hardware encoder without a per-MIME entry falls back to the aggregate - orientation-aware`() {
        // Legacy snapshot: AVC hardware encoder exists but the per-MIME map is empty → the
        // aggregate scalar pair (3840×2160, largest over all hardware encoders) gates AVC,
        // checked with supportsSize (both orientations).
        val legacy = mixedCaps.copy(perMimeEncoderLimits = emptyMap())
        assertTrue(
            ExportPreFlight.check(
                TestProjects.sampleProject(), emptyMap(), legacy,
                ExportSettings(shortSidePx = 2160, codec = ExportSettings.VideoCodec.H264),
            ) is app.clipforge.media.api.ExportPreflightResult.Ready,
        )
        // A 4096-class output is beyond the aggregate bound in both orientations:
        assertTrue(
            ExportPreFlight.check(
                TestProjects.sampleProject(), emptyMap(), legacy,
                ExportSettings(shortSidePx = 4096, codec = ExportSettings.VideoCodec.H264),
            ) is app.clipforge.media.api.ExportPreflightResult.Failed,
        )
    }

    @Test
    fun `square outputs beyond the short side are refused by the codec's own bound`() {
        // 1920×1920 fits the long side of AVC's 1920×1080 bound but blows the short side —
        // supportsSize must refuse it (the long-side-only check passed squares).
        val square = TestProjects.sampleProject()
            .let { p -> p.copy(canvas = p.canvas.copy(width = 1920, height = 1920)) }
        assertTrue(
            ExportPreFlight.check(
                square, emptyMap(), mixedCaps,
                ExportSettings(shortSidePx = 1920, codec = ExportSettings.VideoCodec.H264),
            ) is app.clipforge.media.api.ExportPreflightResult.Failed,
        )
        // The same square output is INSIDE HEVC's own 3840×2160 bound:
        assertTrue(
            ExportPreFlight.check(
                square, emptyMap(), mixedCaps,
                ExportSettings(shortSidePx = 1920, codec = ExportSettings.VideoCodec.H265),
            ) is app.clipforge.media.api.ExportPreflightResult.Ready,
        )
    }
}
