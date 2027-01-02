package app.clipforge.media.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import app.clipforge.core.model.export.ExportSettings

class ExportSettingsTest {

    @Test
    fun landscapeCanvas_usesResolutionAsHeight() {
        val s = ExportSettings(shortSidePx = 720)
        assertEquals(1280 to 720, s.outputSize(1920, 1080))
    }

    @Test
    fun portraitCanvas_usesResolutionAsWidth() {
        val s = ExportSettings(shortSidePx = 1080)
        assertEquals(1080 to 1920, s.outputSize(1080, 1920))
    }

    @Test
    fun squareCanvas_isSquare() {
        val s = ExportSettings(shortSidePx = 480)
        assertEquals(480 to 480, s.outputSize(1080, 1080))
    }

    @Test
    fun outputSize_isAlwaysEven() {
        val (w, h) = ExportSettings(shortSidePx = 481).outputSize(1000, 333)
        assertEquals(0, w % 2)
        assertEquals(0, h % 2)
    }

    @Test
    fun bitrate_growsWithQualityAndResolution() {
        val low = ExportSettings(1080, 30, ExportSettings.Quality.LOW).videoBitrate(1920, 1080)
        val max = ExportSettings(1080, 30, ExportSettings.Quality.MAXIMUM).videoBitrate(1920, 1080)
        val small = ExportSettings(480, 30, ExportSettings.Quality.MAXIMUM).videoBitrate(854, 480)
        assertTrue(max > low)
        assertTrue(max > small)
    }

    @Test
    fun parse_readsScreenLabels() {
        val s = ExportSettings.parse("720p", "24", "Medium")
        assertEquals(720, s.shortSidePx)
        assertEquals(24, s.fps)
        assertEquals(ExportSettings.Quality.MEDIUM, s.quality)
    }

    @Test
    fun parse_fallsBackToDefaultsOnGarbage() {
        val s = ExportSettings.parse("huge", null, "???")
        assertEquals(ExportSettings.DEFAULT_SHORT_SIDE, s.shortSidePx)
        assertEquals(30, s.fps)
        assertEquals(ExportSettings.DEFAULT_QUALITY, s.quality)
    }
}
