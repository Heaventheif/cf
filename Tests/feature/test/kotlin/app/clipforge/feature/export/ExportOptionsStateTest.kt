package app.clipforge.feature.export

import app.clipforge.core.model.timeline.Fps
import app.clipforge.core.model.export.AutoFPS
import app.clipforge.core.model.export.ExportSettings
import app.clipforge.core.model.export.ResolutionPresets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Export screen's selection logic is a PURE reducer — every action, gate
 * coercion, projection and advisory threshold is pinned here so the Composable can stay a thin
 * shell.
 */
class ExportOptionsStateTest {

    private val canvas = 1920 to 1080

    private fun gate(maxEncodePx: Int? = null, hevc: Boolean = false) =
        ExportDeviceGate(maxEncodePx = maxEncodePx, hevcSupported = hevc)

    private fun capabilities(maxEncodePx: Int, hevc: Boolean = false) =
        ExportOptionsAction.CapabilitiesLoaded(gate(maxEncodePx, hevc))

    // ─────────────────────────── Quick defaults ───────────────────────────

    @Test
    fun `quick defaults are collapsed 720p Auto Medium H264 MP4`() {
        val s = ExportOptionsState()
        assertFalse(s.advanced)
        assertEquals("720p", s.resolution)
        assertEquals(ExportOptionsState.FPS_AUTO, s.fps)
        assertEquals("Medium", s.quality)
        assertEquals("H.264", s.codec)
        assertEquals("MP4", s.audioFormat)
    }

    @Test
    fun `quick view offers exactly 720p and 1080p`() {
        assertEquals(listOf("720p", "1080p"), ExportOptionsState.QUICK_RESOLUTIONS)
    }

    @Test
    fun `advanced view offers every preset from 120p to 2160p`() {
        val labels = ResolutionPresets.ALL.map { it.label }
        assertEquals("120p", labels.first())
        assertEquals("2160p", labels.last())
        assertEquals(11, labels.size)
    }

    // ───────────────────────────── Reducer ───────────────────────────────

    @Test
    fun `toggle advanced flips and is a pure copy`() {
        val s = ExportOptionsState().reduce(ExportOptionsAction.ToggleAdvanced)
        assertTrue(s.advanced)
        assertFalse(ExportOptionsState().advanced)            // original untouched
        val back = s.reduce(ExportOptionsAction.ToggleAdvanced)
        assertFalse(back.advanced)
    }

    @Test
    fun `selecting a resolution changes only the resolution`() {
        val s = ExportOptionsState().reduce(ExportOptionsAction.SelectResolution("1080p"))
        assertEquals("1080p", s.resolution)
        assertEquals("720p", ExportOptionsState().resolution)
        assertEquals(ExportOptionsState.FPS_AUTO, s.fps)       // untouched
    }

    @Test
    fun `unknown resolution labels are ignored`() {
        val s = ExportOptionsState().reduce(ExportOptionsAction.SelectResolution("nope"))
        assertEquals("720p", s.resolution)
    }

    @Test
    fun `selecting custom keeps the custom fields`() {
        val s = ExportOptionsState()
            .reduce(ExportOptionsAction.SelectResolution(ExportOptionsState.CUSTOM))
        assertEquals(ExportOptionsState.CUSTOM, s.resolution)
        assertEquals("640", s.customWidth)
        assertEquals("360", s.customHeight)
    }

    @Test
    fun `a preset beyond the KNOWN encoder bound cannot be selected`() {
        var s = ExportOptionsState().reduce(capabilities(1920))
        s = s.reduce(ExportOptionsAction.SelectResolution("2160p"))
        assertEquals("720p", s.resolution)                     // refused
    }

    @Test
    fun `a preset within the known bound is selectable`() {
        var s = ExportOptionsState().reduce(capabilities(4096))
        s = s.reduce(ExportOptionsAction.SelectResolution("2160p"))
        assertEquals("2160p", s.resolution)
    }

    @Test
    fun `while the gate is unknown every preset stays selectable`() {
        val s = ExportOptionsState().reduce(ExportOptionsAction.SelectResolution("2160p"))
        assertEquals("2160p", s.resolution)
    }

    // ───────────────────── FPS: Auto + the manual options ───────────────

    @Test
    fun `manual fps options mirror AutoFPS MANUAL_OPTIONS`() {
        assertEquals(AutoFPS.MANUAL_OPTIONS.map { it.toString() }, ExportOptionsState.MANUAL_FPS_OPTIONS)
    }

