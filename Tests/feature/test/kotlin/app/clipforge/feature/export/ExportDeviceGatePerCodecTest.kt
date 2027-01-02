package app.clipforge.feature.export

import app.clipforge.core.model.export.ExportSettings
import app.clipforge.core.model.export.ResolutionPresets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Export screen's device gate is PER-CODEC and ORIENTATION-AGNOSTIC: on a 1920×1080-capped
 * H.264 encoder, 720p/1080p presets stay available in BOTH orientations, 1440p/2160p are
 * greyed, and an HEVC encoder's larger ceiling never loosens the H.264 gate.
 */
class ExportDeviceGatePerCodecTest {

    private val canvas16x9 = 1920 to 1080

    /** 1080p-capped AVC + 4K-capped HEVC — the per-MIME divergence case. */
    private fun mixedGate() = ExportDeviceGate(
        maxEncodePx = 1920,
        hevcMaxEncodePx = 3840,
        hevcSupported = true,
    )

    private fun withGate(gate: ExportDeviceGate) =
        ExportOptionsState().reduce(ExportOptionsAction.CapabilitiesLoaded(gate))

    // ───────────────────── presetAvailable per codec ─────────────────────

    @Test
    fun `1080p H264 preset available on a 1080p-capped encoder`() {
        val s = withGate(ExportDeviceGate(maxEncodePx = 1920))
        assertTrue(s.presetAvailable(ResolutionPresets.byLabel("720p")!!))
        assertTrue(s.presetAvailable(ResolutionPresets.byLabel("1080p")!!))
        assertFalse(s.presetAvailable(ResolutionPresets.byLabel("1440p")!!))
        assertFalse(s.presetAvailable(ResolutionPresets.byLabel("2160p")!!))
    }

    @Test
    fun `HEVC ceiling does not loosen the H264 preset gate`() {
        val s = withGate(mixedGate())
        // H.264 selected: 1440p stays unavailable even though HEVC reaches 4K.
        assertFalse(s.presetAvailable(ResolutionPresets.byLabel("1440p")!!))
    }

    @Test
    fun `H265 selection uses its own per-MIME bound`() {
        var s = withGate(mixedGate())
        s = s.reduce(ExportOptionsAction.SelectCodec("H.265"))
        assertTrue(s.presetAvailable(ResolutionPresets.byLabel("1440p")!!))
        assertTrue(s.presetAvailable(ResolutionPresets.byLabel("2160p")!!))
    }

    @Test
    fun `boundFor returns each codec's own bound, never the other codec's`() {
        assertEquals(1920, mixedGate().boundFor(ExportSettings.VideoCodec.H264))
        assertEquals(3840, mixedGate().boundFor(ExportSettings.VideoCodec.H265))
        // H.265 with NO bound of its own gates as UNKNOWN (null) — it must NOT silently
        // fall back to the H.264 bound (another codec's limit).
        assertNull(ExportDeviceGate(maxEncodePx = 1920).boundFor(ExportSettings.VideoCodec.H265))
        // And symmetrically, H.264 with no bound of its own gates as unknown:
        assertNull(ExportDeviceGate(hevcMaxEncodePx = 3840).boundFor(ExportSettings.VideoCodec.H264))
    }

    // ───────────────────── withCapabilities coercion stays per-MIME ─────────────────────

    @Test
    fun `capabilities coerce an over-bound preset down to the largest fitting one`() {
        var s = ExportOptionsState().reduce(
            ExportOptionsAction.CapabilitiesLoaded(ExportDeviceGate(maxEncodePx = 1920)),
        )
        s = s.reduce(ExportOptionsAction.SelectResolution("2160p"))
        // A beyond-bound selection is refused outright — the default 720p stays.
        assertEquals("720p", s.resolution)
    }

    @Test
    fun `switching to H265 reopens the larger presets`() {
        var s = withGate(mixedGate())
        assertEquals("720p", s.resolution)
        s = s.reduce(ExportOptionsAction.SelectResolution("1440p"))
        // 1440p is beyond the H264 bound — refused while H264 is selected.
        assertEquals("720p", s.resolution)
        s = s.reduce(ExportOptionsAction.SelectCodec("H.265"))
        s = s.reduce(ExportOptionsAction.SelectResolution("1440p"))
        // Under the HEVC bound it is selectable now.
        assertEquals("1440p", s.resolution)
    }

    // ───────────────────── canStart / startProblem: landscape AND portrait ─────────────────────

    @Test
    fun `720p and 1080p can start on a 1080p-capped encoder`() {
        val s = withGate(ExportDeviceGate(maxEncodePx = 1920))
        assertTrue(s.canStart(canvas16x9.first, canvas16x9.second))
        assertNull(s.startProblem(canvas16x9.first, canvas16x9.second))
    }

    @Test
    fun `portrait canvas also can start with 1080p output`() {
        val s = withGate(ExportDeviceGate(maxEncodePx = 1920))
        assertTrue(s.canStart(1080, 1920))
        assertNull(s.startProblem(1080, 1920))
    }

    @Test
    fun `1440p is refused at selection on a 1080p-capped encoder`() {
        // The chip is disabled and the reducer enforces it: a 1440p tap is a no-op.
        var s = withGate(ExportDeviceGate(maxEncodePx = 1920))
        s = s.reduce(ExportOptionsAction.SelectResolution("1440p"))
        assertEquals("720p", s.resolution)
        assertFalse(s.presetAvailable(ResolutionPresets.byLabel("1440p")!!))
        // What CAN be selected (1080p) still starts fine — the long-side gate.
        s = s.reduce(ExportOptionsAction.SelectResolution("1080p"))
        assertTrue(s.canStart(canvas16x9.first, canvas16x9.second))
    }

    @Test
    fun `custom 1440p size reports the honest start problem`() {
        // The custom entry bypasses preset chips — startProblem is the gate there.
        var s = withGate(ExportDeviceGate(maxEncodePx = 1920))
        s = s.reduce(ExportOptionsAction.SelectResolution(ExportOptionsState.CUSTOM))
        s = s.reduce(ExportOptionsAction.SetCustomWidth("2560"))
        s = s.reduce(ExportOptionsAction.SetCustomHeight("1440"))
        assertTrue(s.startProblem(canvas16x9.first, canvas16x9.second)!!.contains("exceeds"))
        assertFalse(s.canStart(canvas16x9.first, canvas16x9.second))
    }

    @Test
    fun `1440p CAN start under H265 on a 4K HEVC encoder`() {
        var s = withGate(mixedGate())
        s = s.reduce(ExportOptionsAction.SelectCodec("H.265"))
        s = s.reduce(ExportOptionsAction.SelectResolution("1440p"))
        assertNull(s.startProblem(canvas16x9.first, canvas16x9.second))
        assertTrue(s.canStart(canvas16x9.first, canvas16x9.second))
    }

    // ───────────────────── unknown gate stays open ─────────────────────

    @Test
    fun `unknown gate offers every preset and can start`() {
        val s = ExportOptionsState()
        assertTrue(s.presetAvailable(ResolutionPresets.byLabel("2160p")!!))
        assertTrue(s.canStart(canvas16x9.first, canvas16x9.second))
    }
}
