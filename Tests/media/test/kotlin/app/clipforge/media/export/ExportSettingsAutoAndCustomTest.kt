package app.clipforge.media.export

import app.clipforge.core.model.timeline.Fps
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import app.clipforge.core.model.export.ExportSettings
import app.clipforge.core.model.export.ResolutionPresets

/**
 * P1-D / P1-E regression tests: Auto FPS mode, custom resolution parsing, output-size
 * validation and bitrate guidance.
 */
class ExportSettingsAutoAndCustomTest {

    // FPS mode

    @Test
    fun autoIsTheDefault() {
        val s = ExportSettings.parse("480p", null, "High")
        assertEquals(ExportSettings.FpsMode.AUTO, s.fpsMode)
    }

    @Test
    fun autoLabelParses() {
        val s = ExportSettings.parse("480p", "Auto", "High")
        assertEquals(ExportSettings.FpsMode.AUTO, s.fpsMode)
    }

    @Test
    fun manualLabelParses() {
        val s = ExportSettings.parse("480p", "24", "High")
        assertEquals(ExportSettings.FpsMode.MANUAL, s.fpsMode)
        assertEquals(24, s.fps)
        assertEquals(Fps.of(24), s.effectiveFps)
    }

    @Test
    fun effectiveFps_usesResolvedAutoWhenPresent() {
        val s = ExportSettings(fpsMode = ExportSettings.FpsMode.AUTO, fps = 30, resolvedAutoFps = Fps.of(25))
        assertEquals(Fps.of(25), s.effectiveFps)
    }

    @Test
    fun effectiveFps_fallsBackToDefaultUntilResolved() {
        val s = ExportSettings(fpsMode = ExportSettings.FpsMode.AUTO, fps = 30)
        assertEquals(Fps.of(30), s.effectiveFps)
    }

    // Resolution presets

    @Test
    fun smallPresets_comeFirst_andIncludeAllRequestedSizes() {
        val shorts = ResolutionPresets.SMALL_AND_MEDIUM.map { it.shortSide }
        assertEquals(listOf(120, 200, 240, 360, 480, 540, 576, 720), shorts)
    }

    @Test
    fun presetsHaveThePrompedExampleDimensions() {
        assertEquals(160 to 120, ResolutionPresets.byLabel("120p")!!.let { it.exampleWidth to it.exampleHeight })
        assertEquals(266 to 200, ResolutionPresets.byLabel("200p")!!.let { it.exampleWidth to it.exampleHeight })
        assertEquals(426 to 240, ResolutionPresets.byLabel("240p")!!.let { it.exampleWidth to it.exampleHeight })
        assertEquals(640 to 360, ResolutionPresets.byLabel("360p")!!.let { it.exampleWidth to it.exampleHeight })
        assertEquals(854 to 480, ResolutionPresets.byLabel("480p")!!.let { it.exampleWidth to it.exampleHeight })
        assertEquals(960 to 540, ResolutionPresets.byLabel("540p")!!.let { it.exampleWidth to it.exampleHeight })
        assertEquals(1024 to 576, ResolutionPresets.byLabel("576p")!!.let { it.exampleWidth to it.exampleHeight })
        assertEquals(1280 to 720, ResolutionPresets.byLabel("720p")!!.let { it.exampleWidth to it.exampleHeight })
    }

    @Test
    fun smallResolutionParses() {
        val s = ExportSettings.parse("120p", "Auto", "High")
        assertEquals(120, s.shortSidePx)
    }

    // Custom size

    @Test
    fun customSizeLabelParses() {
        val s = ExportSettings.parse("custom:640x360", "Auto", "High")
        assertEquals(360, s.shortSidePx)
        assertEquals(640, s.customWidth)
        assertEquals(360, s.customHeight)
        assertEquals(640 to 360, s.outputSize(1920, 1080))   // custom wins over canvas
    }

    @Test
    fun explicitCustomIntsWinOverLabel() {
        val s = ExportSettings.parse("custom:640x360", "Auto", "High", customWidth = 1080, customHeight = 1080)
        assertEquals(1080 to 1080, s.outputSize(1920, 1080))
    }