    @Test
    fun `manual fps selection sets the value`() {
        val s = ExportOptionsState().reduce(ExportOptionsAction.SelectFps("24"))
        assertEquals("24", s.fps)
    }

    @Test
    fun `fps values outside the manual options are ignored`() {
        assertEquals(
            ExportOptionsState.FPS_AUTO,
            ExportOptionsState().reduce(ExportOptionsAction.SelectFps("48")).fps,
        )
        assertEquals(
            ExportOptionsState.FPS_AUTO,
            ExportOptionsState().reduce(ExportOptionsAction.SelectFps("0")).fps,
        )
    }

    @Test
    fun `auto fps selection returns to Auto`() {
        val s = ExportOptionsState()
            .reduce(ExportOptionsAction.SelectFps("60"))
            .reduce(ExportOptionsAction.SelectFps(ExportOptionsState.FPS_AUTO))
        assertEquals(ExportOptionsState.FPS_AUTO, s.fps)
    }

    // ───────────────────────── Quality / codec / format ─────────────────

    @Test
    fun `all four quality presets are selectable`() {
        val labels = listOf("Low", "Medium", "High", "Maximum")
        assertEquals(labels, ExportOptionsState.QUALITY_LABELS)
        var s = ExportOptionsState()
        labels.forEach { label ->
            s = s.reduce(ExportOptionsAction.SelectQuality(label))
            assertEquals(label, s.quality)
        }
    }

    @Test
    fun `unknown quality labels are ignored`() {
        assertEquals(
            "Medium",
            ExportOptionsState().reduce(ExportOptionsAction.SelectQuality("Ultra")).quality,
        )
    }

    @Test
    fun `h264 is always selectable`() {
        val s = ExportOptionsState().reduce(ExportOptionsAction.SelectCodec("H.264"))
        assertEquals("H.264", s.codec)
    }

    @Test
    fun `h265 is refused without a hardware HEVC encoder`() {
        // Unknown gate (not probed yet): HEVC is not offered either.
        assertEquals(
            "H.264",
            ExportOptionsState().reduce(ExportOptionsAction.SelectCodec("H.265")).codec,
        )
        // Probed and absent:
        val refused = ExportOptionsState()
            .reduce(capabilities(4096, hevc = false))
            .reduce(ExportOptionsAction.SelectCodec("H.265"))
        assertEquals("H.264", refused.codec)
    }

    @Test
    fun `h265 is selectable once the gate confirms the encoder`() {
        val s = ExportOptionsState()
            .reduce(capabilities(4096, hevc = true))
            .reduce(ExportOptionsAction.SelectCodec("H.265"))
        assertEquals("H.265", s.codec)
    }

    @Test
    fun `format selection switches mp4 and wav`() {
        val wav = ExportOptionsState().reduce(ExportOptionsAction.SelectFormat("WAV"))
        assertEquals("WAV", wav.audioFormat)
        assertTrue(wav.toSettings().audioOnly)
        val mp4 = wav.reduce(ExportOptionsAction.SelectFormat("MP4"))
        assertEquals("MP4", mp4.audioFormat)
        assertFalse(mp4.toSettings().audioOnly)
    }

    @Test
    fun `unknown format labels are ignored`() {
        assertEquals(
            "MP4",
            ExportOptionsState().reduce(ExportOptionsAction.SelectFormat("AVI")).audioFormat,
        )
    }

    // ─────────────────── CapabilitiesLoaded coercion ────────────────────

    @Test
    fun `a 2160p choice snaps down when caps arrive below it`() {
        // 4K chosen while the gate was unknown; the device caps at 1080p-class.
        val s = ExportOptionsState()
            .reduce(ExportOptionsAction.SelectResolution("2160p"))
            .reduce(capabilities(1920, hevc = true))
        assertEquals("1080p", s.resolution)                    // largest preset that fits
    }

    @Test
    fun `a preset that fits the arriving caps is kept`() {
        val s = ExportOptionsState()
            .reduce(ExportOptionsAction.SelectResolution("1080p"))
            .reduce(capabilities(3840, hevc = false))
        assertEquals("1080p", s.resolution)
    }

