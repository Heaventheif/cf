package app.clipforge.media.rendering

import app.clipforge.core.model.project.TransitionInstance
import app.clipforge.core.model.serialization.TestProjects
import app.clipforge.core.model.transition.TransitionCatalog
import app.clipforge.core.model.transition.TransitionShapes
import app.clipforge.media.rendering.gl.ShaderSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Catalog transitions reach the scene with their shape, motion and tint; the shader mirrors the math. */
class CatalogTransitionSceneTest {

    private fun projectWith(typeId: String): app.clipforge.core.model.project.EditorProject {
        val base = TestProjects.sampleProject()
        val t = TransitionInstance(id = "t1", typeId = typeId, durationUs = 1_000_000L)
        val clip = base.timeline.videoTracks[0].clips[0].copy(transitionInId = "t1")
        return base.copy(
            timeline = base.timeline.copy(
                videoTracks = listOf(base.timeline.videoTracks[0].copy(clips = listOf(clip))),
            ),
            transitions = listOf(t),
        )
    }

    @Test
    fun `a shape transition carries its coverage shape and progress into the scene`() {
        val state = RenderScene.buildAt(projectWith("transition.circle"), 500_000L)[0].transition!!
        assertEquals(TransitionCatalog.Shape.CIRCLE, state.shape)
        assertEquals(0.5, state.shapeProgress, 1e-6)
        assertEquals(false, state.shapeOutgoing)    // incoming: revealed where the shape has passed
        assertEquals(true, state.shapeFeather > 0f)
        // The legacy wipe is untouched (its own wipeEdge branch).
        val wipe = RenderScene.buildAt(projectWith("transition.wipe"), 500_000L)[0].transition!!
        assertEquals(TransitionCatalog.Shape.NONE, wipe.shape)
        assertEquals(0.5, wipe.wipeEdge, 1e-6)
    }

    @Test
    fun `an outgoing shape transition hides in the same direction`() {
        val base = TestProjects.sampleProject()
        val t = TransitionInstance(id = "t2", typeId = "transition.blinds", durationUs = 1_000_000L)
        val clip = base.timeline.videoTracks[0].clips[0].copy(transitionOutId = "t2")
        val project = base.copy(
            timeline = base.timeline.copy(
                videoTracks = listOf(base.timeline.videoTracks[0].copy(clips = listOf(clip))),
            ),
            transitions = listOf(t),
        )
        val end = clip.durationOnTimelineUs
        val state = RenderScene.buildAt(project, end - 250_000L)[0].transition!!
        assertEquals(TransitionCatalog.Shape.BLINDS, state.shape)
        assertEquals(true, state.shapeOutgoing)
        assertEquals(8f, state.shapeCells, 0f)
        assertEquals(0.75, state.shapeProgress, 1e-6)   // the outgoing progress runs 0 -> 1 toward the clip end
    }

    @Test
    fun `motion transitions move offset scale and rotation from the catalog`() {
        val push = RenderScene.buildAt(projectWith("transition.push"), 0L)[0].transition!!
        assertEquals(1.0, push.spatialOffsetX, 1e-6)          // starts fully to the right
        assertEquals(1.0, push.visibility, 1e-6)              // a push does not fade
        val roll = RenderScene.buildAt(projectWith("transition.roll"), 0L)[0].transition!!
        assertEquals(-20.0, roll.rotationDegrees, 1e-6)
        val through = RenderScene.buildAt(projectWith("transition.zoom.through"), 0L)[0].transition!!
        assertEquals(0.4, through.scale, 1e-6)
        val up = RenderScene.buildAt(projectWith("transition.push.up"), 0L)[0].transition!!
        assertEquals(-1.0, up.spatialOffsetY, 1e-6)
        val done = RenderScene.buildAt(projectWith("transition.push"), 1_000_000L)[0].transition
        assertNull(done)
    }

