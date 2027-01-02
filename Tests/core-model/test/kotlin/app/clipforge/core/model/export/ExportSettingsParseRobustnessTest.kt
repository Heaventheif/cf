package app.clipforge.core.model.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ExportSettings.parse reads Intent extras written by another process build: it must never throw or
 * bypass a gate.
 */
class ExportSettingsParseRobustnessTest {

    private val garbage =
        listOf(
            null,
            "",
            "  ",
            "abc",
            "-1",
            "0",
            "1e9",
            "NaN",
            "null",
            "99999999999999999999",
            "custom:",
            "custom:1x1",
            "custom:99999x10",
            "custom:640x360x1",
            "CUSTOM: 640 X 360",
        )

    @Test
    fun `garbage labels fall back to defaults without throwing`() {
        for (g in garbage) {
            val s =
                ExportSettings.parse(
                    resolution = g,
                    fps = g,
                    quality = g,
                    codec = g,
                    audioFormat = g,
                )
            assertTrue("$g -> $s", s.shortSidePx in 60..4320)
            assertTrue("$g -> $s", s.fps in 1..120)
            assertEquals(
                "$g -> $s",
                app.clipforge.core.model.export.ExportSettings.DEFAULT_QUALITY,
                s.quality,
            )
            assertEquals("$g -> $s", ExportSettings.VideoCodec.H264, s.codec)
        }
        assertEquals(640, ExportSettings.parse("custom:640x360", null, null).customWidth)
        assertEquals(640, ExportSettings.parse("CUSTOM: 640 X 360", null, null).customWidth)
        assertEquals(360, ExportSettings.parse("custom:640x360", null, null).customHeight)
        assertEquals(
            ExportSettings.DEFAULT_SHORT_SIDE,
            ExportSettings.parse("custom:99999x10", null, null).shortSidePx,
        )
    }

    @Test
    fun `custom size extras obey the same bounds as the label`() {
        assertEquals(
            16,
            ExportSettings.parse(null, null, null, customWidth = 16, customHeight = 16).customWidth,
        )
        assertEquals(
            null,
            ExportSettings.parse(null, null, null, customWidth = 1, customHeight = 100).customWidth,
        )
        assertEquals(
            null,
            ExportSettings.parse(null, null, null, customWidth = 100, customHeight = 100_000)
                .customHeight,
        )
        // A stray extra never overrides a valid label with an out-of-range value.
        assertEquals(
            640,
            ExportSettings.parse("custom:640x360", null, null, customWidth = 1, customHeight = 1)
                .customWidth,
        )
    }

    @Test
    fun `garbage extra sizes are refused by the size gate`() {
        // Even when an out-of-range size reaches the settings object directly, pre-flight names it.
        val tiny = ExportSettings(shortSidePx = 720, customWidth = 1, customHeight = 1)
        val (w, h) = tiny.outputSize(1920, 1080)
        assertTrue(tiny.sizeProblemForOutputSize(w, h) != null)
    }
}