    @Test
    fun `an h265 choice falls back to h264 when no HEVC encoder exists`() {
        val s = ExportOptionsState()
            .reduce(capabilities(4096, hevc = true))
            .reduce(ExportOptionsAction.SelectCodec("H.265"))
            .reduce(capabilities(4096, hevc = false))
        assertEquals("H.264", s.codec)
    }

    @Test
    fun `capabilities never coerce a custom size — Start guards it instead`() {
        val s = ExportOptionsState()
            .reduce(ExportOptionsAction.SelectResolution(ExportOptionsState.CUSTOM))
            .reduce(capabilities(1080))
        assertEquals(ExportOptionsState.CUSTOM, s.resolution)
        assertEquals("640", s.customWidth)
        assertEquals("360", s.customHeight)
    }

    // ─────────────────────── Custom entry + aspect lock ─────────────────

    @Test
    fun `an absurd custom size is bounded instead of overflowing`() {
        // 2147483647 * 9 would wrap in 32-bit math and print a negative or tiny height.
        val s = ExportOptionsState()
            .reduce(ExportOptionsAction.SetCustomWidth("2147483647"))   // 16:9, locked
        assertEquals("2147483647", s.customWidth)
        assertEquals("16384", s.customHeight)
        val t = ExportOptionsState()
            .reduce(ExportOptionsAction.SetCustomHeight("2147483647"))
        assertEquals("16384", t.customWidth)
        assertEquals("2147483647", t.customHeight)
    }

    @Test
    fun `typing a width follows the aspect when locked`() {
        val s = ExportOptionsState()
            .reduce(ExportOptionsAction.SetCustomWidth("1280"))   // 16:9, locked
        assertEquals("1280", s.customWidth)
        assertEquals("720", s.customHeight)
    }

    @Test
    fun `typing a height follows the aspect when locked`() {
        val s = ExportOptionsState()
            .reduce(ExportOptionsAction.SetCustomHeight("720"))    // 16:9, locked
        assertEquals("1280", s.customWidth)
        assertEquals("720", s.customHeight)
    }

    @Test
    fun `free aspect keeps values verbatim`() {
        val s = ExportOptionsState()
            .reduce(ExportOptionsAction.ToggleAspectLock)
            .reduce(ExportOptionsAction.SetCustomWidth("1280"))
        assertEquals("1280", s.customWidth)
        assertEquals("360", s.customHeight)
    }

    @Test
    fun `non numeric input passes through untouched`() {
        val s = ExportOptionsState()
            .reduce(ExportOptionsAction.SetCustomWidth("64a"))
        assertEquals("64a", s.customWidth)
        assertEquals("360", s.customHeight)
    }

    @Test
    fun `aspect following keeps dimensions even`() {
        val s = ExportOptionsState()
            .reduce(ExportOptionsAction.SetCustomWidth("641"))    // evened height
        assertEquals("641", s.customWidth)
        assertEquals("360", s.customHeight)                        // even(641*9/16)=360
        // Only the DERIVED dimension is evened; the typed width stays 641. Hardware H.264/HEVC
        // encoders need even dimensions on BOTH axes, so toSettings()/customValid() must even or
        // reject an odd typed value before export — verify in ExportSettings (open question).
    }

    @Test
    fun `selecting an aspect updates the active ratio`() {
        val s = ExportOptionsState()
            .reduce(ExportOptionsAction.SelectAspect("9:16"))
            .reduce(ExportOptionsAction.SetCustomWidth("720"))
        assertEquals("9:16", s.activeAspect)
        assertEquals("1280", s.customHeight)                       // 720*16/9
    }

    // ───────────────────────── toSettings wiring ────────────────────────

    @Test
    fun `quick defaults build the expected ExportSettings`() {
        val settings = ExportOptionsState().toSettings()
        assertEquals(720, settings.shortSidePx)
        assertEquals(ExportSettings.FpsMode.AUTO, settings.fpsMode)
        assertEquals(ExportSettings.Quality.MEDIUM, settings.quality)
        assertEquals(ExportSettings.VideoCodec.H264, settings.codec)
        assertFalse(settings.audioOnly)
    }

    @Test
    fun `export defaults have one source of truth`() {
        val defaults = ExportSettings()
        val quick = ExportOptionsState().toSettings()
        assertEquals(ExportSettings.DEFAULT_SHORT_SIDE, defaults.shortSidePx)
        assertEquals(ExportSettings.DEFAULT_QUALITY, defaults.quality)
        assertEquals(defaults.shortSidePx, quick.shortSidePx)
        assertEquals(defaults.quality, quick.quality)
        assertEquals(defaults.fpsMode, quick.fpsMode)
    }

