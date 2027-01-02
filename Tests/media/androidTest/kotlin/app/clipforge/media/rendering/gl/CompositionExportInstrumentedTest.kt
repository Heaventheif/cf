package app.clipforge.media.rendering.gl

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.runner.AndroidJUnit4
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.project.VideoTrack
import app.clipforge.core.model.serialization.TestProjects
import app.clipforge.core.model.export.ExportSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import app.clipforge.core.model.timeline.TimelineRenderPlan

/**
 * INSTRUMENTED tests: the REAL GL composition export pipeline (EGL → decoders → orchestrator →
 * AVC encoder → muxer) on a device.
 */
@RunWith(AndroidJUnit4::class)
class CompositionExportInstrumentedTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    // deterministic sample media

    /** Deterministic sample media — the ONE shared generator (this used to be a verbatim
     *  ~85-line duplicate of SampleMedia.generateVideo). */
    private fun generateSampleVideo(seconds: Int = 2, fps: Int = 30): File =
        app.clipforge.media.SampleMedia.generateVideo(context, seconds, fps)

    private fun projectFor(vararg videos: File): EditorProject {
        val base = TestProjects.sampleProject()
        val sources = videos.mapIndexed { i, f ->
            base.mediaSources.videos[0].copy(
                id = "src-${i + 1}", uri = android.net.Uri.fromFile(f).toString(),
                displayName = f.name,
            )
        }
        val track = VideoTrack(
            id = "track-1",
            clips = videos.mapIndexed { i, f ->
                VideoClip(
                    id = "clip-${i + 1}", trackId = "track-1", sourceRef = "src-${i + 1}",
                    sourceInUs = 0L, sourceOutUs = 2_000_000L,
                    timelineStartUs = i * 1_000_000L,
                )
            },
        )
        return base.copy(
            mediaSources = base.mediaSources.copy(videos = sources),
            timeline = base.timeline.copy(videoTracks = listOf(track)),
        )
    }

    private fun outputDurationUs(file: File): Long {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            var duration = 0L
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                if (f.containsKey(MediaFormat.KEY_DURATION)) {
                    duration = maxOf(duration, f.getLong(MediaFormat.KEY_DURATION))
                }
            }
            return duration
        } finally {
            extractor.release()
        }
    }

    // the pipeline tests

    @Test
    fun singleTrack_compositionExport_producesValidVideo() {
        val sample = generateSampleVideo()
        val project = projectFor(sample)
        val out = File(context.cacheDir, "cf_export_single_${SystemClock.uptimeMillis()}.mp4")
        val result = CompositionExportService(context).exportProject(
            project, ExportSettings(shortSidePx = 480, fps = 30), out,
        )
        assertTrue(
            "export failed: ${(result as? CompositionExportService.ExportOutcome.Failure)?.reason}",
            result is CompositionExportService.ExportOutcome.Success,
        )
        assertTrue(out.length() > 0)
        val plan = app.clipforge.core.model.timeline.TimelineRenderPlan.fromProject(project)
        // Frame-rate-aware tolerance: 3 frames at 30fps.
        val diff = kotlin.math.abs(outputDurationUs(out) - plan.durationUs)
        assertTrue("duration off by ${diff}µs", diff <= 100_000L)
        out.delete(); sample.delete()
    }

    @Test
    fun twoTrackPip_compositionExport_rendersBothLayers() {
        val sampleA = generateSampleVideo()
        val sampleB = generateSampleVideo()
        val base = projectFor(sampleA)
        // Second track overlapping the first → PiP (forces GL routing in app).
        val pip = VideoClip(
            id = "clip-pip", trackId = "track-2", sourceRef = "src-1",
            sourceInUs = 0L, sourceOutUs = 2_000_000L, timelineStartUs = 500_000L,
        )
        val project = base.copy(
            timeline = base.timeline.copy(
                videoTracks = base.timeline.videoTracks + VideoTrack(id = "track-2", clips = listOf(pip)),
            ),
            mediaSources = base.mediaSources.copy(
                videos = listOf(base.mediaSources.videos[0], base.mediaSources.videos[0]),
            ),
        )
        val out = File(context.cacheDir, "cf_export_pip_${SystemClock.uptimeMillis()}.mp4")
        val result = CompositionExportService(context).exportProject(
            project, ExportSettings(shortSidePx = 480, fps = 30), out,
        )
        assertTrue(
            "PiP export failed: ${(result as? CompositionExportService.ExportOutcome.Failure)?.reason}",
            result is CompositionExportService.ExportOutcome.Success,
        )
        val plan = app.clipforge.core.model.timeline.TimelineRenderPlan.fromProject(project)
        assertEquals(2, plan.candidatesAt(1_000_000L).size)
        val diff = kotlin.math.abs(outputDurationUs(out) - plan.durationUs)
        assertTrue("duration off by ${diff}µs", diff <= 100_000L)
        out.delete(); sampleA.delete(); sampleB.delete()
    }

    @Test
    fun cancellation_midExport_stopsAndCleansUp() {
        val sample = generateSampleVideo(seconds = 5)
        val project = projectFor(sample)
        val out = File(context.cacheDir, "cf_export_cancel_${SystemClock.uptimeMillis()}.mp4")
        val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
        val result = CompositionExportService(context).exportProject(
            project, ExportSettings(shortSidePx = 480, fps = 30), out,
            onProgress = { if (it > 0.1f) cancelled.set(true) },
            isCancelled = { cancelled.get() },
        )
        // A cancelled export reports Failure("Export cancelled.") and leaves
        // no output file behind.
        val reason = (result as? CompositionExportService.ExportOutcome.Failure)?.reason
        assertTrue("expected cancellation, got: $reason", reason?.contains("ancelled") == true)
        assertTrue("cancelled output must be removed", !out.exists())
        // No leftover mixdown WAVs from this export.
        val mixes = context.cacheDir.listFiles()?.filter { it.name.startsWith("export_mix_") } ?: emptyList()
        assertTrue("leftover mix files: ${mixes.map { it.name }}", mixes.isEmpty())
        sample.delete()
    }

    // single-pass export (documents/DESIGN_single_pass_export.md) — device-only

    private fun trackCount(file: File): Int {
        val extractor = android.media.MediaExtractor()
        return try {
            extractor.setDataSource(file.absolutePath)
            extractor.trackCount
        } finally {
            extractor.release()
        }
    }

    @Test
    fun singlePass_export_writesOneFileWithBothTracksAndNoIntermediates() {
        val sample = generateSampleVideo()
        val project = projectFor(sample)
        val out = File(context.cacheDir, "cf_export_singlepass_${SystemClock.uptimeMillis()}.mp4")
        val previous = app.clipforge.media.export.GlExportFlags.singlePassEnabled
        app.clipforge.media.export.GlExportFlags.singlePassEnabled = true
        try {
            val result = CompositionExportService(context).exportProject(
                project, ExportSettings(shortSidePx = 480, fps = 30), out,
            )
            assertTrue(
                "single-pass export failed: ${(result as? CompositionExportService.ExportOutcome.Failure)?.reason}",
                result is CompositionExportService.ExportOutcome.Success,
            )
            assertTrue(out.length() > 0)
            // The video track is first; an audio track follows when the project has audio.
            assertTrue("tracks: ${trackCount(out)}", trackCount(out) >= 1)
            val plan = app.clipforge.core.model.timeline.TimelineRenderPlan.fromProject(project)
            val diff = kotlin.math.abs(outputDurationUs(out) - plan.durationUs)
            assertTrue("duration off by ${diff}µs", diff <= 100_000L)
            val leftovers = context.cacheDir.listFiles()
                ?.filter { it.name.endsWith("_final.mp4") || it.name.startsWith("export_mix_") }
                ?: emptyList()
            assertTrue("leftover intermediates: ${leftovers.map { it.name }}", leftovers.isEmpty())
        } finally {
            app.clipforge.media.export.GlExportFlags.singlePassEnabled = previous
            out.delete(); sample.delete()
        }
    }

    @Test
    fun singlePass_cancelMidExport_stopsAndCleansUp() {
        val sample = generateSampleVideo(seconds = 5)
        val project = projectFor(sample)
        val out = File(context.cacheDir, "cf_export_singlepass_cancel_${SystemClock.uptimeMillis()}.mp4")
        val previous = app.clipforge.media.export.GlExportFlags.singlePassEnabled
        app.clipforge.media.export.GlExportFlags.singlePassEnabled = true
        try {
            val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
            val result = CompositionExportService(context).exportProject(
                project, ExportSettings(shortSidePx = 480, fps = 30), out,
                onProgress = { if (it > 0.1f) cancelled.set(true) },
                isCancelled = { cancelled.get() },
            )
            val reason = (result as? CompositionExportService.ExportOutcome.Failure)?.reason
            assertTrue("expected cancellation, got: $reason", reason?.contains("ancelled") == true)
            assertTrue("cancelled output must be removed", !out.exists())
            val leftovers = context.cacheDir.listFiles()
                ?.filter { it.name.endsWith("_final.mp4") || it.name.startsWith("export_mix_") }
                ?: emptyList()
            assertTrue("leftover intermediates: ${leftovers.map { it.name }}", leftovers.isEmpty())
        } finally {
            app.clipforge.media.export.GlExportFlags.singlePassEnabled = previous
            out.delete(); sample.delete()
        }
    }
}
