package app.clipforge.media.export

import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.ProjectMetadata
import app.clipforge.core.model.project.Timeline
import app.clipforge.core.model.project.VideoTrack
import app.clipforge.core.model.serialization.TestProjects
import app.clipforge.core.model.probe.DeviceCapabilities
import app.clipforge.core.model.probe.ProbeResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import app.clipforge.core.model.export.ExportSettings

/**
 * The pre-flight stage (ported from ExportPlannerTest: the useful cases survive; the Path enum
 * and the dead NativeTrimPipeline decision are gone — routing belongs to ExportBackendRouter
 * and has its own tests).
 */
class ExportPreFlightTest {

    private val caps = DeviceCapabilities(
        hardwareDecoderMimeTypes = setOf("video/avc", "video/hevc"),
        hardwareEncoderMimeTypes = setOf("video/avc"),
        maxHardwareEncodeWidth = 3840,
        maxHardwareEncodeHeight = 2160,
    )

    private fun probe(uri: String = "content://media/1", supported: Boolean = true) = ProbeResult(
        uri = uri, durationUs = 10_000_000, width = 1920, height = 1080, fps = 30.0,
        videoMimeType = if (supported) "video/avc" else null,
        audioMimeType = null, rotationDegrees = 0, bitrate = 8_000_000,
        hasAudio = false, fileBytes = 1_000_000,
        unsupportedReason = if (supported) null else "No audio or video track found in this file.",
    )

    private fun check(
        project: EditorProject,
        probes: Map<String, ProbeResult> = emptyMap(),
        settings: ExportSettings = ExportSettings(),
        freeBytes: Long = Long.MAX_VALUE,
    ) = ExportPreFlight.check(project, probes, caps, settings, freeBytes)

    @Test
    fun `single clip is ready with routing and duration`() {
        val verdict = check(TestProjects.sampleProject())
        assertTrue(verdict is app.clipforge.media.api.ExportPreflightResult.Ready)
        val ready = verdict as app.clipforge.media.api.ExportPreflightResult.Ready
        assertEquals(10_000_000L, ready.expectedDurationUs)
        assertEquals(app.clipforge.media.api.ExportBackendKind.TRANSFORMER, ready.routing.backend)
        assertEquals(1, ready.renderPlan.segments.size)
    }

    @Test
    fun `empty project fails with the old planner message`() {
        val verdict = check(TestProjects.sampleProject().copy(timeline = Timeline()))
        assertTrue(verdict is app.clipforge.media.api.ExportPreflightResult.Failed)
        assertEquals("Project has no clips on the timeline.", (verdict as app.clipforge.media.api.ExportPreflightResult.Failed).reason)
    }

    @Test
    fun `unsupported source blocks with the old planner message`() {
        val verdict = check(
            TestProjects.sampleProject(),
            probes = mapOf("src-1" to probe(supported = false)),
        )
        assertTrue(verdict is app.clipforge.media.api.ExportPreflightResult.Failed)
        assertEquals(
            "Export cannot start until unsupported media is removed or re-linked.",
            (verdict as app.clipforge.media.api.ExportPreflightResult.Failed).reason,
        )
    }

    @Test
    fun `missing source ref is refused by name`() {
        val base = TestProjects.sampleProject()
        val ghost = base.timeline.videoTracks[0].clips[0].copy(sourceRef = "ghost")
        val project = base.copy(
            timeline = base.timeline.copy(
                videoTracks = listOf(VideoTrack(id = "track-1", clips = listOf(ghost))),
            ),
        )
        val verdict = check(project)
        assertTrue(verdict is app.clipforge.media.api.ExportPreflightResult.Failed)
        assertTrue((verdict as app.clipforge.media.api.ExportPreflightResult.Failed).reason.contains("ghost"))
    }

    @Test
    fun `no encoder hardware warning is carried in routing warnings`() {
        val weakCaps = caps.copy(hardwareEncoderMimeTypes = emptySet())
        val verdict = ExportPreFlight.check(TestProjects.sampleProject(), emptyMap(), weakCaps)
        val ready = verdict as app.clipforge.media.api.ExportPreflightResult.Ready
        assertTrue(ready.routing.warnings.any { it.contains("software encoding") })
    }

    @Test
    fun `storage floor fails before encoding starts`() {
        val verdict = check(TestProjects.sampleProject(), freeBytes = 1L)
        assertEquals("Not enough storage space to export.", (verdict as app.clipforge.media.api.ExportPreflightResult.Failed).reason)
        assertEquals(200L * 1024 * 1024, ExportPreFlight.MIN_FREE_BYTES)
    }

    @Test
    fun `audio-only export skips the video gates`() {
        // Broken video refs + no storage would both fail a video export —
        // the WAV path runs no video pipeline, so the pre-flight is READY.
        val base = TestProjects.sampleProject()
        val ghost = base.timeline.videoTracks[0].clips[0].copy(sourceRef = "ghost")
        val project = base.copy(
            timeline = base.timeline.copy(
                videoTracks = listOf(VideoTrack(id = "track-1", clips = listOf(ghost))),
            ),
        )
        val verdict = check(project, settings = ExportSettings(audioOnly = true), freeBytes = 0L)
        assertTrue(verdict is app.clipforge.media.api.ExportPreflightResult.Ready)
    }

    @Test
    fun `text-only project fails at the render-plan gate not the empty gate`() {
        val project = EditorProject(
            metadata = ProjectMetadata("p1", "T", 0L, 0L),
            timeline = Timeline(),
        ).let { p ->
            p.copy(
                timeline = p.timeline.copy(
                    textTracks = listOf(
                        app.clipforge.core.model.project.TextTrack(
                            id = "text-1",
                            clips = listOf(
                                app.clipforge.core.model.project.TextClip(
                                    id = "t1", trackId = "text-1", sourceOutUs = 2_000_000L, text = "hi",
                                ),
                            ),
                        ),
                    ),
                ),
            )
        }
        val verdict = check(project)
        assertEquals("Nothing on the timeline to export.", (verdict as app.clipforge.media.api.ExportPreflightResult.Failed).reason)
    }

    @Test
    fun `multi-clip composition routes through GL when needed`() {
        val base = TestProjects.sampleProject()
        val clip2 = base.timeline.videoTracks[0].clips[0].copy(id = "clip-2", timelineStartUs = 0L)
        val stacked = base.copy(
            timeline = base.timeline.copy(
                videoTracks = listOf(
                    base.timeline.videoTracks[0],
                    VideoTrack(id = "track-2", clips = listOf(clip2)),
                ),
            ),
        )
        val verdict = check(stacked)
        val ready = verdict as app.clipforge.media.api.ExportPreflightResult.Ready
        assertEquals(app.clipforge.media.api.ExportBackendKind.GL_COMPOSITION, ready.routing.backend)
        assertTrue(ready.routing.forcedBy.any { it.contains("multiple visible video tracks") })
    }
}
