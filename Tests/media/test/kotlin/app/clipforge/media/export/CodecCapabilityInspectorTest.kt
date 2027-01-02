package app.clipforge.media.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * CodecCapabilityInspector over an injected codec list: unknown capabilities fall back to the
 * legacy alignment and keep the size gate open; a known codec's values are passed through.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CodecCapabilityInspectorTest {

    @Test
    fun `no hardware encoder for the mime gives the legacy alignment and open limits`() {
        val inspector = CodecCapabilityInspector { emptyList() }
        val c = inspector.encoderConstraintsFor("video/avc")
        assertEquals(16, c.widthAlignment)
        assertEquals(16, c.heightAlignment)
        assertNull(c.limits)
    }

    @Test
    fun `a failing codec list never breaks the export`() {
        val inspector = CodecCapabilityInspector { throw IllegalStateException("codec list unavailable") }
        val c = inspector.encoderConstraintsFor("video/hevc")
        assertEquals(16, c.widthAlignment)
        assertNull(c.limits)
    }
}