    @Test
    fun `a preset selection never carries leftover custom dimensions`() {
        val s = ExportOptionsState()
            .reduce(ExportOptionsAction.SelectResolution("720p"))
        assertEquals("640", s.customWidth)                        // leftover in the state
        assertEquals(1280 to 720, s.toSettings().outputSize(1920, 1080))
        assertNull(s.toSettings().customWidth)
        assertNull(s.toSettings().customHeight)
    }

    @Test
    fun `a custom selection carries its exact dimensions`() {
        val s = ExportOptionsState()
            .reduce(ExportOptionsAction.SelectResolution(ExportOptionsState.CUSTOM))
            .reduce(ExportOptionsAction.ToggleAspectLock)          // free the ratio
            .reduce(ExportOptionsAction.SetCustomWidth("1024"))
            .reduce(ExportOptionsAction.SetCustomHeight("768"))
        val settings = s.toSettings()
        assertEquals(1024, settings.customWidth)
        assertEquals(768, settings.customHeight)
        assertEquals(1024 to 768, settings.outputSize(1920, 1080))
    }

    @Test
    fun `manual fps becomes MANUAL with the value, auto stays AUTO`() {
        val manual = ExportOptionsState()
            .reduce(ExportOptionsAction.SelectFps("24"))
            .toSettings()
        assertEquals(ExportSettings.FpsMode.MANUAL, manual.fpsMode)
        assertEquals(24, manual.fps)
        assertEquals(Fps.of(24), manual.effectiveFps)

        assertEquals(ExportSettings.FpsMode.AUTO, ExportOptionsState().toSettings().fpsMode)
    }

    // ───────────────────────── fromSettings restore ──────────────────────

    @Test
    fun `fromSettings restores every choice including custom and wav`() {
        val last = ExportSettings(
            shortSidePx = 480,
            fps = 25,
            fpsMode = ExportSettings.FpsMode.MANUAL,
            quality = ExportSettings.Quality.LOW,
            codec = ExportSettings.VideoCodec.H265,
            audioOnly = true,
            customWidth = 1000,
            customHeight = 700,
        )
        val s = ExportOptionsState.fromSettings(last)
        assertEquals(ExportOptionsState.CUSTOM, s.resolution)
        assertEquals("1000", s.customWidth)
        assertEquals("700", s.customHeight)
        assertEquals("25", s.fps)
        assertEquals("Low", s.quality)
        assertEquals("H.265", s.codec)
        assertEquals("WAV", s.audioFormat)
    }

    @Test
    fun `fromSettings restores a preset label from the short side`() {
        val s = ExportOptionsState.fromSettings(ExportSettings(shortSidePx = 1080))
        assertEquals("1080p", s.resolution)
    }

    @Test
    fun `fromSettings null yields the quick defaults`() {
        val s = ExportOptionsState.fromSettings(null)
        assertEquals(ExportOptionsState(), s)
        assertFalse(s.advanced)
    }

    // ───────────────────────── Gate projections ─────────────────────────

    @Test
    fun `preset availability follows the scalar encoder bound`() {
        val s = ExportOptionsState().reduce(capabilities(1920))
        assertTrue(s.presetAvailable(ResolutionPresets.byLabel("720p")!!))
        assertTrue(s.presetAvailable(ResolutionPresets.byLabel("1080p")!!))
        assertFalse(s.presetAvailable(ResolutionPresets.byLabel("1440p")!!))
        assertFalse(s.presetAvailable(ResolutionPresets.byLabel("2160p")!!))
    }

    @Test
    fun `preset availability uses the real canvas shape`() {
        val square = ExportOptionsState()
            .reduce(capabilities(1920))
            .reduce(ExportOptionsAction.CanvasLoaded(1080, 1080))
        assertTrue(square.presetAvailable(ResolutionPresets.byLabel("1440p")!!))

        val wide = ExportOptionsState()
            .reduce(capabilities(1920))
            .reduce(ExportOptionsAction.CanvasLoaded(2520, 1080))
        assertFalse(wide.presetAvailable(ResolutionPresets.byLabel("1080p")!!))
    }

