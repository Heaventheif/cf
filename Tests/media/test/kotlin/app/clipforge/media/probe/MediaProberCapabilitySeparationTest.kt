package app.clipforge.media.probe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import app.clipforge.core.model.probe.DeviceCapabilities

/**
 * The DECODER/ENCODER capability separation: import validation consults decoders
 * only; encoder limits belong to export. Pure JVM — the reason builders and the capability
 * snapshot are static/pure.
 */
class MediaProberCapabilitySeparationTest {

    /** A device with hardware AVC decode + encode and a 1080p-class hardware encoder. */
    private val h264Device = DeviceCapabilities(
        hardwareDecoderMimeTypes = setOf("video/avc", "video/hevc"),
        hardwareEncoderMimeTypes = setOf("video/avc"),
        maxHardwareEncodeWidth = 1920,
        maxHardwareEncodeHeight = 1080,
        softwareEncoderMimeTypes = setOf("video/avc"),
    )

    // --- Import gate: decoder-only ---

    @Test
    fun `4k video imports fine on a 1080p encoder device`() {
        // THE regression: the old check rejected 3840x2160 against the ENCODER limit (1920x1080)
        // even though decoding it is fine and the export pre-flight downsizes anyway. The import
        // gate no longer TAKES resolution parameters — this test pins the decoder-only verdict
        // on a device whose hardware encoder caps at 1080p.
        val reason = MediaProber.unsupportedReason("video/avc", null, h264Device)
        assertNull(reason)
    }

    @Test
    fun `decodable video with no hardware encoder still imports`() {
        // Decoding alone is what playback needs.
        val decodeOnly = h264Device.copy(
            hardwareEncoderMimeTypes = emptySet(),
            softwareEncoderMimeTypes = emptySet(),
        )
        assertNull(MediaProber.unsupportedReason("video/avc", null, decodeOnly))
    }

    @Test
    fun `software-decodable codec imports without hardware decoder`() {
        val noHardwareDecoder = h264Device.copy(hardwareDecoderMimeTypes = emptySet())
        // c2.android.avc.decoder exists on every conformant device — import stays viable.
        assertNull(MediaProber.unsupportedReason("video/avc", null, noHardwareDecoder))
        assertTrue(noHardwareDecoder.canDecode("video/avc"))
        assertFalse(noHardwareDecoder.canHardwareDecode("video/avc"))
    }

    @Test
    fun `truly undecodable mime is rejected with decoder reason`() {
        val exotic = h264Device.copy(
            hardwareDecoderMimeTypes = setOf("video/avc"),
            softwareDecoderMimeTypes = emptySet(),
        )
        val reason = MediaProber.unsupportedReason("video/xyz", null, exotic)
        assertEquals("This device has no decoder for xyz.", reason)
    }

    @Test
    fun `trackless file keeps its no-tracks reason`() {
        assertEquals(
            "No audio or video track found in this file.",
            MediaProber.unsupportedReason(null, null, h264Device),
        )
    }

    @Test
    fun `audio-only file is importable`() {
        assertNull(MediaProber.unsupportedReason(null, "audio/mpeg", h264Device))
    }

    @Test
    fun `audio-only file with an undecodable audio mime is rejected`() {
        // M19: an audio-only import used to skip the decoder check completely. Now a device
        // with no decoder for the audio MIME refuses it with the decoder reason.
        val noAudioDecoder = h264Device.copy(
            hardwareDecoderMimeTypes = setOf("video/avc"),
            softwareDecoderMimeTypes = emptySet(),
        )
        val reason = MediaProber.unsupportedReason(null, "audio/opus", noAudioDecoder)
        assertTrue("expected a decoder reason but got: $reason", reason!!.startsWith("This device has no decoder for"))
    }

    // --- Export gate: encoder-side, with software fallback ---

    @Test
    fun `encoder gate flags resolution only when no software encoder exists`() {
        // Hardware encoder caps at 1080p, no software AVC encoder: 4K export is a hard no.
        val noSw = h264Device.copy(softwareEncoderMimeTypes = emptySet())
        assertEquals(
            "Resolution 3840x2160 exceeds what this device can encode.",
            MediaProber.encoderUnsupportedReason("video/avc", 3840, 2160, noSw),
        )
        assertNull(MediaProber.encoderUnsupportedReason("video/avc", 1920, 1080, noSw))
    }

    @Test
    fun `software encoder makes oversized resolution a warning not a rejection`() {
        // Same 4K request, but c2.android.avc.encoder exists: encode stays POSSIBLE (slow) —
        // the export pre-flight surfaces a warning instead.
        assertNull(
            MediaProber.encoderUnsupportedReason("video/avc", 3840, 2160, h264Device),
        )
    }

    @Test
    fun `no encoder at all is the only hard encoder failure`() {
        val noEncoders = h264Device.copy(
            hardwareEncoderMimeTypes = emptySet(),
            softwareEncoderMimeTypes = emptySet(),
        )
        assertEquals(
            "This device has no encoder for avc.",
            MediaProber.encoderUnsupportedReason("video/avc", 1920, 1080, noEncoders),
        )
    }

    // --- Snapshot semantics ---

    @Test
    fun `canDecode unions hardware and software decoders`() {
        val caps = DeviceCapabilities(
            hardwareDecoderMimeTypes = setOf("video/avc"),
            hardwareEncoderMimeTypes = setOf("video/avc"),
            maxHardwareEncodeWidth = 1920,
            maxHardwareEncodeHeight = 1080,
            softwareDecoderMimeTypes = setOf("video/hevc"),
        )
        assertTrue(caps.canDecode("video/avc"))     // hardware
        assertTrue(caps.canDecode("video/hevc"))    // software
        assertFalse(caps.canDecode("video/xyz"))
        assertFalse(caps.canHardwareDecode("video/hevc"))
    }

    @Test
    fun `default software decoder set covers the mandatory codec list`() {
        // The default constructor argument: a bare 2-arg snapshot (as older call sites build it)
        // still decodes every mainstream codec.
        val legacy = DeviceCapabilities(
            hardwareDecoderMimeTypes = emptySet(),
            hardwareEncoderMimeTypes = emptySet(),
            maxHardwareEncodeWidth = 1920,
            maxHardwareEncodeHeight = 1080,
        )
        assertTrue(legacy.canDecode("video/avc"))
        assertTrue(legacy.canDecode("audio/mp4a-latm"))
    }
}
