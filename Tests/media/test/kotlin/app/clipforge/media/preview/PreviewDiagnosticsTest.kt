package app.clipforge.media.preview

import app.clipforge.media.preview.core.PreviewTuning
import app.clipforge.media.preview.core.QualityGovernor
import app.clipforge.media.preview.core.TransportMachine
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 6: formatPreviewDiagnostics is a pure formatter for the same bug-report lines the
 * controller produced before the extraction.
 */
class PreviewDiagnosticsTest {

    private fun sample(entries: List<String> = emptyList()) = PreviewDiagnosticsSnapshot(
        state = TransportMachine.State.Paused(1_250_000L),
        positionUs = 1_250_000L,
        durationUs = 5_000_000L,
        clockPlaying = false,
        hardSnaps = 2,
        quality = QualityGovernor.Quality.HIGH,
        ceiling = QualityGovernor.Quality.FULL,
        deviceMaxInstances = 4,
        displayPeriodNanos = 16_666_667L,
        tuning = PreviewTuning.DEFAULT,
        editTimeMaxFps = 12,
        decoderHardCap = 4,
        totalPresented = 42L,
        totalDropped = 3L,
        audioUnderrunFrames = 7L,
        audioCappedCount = 1,
        decoderCount = entries.size,
        decoderEntries = entries,
        blocked = setOf("clip-bad"),
        failures = mapOf("clip-bad" to 3),
        refused = setOf("clip-refused"),
    )

    @Test
    fun `formatter keeps the clock quality tuning and audio lines`() {
        val text = formatPreviewDiagnostics(sample())
        val lines = text.lines().filter { it.isNotEmpty() }
        assertTrue(lines[0], lines[0].startsWith("state=${TransportMachine.State.Paused(1_250_000L)} pos=1250000us dur=5000000us"))
        assertTrue(lines[0], lines[0].endsWith("clockPlaying=false hardSnaps=2"))
        assertTrue(lines[1], lines[1].startsWith("quality=HIGH ceiling=FULL deviceMaxInstances=4"))
        assertTrue(lines[1], lines[1].endsWith("displayPeriod=16666us"))
        assertTrue(lines[2], lines[2].contains("editCap=12fps hardCap=4"))
        assertTrue(lines[3], lines[3] == "presented=42 dropped=3 audioUnderrunFrames=7 audioCapped=1")
    }

    @Test
    fun `formatter lists decoders and bookkeeping sets exactly`() {
        val text = formatPreviewDiagnostics(
            sample(entries = listOf("clip-1[open=true failed=false]", "clip-2[open=false failed=true]")),
        )
        assertTrue(text, text.contains("decoders=2: clip-1[open=true failed=false], clip-2[open=false failed=true]"))
        assertTrue(text, text.contains("blocked=[clip-bad] failures={clip-bad=3} refused=[clip-refused]"))
    }
}