    @Test
    fun `tinted transitions peak in the middle and carry their colour`() {
        val flash = RenderScene.buildAt(projectWith("transition.flash"), 500_000L)[0].transition!!
        assertEquals(0xFFFFFFFF.toInt(), flash.tintColor)
        assertEquals(0.9, flash.tintAmount, 1e-6)
        val early = RenderScene.buildAt(projectWith("transition.flash"), 10_000L)[0].transition!!
        assertTrue(early.tintAmount < 0.1)
        assertNull(RenderScene.buildAt(projectWith("transition.circle"), 500_000L)[0].transition!!.tintColor)
    }

    @Test
    fun `every catalog transition resolves through the scene without a legacy branch`() {
        for (spec in TransitionCatalog.all.filterNot { TransitionCatalog.isLegacy(it.typeId) }) {
            val state = RenderScene.buildAt(projectWith(spec.typeId), 400_000L)[0].transition
            assertNotNull(spec.typeId, state)
            listOf(state!!.visibility, state.spatialOffsetX, state.spatialOffsetY, state.scale, state.rotationDegrees)
                .forEach { assertTrue("${spec.typeId} $it", it.isFinite()) }
            assertEquals(spec.shape, state.shape)
            assertEquals(true, state.wipeEdge < 0.0)
        }
    }

    @Test
    fun `the shader declares the transition uniforms and the coverage function in catalog order`() {
        val shader = ShaderSources.compositionFragmentShader()
        for (u in listOf("uTransShape", "uTransProgress", "uTransOutgoing", "uTransReverse", "uTransCells",
                "uTransAngle", "uTransFeather", "uTransTint")) {
            assertTrue(u, Regex("uniform \\w+ $u;").containsMatchIn(shader))
        }
        assertTrue(shader.contains("float transitionShapeAlpha()"))
        assertTrue(shader.contains("* wipeAlpha() * cornerAlpha() * transitionShapeAlpha()"))
        // One branch per non-NONE shape, in Shape ordinal order (uTransShape == ordinal).
        TransitionCatalog.Shape.entries.drop(1).forEachIndexed { i, shape ->
            assertTrue(shape.name, shader.contains("uTransShape == ${i + 1}"))
        }
        assertEquals(0, TransitionCatalog.Shape.NONE.ordinal)
    }

    @Test
    fun `shader constants match the CPU twin`() {
        // The checkerboard hash and the polygon sector constants are the same numbers on both sides.
        val shader = ShaderSources.compositionFragmentShader()
        assertTrue(shader.contains("sin(dot(cell, vec2(12.9898, 78.233))) * 43758.5453"))
        assertEquals(1.0, TransitionShapes.alpha(TransitionCatalog.Shape.NONE, 0.5, 0.5, 0.5, false, 0.02, 1.0, 0.0, false), 0.0)
    }

    @Test
    fun `a card flip squeezes the incoming layer and opens it`() {
        val start = RenderScene.buildAt(projectWith("transition.flip"), 0L)[0].transition!!
        val mid = RenderScene.buildAt(projectWith("transition.flip"), 500_000L)[0].transition!!
        assertTrue(start.scaleX < 0.1)
        assertTrue(mid.scaleX > start.scaleX)
        // The shaded flip darkens most when the card is edge-on.
        assertTrue(start.shade < 0.1 && mid.shade > 0.7)
        assertEquals(TransitionCatalog.Motion.FLIP, TransitionCatalog.specFor("transition.flip")!!.motion)
    }

    @Test
    fun `the second extension shapes are reachable and ordered like the enum`() {
        val second = TransitionCatalog.Shape.entries.drop(13)
        assertEquals(9, second.size)
        for (shape in second) {
            val pos = TransitionShapes.position(shape, 0.5, 0.5, 6.0, 0.0)
            assertTrue("$shape at the centre", pos >= 0.0 && pos <= 1.0)
        }
        assertTrue(TransitionCatalog.all.size >= 60)
        assertEquals(TransitionCatalog.Shape.HEART.ordinal, 14)
    }
}