    @Test
    fun `canvas arriving late snaps an oversized selection down`() {
        val s = ExportOptionsState()
            .reduce(capabilities(1920))
            .reduce(ExportOptionsAction.SelectResolution("1080p"))
            .reduce(ExportOptionsAction.CanvasLoaded(2520, 1080))
        assertEquals("720p", s.resolution)
    }

    @Test
    fun `unknown gate offers every preset`() {
        val s = ExportOptionsState()
        assertTrue(s.presetAvailable(ResolutionPresets.byLabel("2160p")!!))
    }

    @Test
    fun `hevc availability mirrors the gate`() {
        assertFalse(ExportOptionsState().hevcAvailable())
        assertTrue(
            ExportOptionsState().reduce(capabilities(4096, hevc = true)).hevcAvailable(),
        )
    }

    @Test
    fun `unknown bound stays open - a codec with no limits of its own is never coerced`() {
        // H.265 selected but no HEVC bound of its own known (hevcSupported=true,
        // hevcMaxEncodePx=null): a 2160p preset stays — no fabricated default, no
        // AVC-borrowed bound coerces the HEVC selection down.
        var s = ExportOptionsState()
            .reduce(
                ExportOptionsAction.CapabilitiesLoaded(
                    ExportDeviceGate(maxEncodePx = 1920, hevcSupported = true),
                ),
            )
            .reduce(ExportOptionsAction.SelectCodec("H.265"))
            .reduce(ExportOptionsAction.SelectResolution("2160p"))
        assertEquals("H.265", s.codec)
        assertEquals("2160p", s.resolution)
        assertTrue(s.presetAvailable(ResolutionPresets.byLabel("2160p")!!))
    }

    // ─────────────────── canStart / startProblem gating ─────────────────

    @Test
    fun `valid custom size can start`() {
        val s = ExportOptionsState()
            .reduce(ExportOptionsAction.SelectResolution(ExportOptionsState.CUSTOM))
            .reduce(ExportOptionsAction.SetCustomWidth("1024"))
            .reduce(ExportOptionsAction.SetCustomHeight("768"))
        assertTrue(s.canStart(canvas.first, canvas.second))
        assertNull(s.startProblem(canvas.first, canvas.second))
    }

    @Test
    fun `invalid custom size blocks Start`() {
        val s = ExportOptionsState()
            .reduce(ExportOptionsAction.SelectResolution(ExportOptionsState.CUSTOM))
            .reduce(ExportOptionsAction.SetCustomWidth("10"))      // < 16
        assertFalse(s.customValid())
        assertFalse(s.canStart(canvas.first, canvas.second))
    }

    @Test
    fun `a custom size beyond the encoder bound blocks Start with the problem text`() {
        val s = ExportOptionsState()
            .reduce(capabilities(1920))
            .reduce(ExportOptionsAction.SelectResolution(ExportOptionsState.CUSTOM))
            .reduce(ExportOptionsAction.ToggleAspectLock)
            .reduce(ExportOptionsAction.SetCustomWidth("4096"))
            .reduce(ExportOptionsAction.SetCustomHeight("2160"))
        assertFalse(s.canStart(canvas.first, canvas.second))
        assertTrue(s.startProblem(canvas.first, canvas.second)!!.contains("exceeds"))
    }

    @Test
    fun `a 4K preset on a 1080-class gate blocks Start with the problem text`() {
        // Only reachable by restoring an old selection; the coercion usually
        // snapped it down first — belt and braces for the Start button.
        val s = ExportOptionsState(
            resolution = "2160p",
            gate = gate(1080),
        )
        assertFalse(s.canStart(canvas.first, canvas.second))
        assertTrue(s.startProblem(canvas.first, canvas.second)!!.contains("exceeds"))
    }

    @Test
    fun `start is not size-blocked while the gate or canvas is unknown`() {
        val unknown = ExportOptionsState().reduce(
            ExportOptionsAction.SelectResolution("2160p"),
        )
        assertTrue(unknown.canStart(canvas.first, canvas.second))   // gate unknown
        val knownNoCanvas = unknown.reduce(capabilities(1080))
        assertTrue(knownNoCanvas.canStart(null, null))               // canvas unknown
        assertNull(knownNoCanvas.startProblem(null, null))
    }

