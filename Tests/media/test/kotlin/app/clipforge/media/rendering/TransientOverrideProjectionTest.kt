package app.clipforge.media.rendering

import app.clipforge.core.model.project.EffectInstance
import app.clipforge.core.model.project.Keyframe
import app.clipforge.core.model.project.Transform
import app.clipforge.core.model.serialization.TestProjects
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import app.clipforge.core.model.rendering.TransientOverride

/**
 * TransientOverrideProjectionTest: the PURE preview projection (project + transient override
 * -> rendered layer values) through the SAME [RenderScene.buildAt] the preview renders with —
 * a clip with transform T1 and an override carrying T2 renders T2, keyframes lose to the live
 * drag, the targeted effect's parameters are replaced, other clips/effects are untouched, and
 * NO override is bit-identical to the pre-plan build (export path unchanged).
 */
class TransientOverrideProjectionTest {

    private val t1 = Transform(positionX = 0.5f, positionY = 0.5f, scale = 1f)
    private val t2 = Transform(positionX = 0.25f, positionY = 0.75f, scale = 2f, rotationDegrees = 45f)

    private fun projectWith(transform: Transform = t1) = TestProjects.sampleProject().let { p ->
        p.copy(timeline = p.timeline.copy(
            videoTracks = p.timeline.videoTracks.map { t ->
                t.copy(clips = t.clips.map { c -> c.copy(transform = transform) })
            },
        ))
    }

    // transform: the override replaces the clip's transform in the layer

    @Test
    fun `override transform replaces the rendered layer transform`() {
        val project = projectWith(t1)
        // Without the override the layer renders the project's transform.
        assertEquals(0.5, RenderScene.buildAt(project, 0L).single().transform.positionX, 1e-6)
        // With the live drag values the layer renders THEM.
        val layer = RenderScene.buildAt(project, 0L, TransientOverride("clip-1", transform = t2)).single()
        assertEquals(0.25, layer.transform.positionX, 1e-6)
        assertEquals(0.75, layer.transform.positionY, 1e-6)
        assertEquals(2.0, layer.transform.scale, 1e-6)
        assertEquals(45.0, layer.transform.rotationDegrees, 1e-6)
        // And the fit rect follows the live scale (a doubled scale doubles the rect).
        assertEquals(2.0f, layer.rect.width, 1e-3f)
    }

    @Test
    fun `override for another clip leaves the layer untouched`() {
        val project = projectWith(t1)
        val layer = RenderScene.buildAt(project, 0L, TransientOverride("other-clip", transform = t2)).single()
        assertEquals(0.5, layer.transform.positionX, 1e-6)
        assertEquals(1.0, layer.transform.scale, 1e-6)
    }

    @Test
    fun `live drag wins over keyframed values`() {
        // Scale keyframed 0.5 -> 1.5 over the clip: at t=0 the sample is 0.5.
        val kfs = listOf(
            Keyframe(Keyframe.KeyframeProperty.SCALE, 0L, 0.5),
            Keyframe(Keyframe.KeyframeProperty.SCALE, 10_000_000L, 1.5),
        )
        val project = projectWith(t1).let { p ->
            p.copy(timeline = p.timeline.copy(
                videoTracks = p.timeline.videoTracks.map { t ->
                    t.copy(clips = t.clips.map { c -> c.copy(keyframes = kfs) })
                },
            ))
        }
        assertEquals(0.5, RenderScene.buildAt(project, 0L).single().transform.scale, 1e-6)
        // While the finger is down the override IS the truth (finger = 2x).
        val layer = RenderScene.buildAt(project, 0L, TransientOverride("clip-1", transform = t2)).single()
        assertEquals(2.0, layer.transform.scale, 1e-6)
    }

    // effect parameters: the targeted effect's params are replaced

    @Test
    fun `override effect params land on the targeted effect only`() {
        val project = projectWith(t1).let { p ->
            p.copy(
                effects = listOf(
                    EffectInstance(id = "fx-1", typeId = "effect.blur", parameters = mapOf("intensity" to 0.2)),
                    EffectInstance(id = "fx-2", typeId = "effect.vignette", parameters = mapOf("intensity" to 0.5)),
                ),
                timeline = p.timeline.copy(
                    videoTracks = p.timeline.videoTracks.map { t ->
                        t.copy(clips = t.clips.map { c -> c.copy(effectIds = listOf("fx-1", "fx-2")) })
                    },
                ),
            )
        }
        val layer = RenderScene.buildAt(
            project, 0L,
            TransientOverride("clip-1", effectParams = mapOf("intensity" to 0.9f), effectId = "fx-1"),
        ).single()
        assertEquals(0.9, layer.effects.first { it.id == "fx-1" }.parameters["intensity"]!!, 1e-6)
        assertEquals(0.5, layer.effects.first { it.id == "fx-2" }.parameters["intensity"]!!, 1e-6)
        // Without the override the project values render.
        assertEquals(0.2, RenderScene.buildAt(project, 0L).single().effects.first { it.id == "fx-1" }.parameters["intensity"]!!, 1e-6)
    }

    @Test
    fun `override does not mutate the project`() {
        val project = projectWith(t1)
        RenderScene.buildAt(project, 0L, TransientOverride("clip-1", transform = t2))
        // The project's clip still carries its own transform — the override
        // never leaks into the model (nothing serialized, saved or undone).
        assertEquals(0.5f, project.timeline.videoTracks[0].clips[0].transform.positionX)
        assertEquals(1f, project.timeline.videoTracks[0].clips[0].transform.scale)
    }

    // no override: export path unchanged

    @Test
    fun `null override is identical to the pre-plan build`() {
        val project = TestProjects.sampleProject()
        for (t in listOf(0L, 3_000_000L, 9_999_999L)) {
            assertEquals(RenderScene.buildAt(project, t), RenderScene.buildAt(project, t, null))
            assertEquals(RenderScene.buildAt(project, t), RenderScene.buildAt(project, t))
        }
        // And an override with only null fields projects the same values too
        // (all-None fields are inert, only the clip is matched).
        val inert = TransientOverride("clip-1")
        assertEquals(RenderScene.buildAt(project, 0L), RenderScene.buildAt(project, 0L, inert))
        assertNull(inert.volume)
        assertTrue(inert.effectParams == null && inert.transform == null && inert.effectId == null)
    }
}
