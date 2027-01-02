package app.clipforge.media.rendering.gl

import app.clipforge.core.model.export.ExportSettings
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.MediaSources
import app.clipforge.core.model.project.ProjectMetadata
import app.clipforge.core.model.project.Timeline
import app.clipforge.core.model.project.VideoClip
import app.clipforge.core.model.project.VideoSource
import app.clipforge.core.model.project.VideoTrack
import app.clipforge.media.export.CodecCapabilityInspector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ClipForge 3.2 Phase 2: the configuration half of the GL export decides alone whether an export
 * can start, before any audio is rendered.
 */
class ExportPreparationTest {

    /**
     * No encoder on the list: the inspector falls back to 16-pixel alignment and no size limits.
     */
    private val codecs = CodecCapabilityInspector(codecInfos = { emptyList() })

    private fun source(id: String) =
        VideoSource(
            id = id,
            uri = "content://app.clipforge.test/$id",
            displayName = "$id.mp4",
            durationUs = 2_000_000L,
            width = 1280,
            height = 720,
            fps = 30.0,
            mimeType = "video/mp4",
        )

    private fun clip(ref: String) =
        VideoClip(id = "c-$ref", trackId = "t1", sourceRef = ref, sourceOutUs = 2_000_000L)

    private fun project(sources: List<VideoSource>, clips: List<VideoClip>) =
        EditorProject(
            metadata =
                ProjectMetadata(projectId = "p1", name = "p", createdAt = 1L, updatedAt = 1L),
            mediaSources = MediaSources(videos = sources),
            timeline = Timeline(videoTracks = listOf(VideoTrack(id = "t1", clips = clips))),
        )

    @Test
    fun `an empty timeline is refused`() {
        val result =
            ExportPreparation.prepare(project(emptyList(), emptyList()), ExportSettings(), codecs)
        assertEquals(ExportPreparation.Refused("Nothing on the timeline to export."), result)
    }

    @Test
    fun `a clip whose source is missing is refused by source id`() {
        val result =
            ExportPreparation.prepare(
                project(emptyList(), listOf(clip("gone"))),
                ExportSettings(),
                codecs,
            )
        val refusal = result as ExportPreparation.Refused
        assertTrue(refusal.reason, refusal.reason.startsWith("Missing media source(s): gone."))
    }

    @Test
    fun `a ready preparation carries the plan, the duration and a codec-aligned size`() {
        val result =
            ExportPreparation.prepare(
                project(listOf(source("a")), listOf(clip("a"))),
                ExportSettings(),
                codecs,
            )
        val ready = result as ExportPreparation.Ready
        assertTrue(ready.export.plan.segments.isNotEmpty())
        assertEquals(2_000_000L, ready.export.durationUs)
        assertTrue(ready.export.alignedWidth >= ready.export.width)
        assertTrue(ready.export.alignedHeight >= ready.export.height)
        assertEquals(
            "width follows the 16-pixel fallback alignment",
            0,
            ready.export.alignedWidth % 16,
        )
        assertEquals(
            "height follows the 16-pixel fallback alignment",
            0,
            ready.export.alignedHeight % 16,
        )
    }
}
