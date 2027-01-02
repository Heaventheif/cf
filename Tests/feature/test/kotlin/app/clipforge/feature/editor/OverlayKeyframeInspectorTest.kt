package app.clipforge.feature.editor

import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.ImageSource
import app.clipforge.core.model.project.Keyframe
import app.clipforge.core.model.project.MediaSources
import app.clipforge.core.model.project.OverlayClip
import app.clipforge.core.model.project.OverlayTrack
import app.clipforge.core.model.project.ProjectMetadata
import app.clipforge.core.model.project.Timeline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ClipForge 3.2 "PiP animation": the editor's read models expose a PiP image's transform keyframes
 * — the keyframes panel, the diamonds on the timeline clip and the on-canvas handles all follow the
 * animated position. Written during the 3.2 roadmap; execution is deferred to the verification
 * phase.
 */
class OverlayKeyframeInspectorTest {

    private val inspector = TimelineSelectionInspector()

    /** The same 4 s slide as the render tests, stored out of order on purpose. */
    private val slide =
        listOf(
            Keyframe(Keyframe.KeyframeProperty.POSITION_X, 4_000_000L, 0.8),
            Keyframe(Keyframe.KeyframeProperty.POSITION_X, 0L, 0.2),
        )

    /** A 5 s PiP image that starts 1 s into the timeline. */
    private val pip =
        OverlayClip(
            id = "pip",
            trackId = "ov",
            sourceRef = "logo",
            sourceInUs = 0L,
            sourceOutUs = 5_000_000L,
            timelineStartUs = 1_000_000L,
            keyframes = slide,
        )

    private val project =
        EditorProject(
            metadata =
                ProjectMetadata(projectId = "p1", name = "n", createdAt = 1L, updatedAt = 1L),
            mediaSources =
                MediaSources(
                    images =
                        listOf(
                            ImageSource(
                                id = "logo",
                                uri = "content://img/logo",
                                displayName = "logo.png",
                                width = 200,
                                height = 100,
                            )
                        )
                ),
            timeline =
                Timeline(overlayTracks = listOf(OverlayTrack(id = "ov", clips = listOf(pip)))),
        )

    @Test
    fun `keyframesOf lists a PiP image's keyframes time-sorted`() {
        assertEquals(listOf(0L, 4_000_000L), inspector.keyframesOf(pip).map { it.timeUs })
        assertTrue(inspector.keyframesOf(pip.copy(keyframes = null)).isEmpty())
    }

    @Test
    fun `sampledTransform follows the PiP curve at the playhead`() {
        val atStart = requireNotNull(inspector.sampledTransform(pip, 1_000_000L))
        val middle = requireNotNull(inspector.sampledTransform(pip, 3_000_000L))
        val afterEnd = requireNotNull(inspector.sampledTransform(pip, 9_000_000L))
        assertEquals(0.2f, atStart.positionX, 1e-6f)
        assertEquals(0.5f, middle.positionX, 1e-6f)
        assertEquals(0.8f, afterEnd.positionX, 1e-6f)
        // Properties without keyframes keep the static transform.
        assertEquals(1f, middle.scale, 0f)
        assertEquals(0.5f, middle.positionY, 0f)
    }

    @Test
    fun `the timeline clip lists its keyframe times for the diamonds`() {
        val ui = inspector.clipUis(project, "pip").single { it.id == "pip" }
        assertEquals("overlay", ui.kind)
        assertEquals(listOf(0L, 4_000_000L), ui.keyframeTimesUs)
    }

    @Test
    fun `the on-canvas handles follow the animated PiP image`() {
        val atStart = requireNotNull(transformUiFor(project, "pip", 1_000_000L))
        val atEnd = requireNotNull(transformUiFor(project, "pip", 5_000_000L))
        assertEquals(0.2f, atStart.positionX, 1e-6f)
        assertEquals(0.8f, atEnd.positionX, 1e-6f)
        assertEquals(2f, atStart.sourceAspect, 1e-6f)
    }
}
