package app.clipforge.media.export

import org.junit.Assert.assertEquals
import org.junit.Test
import app.clipforge.core.model.export.ExportSettings

/**
 * The Transformer path consumes the USER'S codec choice instead of a hardcoded
 * AVC mime. The mapping is the enum's own media3Mime — this test pins it so a future codec
 * addition cannot silently regress to H.264.
 */
class TransformerCodecMimeTest {

    @Test
    fun `h264 maps to the Media3 AVC mime`() {
        assertEquals("video/avc", ExportSettings.VideoCodec.H264.media3Mime)
        assertEquals(androidx.media3.common.MimeTypes.VIDEO_H264, ExportSettings.VideoCodec.H264.media3Mime)
    }

    @Test
    fun `h265 maps to the Media3 HEVC mime`() {
        assertEquals("video/hevc", ExportSettings.VideoCodec.H265.media3Mime)
        assertEquals(androidx.media3.common.MimeTypes.VIDEO_H265, ExportSettings.VideoCodec.H265.media3Mime)
    }

    @Test
    fun `every codec enum entry carries a non-blank media3 mime`() {
        ExportSettings.VideoCodec.entries.forEach { c ->
            assertEquals("mime for ${c.name}", c.media3Mime, c.mimeType)
            assert(c.media3Mime.isNotBlank())
        }
    }
}