    @Test
    fun `wav audio-only custom sizes are never size-blocked`() {
        // The audio-only path renders no video at all.
        val s = ExportOptionsState()
            .reduce(capabilities(1080))
            .reduce(ExportOptionsAction.SelectResolution(ExportOptionsState.CUSTOM))
            .reduce(ExportOptionsAction.ToggleAspectLock)
            .reduce(ExportOptionsAction.SetCustomWidth("4096"))
            .reduce(ExportOptionsAction.SetCustomHeight("2160"))
            .reduce(ExportOptionsAction.SelectFormat("WAV"))
        assertTrue(s.canStart(canvas.first, canvas.second))
    }

    // ───────────────────────── Advisories + estimate ─────────────────────

    @Test
    fun `a small quick export has no advisories`() {
        // 720p/Medium/30fps for 10 s: tiny, light, short.
        val advisories = ExportOptionsState()
            .advisories(canvas.first, canvas.second, 10_000_000L)
        assertTrue(advisories.isEmpty())
    }

    @Test
    fun `a 4K maximum long export warns large and heavy`() {
        val s = ExportOptionsState()
            .reduce(ExportOptionsAction.SelectResolution("2160p"))
            .reduce(ExportOptionsAction.SelectQuality("Maximum"))
        // 120 s at ~40 Mbps (+128 kbps audio) ≈ 600 MB ≥ 512 MB; pixel rate
        // 3840×2160×30 ≈ 249 Mpx/s ≥ 100 Mpx/s.
        val advisories = s.advisories(canvas.first, canvas.second, 120_000_000L)
        assertTrue(ExportAdvisory.LARGE_FILE in advisories)
        assertTrue(ExportAdvisory.HEAVY_ENCODE in advisories)
        assertFalse(ExportAdvisory.LONG_TIMELINE in advisories)     // 120 s < 600 s
    }

    @Test
    fun `a long project warns long even for a light export`() {
        val advisories = ExportOptionsState()
            .advisories(canvas.first, canvas.second, 601_000_000L)
        assertEquals(listOf(ExportAdvisory.LONG_TIMELINE), advisories)
    }

    @Test
    fun `1080p at 60fps is heavy, 1080p at 30fps is not`() {
        val heavy = ExportOptionsState()
            .reduce(ExportOptionsAction.SelectResolution("1080p"))
            .reduce(ExportOptionsAction.SelectFps("60"))
            .advisories(canvas.first, canvas.second, 10_000_000L)
        assertTrue(ExportAdvisory.HEAVY_ENCODE in heavy)
        val light = ExportOptionsState()
            .reduce(ExportOptionsAction.SelectResolution("1080p"))
            .advisories(canvas.first, canvas.second, 10_000_000L)
        assertFalse(ExportAdvisory.HEAVY_ENCODE in light)
    }

    @Test
    fun `wav exports never warn about encoder heat`() {
        val s = ExportOptionsState().reduce(ExportOptionsAction.SelectFormat("WAV"))
        val advisories = s.advisories(canvas.first, canvas.second, 10_000_000L)
        assertFalse(ExportAdvisory.HEAVY_ENCODE in advisories)
    }

    @Test
    fun `estimated size matches the settings estimator`() {
        val s = ExportOptionsState().reduce(ExportOptionsAction.SelectFps("60"))
        assertEquals(
            s.toSettings().estimatedSizeBytes(canvas.first, canvas.second, 30_000_000L),
            s.estimatedSizeBytes(canvas.first, canvas.second, 30_000_000L),
        )
        assertTrue(s.estimatedSizeBytes(canvas.first, canvas.second, 30_000_000L) > 0)
    }

    @Test
    fun `estimate uses the fallback canvas while the project loads`() {
        // 1920×1080 fallback keeps the estimate honest (16:9) instead of zero.
        val bytes = ExportOptionsState().estimatedSizeBytes(null, null, 10_000_000L)
        assertTrue(bytes > 0)
    }

    // ─────────────────────────── Reducer purity ──────────────────────────

    @Test
    fun `reduce never mutates the receiver`() {
        val original = ExportOptionsState()
        original.reduce(ExportOptionsAction.ToggleAdvanced)
        original.reduce(ExportOptionsAction.SelectResolution("2160p"))
        original.reduce(ExportOptionsAction.SelectFps("60"))
        original.reduce(ExportOptionsAction.SelectQuality("Maximum"))
        original.reduce(ExportOptionsAction.SelectCodec("H.265"))
        original.reduce(ExportOptionsAction.SelectFormat("WAV"))
        original.reduce(capabilities(4096, hevc = true))
        assertEquals(ExportOptionsState(), original)
    }
}