    @Test
    fun invalidCustomLabelFallsBack() {
        // parseCustomSize is internal to :core-model; the OBSERVABLE contract via the
        // public parse() is the fallback: default short side, no custom w/h.
        assertNull(ExportSettings.parse("custom:axb", "Auto", "High").customWidth)
        assertNull(ExportSettings.parse("custom:0x100", "Auto", "High").customWidth)
        assertNull(ExportSettings.parse("custom:9000x100", "Auto", "High").customWidth)
        assertNull(ExportSettings.parse("480p", "Auto", "High").customWidth)
        // A garbage resolution falls back to the default short side.
        assertEquals(ExportSettings.DEFAULT_SHORT_SIDE, ExportSettings.parse("nope", "Auto", "High").shortSidePx)
    }

    @Test
    fun customSize_isEven() {
        val s = ExportSettings.parse("custom:641x359", "Auto", "High")
        // parseCustomSize rejects nothing here; outputSize EVENs the values.
        val (w, h) = s.outputSize(1920, 1080)
        assertEquals(0, w % 2)
        assertEquals(0, h % 2)
    }

    // Size validation

    @Test
    fun sizeProblem_nullForSaneSize() {
        val s = ExportSettings.parse("480p", "Auto", "High")
        assertNull(s.sizeProblem(1920, 1080, maxSupported = 4096))
    }

    @Test
    fun sizeProblem_reportsOversize() {
        val s = ExportSettings.parse("custom:4096x4096", "Auto", "High")
        val problem = s.sizeProblem(1920, 1080, maxSupported = 1920)
        assertTrue(problem!!.contains("exceeds"))
    }

    @Test
    fun sizeProblem_reportsUndersize() {
        val s = ExportSettings.parse("custom:32x32", "Auto", "High")
        val problem = s.sizeProblem(1920, 1080, maxSupported = 4096, minSupported = 64)
        assertTrue(problem!!.contains("below"))
    }

    @Test
    fun sizeProblem_oddCustomInputIsEvened_notRejected() {
        val s = ExportSettings.parse("custom:641x360", "Auto", "High")
        // outputSize EVENs the values, so the pair is always codec-safe.
        val (w, h) = s.outputSize(1920, 1080)
        assertEquals(0, w % 2)
        assertEquals(0, h % 2)
        // And the evened size passes validation.
        assertNull(s.sizeProblem(1920, 1080, maxSupported = 4096))
    }

    // Bitrate guidance

    @Test
    fun bitrateGuidance_matchesTheSpecTable() {
        assertEquals(100..250, ResolutionPresets.suggestedBitrateKbps(120))
        assertEquals(200..400, ResolutionPresets.suggestedBitrateKbps(200))
        assertEquals(250..500, ResolutionPresets.suggestedBitrateKbps(240))
        assertEquals(400..800, ResolutionPresets.suggestedBitrateKbps(360))
        assertEquals(700..1200, ResolutionPresets.suggestedBitrateKbps(480))
        assertEquals(900..1600, ResolutionPresets.suggestedBitrateKbps(540))
        assertEquals(1000..1800, ResolutionPresets.suggestedBitrateKbps(576))
        assertEquals(1500..3000, ResolutionPresets.suggestedBitrateKbps(720))
    }

    // Estimates still work with Auto FPS

    @Test
    fun estimatedSize_usesEffectiveFps() {
        val auto30 = ExportSettings(shortSidePx = 480, fps = 30, resolvedAutoFps = Fps.of(60))
        val manual60 = ExportSettings(shortSidePx = 480, fps = 60, fpsMode = ExportSettings.FpsMode.MANUAL)
        val a = auto30.estimatedSizeBytes(1920, 1080, 10_000_000)
        val b = manual60.estimatedSizeBytes(1920, 1080, 10_000_000)
        // Same effective rate → same estimate (bitrate scales with fps).
        assertEquals(b, a)
        assertTrue(b > 0)
    }
}
