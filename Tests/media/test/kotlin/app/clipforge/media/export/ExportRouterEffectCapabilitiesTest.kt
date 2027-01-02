package app.clipforge.media.export

import app.clipforge.core.model.project.EffectInstance
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.VideoTrack
import app.clipforge.core.model.serialization.TestProjects
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import app.clipforge.core.model.effects.EffectMath

/**
 * The router must consult the central EffectCapabilities table — every ACTIVE effect the
 * Transformer path cannot render forces GL and is named in forcedBy; disabled effects must NOT
 * force anything.
 */
class ExportRouterEffectCapabilitiesTest {

    private val caps = null

    private fun projectWithEffect(typeId: String, enabled: Boolean = true): EditorProject {
        val base = TestProjects.sampleProject()
        val fx = EffectInstance(
            id = "fx-1", typeId = typeId,
            parameters = mapOf("intensity" to 0.5),
            enabled = enabled,
        )
        return base.copy(
            effects = listOf(fx),
            timeline = base.timeline.copy(
                videoTracks = listOf(
                    VideoTrack(
                        id = "track-1",
                        clips = listOf(base.timeline.videoTracks[0].clips[0].copy(effectIds = listOf("fx-1"))),
                    ),
                ),
            ),
        )
    }

    @Test
    fun `stock color effects stay on transformer`() {
        listOf(
            "effect.brightness", "effect.contrast", "effect.saturation",
            "effect.temperature", "effect.tint",
        ).forEach { typeId ->
            assertEquals(
                "type $typeId",
                app.clipforge.media.api.ExportBackendKind.TRANSFORMER,
                ExportBackendRouter.route(projectWithEffect(typeId), caps).backend,
            )
        }
    }

    @Test
    fun `custom-shader effects stay on transformer`() {
        // blur/sharpen/vignette/colorgrade render in the Transformer path via
        // CustomShaderEffect (same EffectShaders GLSL as the GL path).
        // effect.blur left this list on 2027-01-02: the preview and the GL export run the
        // multi-pass Gaussian, the Transformer a five-tap kernel, so a blur takes the GL backend.
        listOf("effect.sharpen", "effect.vignette", "effect.colorgrade").forEach { typeId ->
            assertEquals(
                "type $typeId",
                app.clipforge.media.api.ExportBackendKind.TRANSFORMER,
                ExportBackendRouter.route(projectWithEffect(typeId), caps).backend,
            )
        }
    }

    @Test
    fun `unknown effect type forces gl and is named`() {
        // An effect id no renderer claims must force GL — never be dropped.
        val routing = ExportBackendRouter.route(projectWithEffect("effect.hologram"), caps)
        assertEquals(app.clipforge.media.api.ExportBackendKind.GL_COMPOSITION, routing.backend)
        assertTrue(routing.forcedBy.any { it.contains("cannot render") && it.contains("hologram") })
    }

    @Test
    fun `disabled unsupported effect does not force gl`() {
        val routing = ExportBackendRouter.route(projectWithEffect("effect.hologram", enabled = false), caps)
        assertEquals(app.clipforge.media.api.ExportBackendKind.TRANSFORMER, routing.backend)
        assertTrue(routing.forcedBy.isEmpty())
    }

    @Test
    fun `effect on hidden track does not force gl`() {
        val base = projectWithEffect("effect.hologram")
        val hidden = base.copy(
            timeline = base.timeline.copy(
                videoTracks = listOf(
                    VideoTrack(id = "track-1", hidden = true, clips = base.timeline.videoTracks[0].clips),
                ),
            ),
        )
        assertEquals(
            app.clipforge.media.api.ExportBackendKind.TRANSFORMER,
            ExportBackendRouter.route(hidden, caps).backend,
        )
    }

    @Test
    fun `capabilities table covers every shader-supported effect`() {
        // Consistency: every type EffectShaders can render must be KNOWN to
        // the capability table (no shader-renderable effect may route GL-only).
        listOf(
            "effect.brightness", "effect.contrast", "effect.saturation",
            "effect.temperature", "effect.tint", "effect.vignette",
            "effect.colorgrade", "effect.blur", "effect.sharpen",
        ).forEach { typeId ->
            assertTrue(
                "type $typeId must be in EffectCapabilities",
                app.clipforge.core.model.feature.EffectCapabilities.isKnown(typeId),
            )
        }
    }
}

/**
 * All engines resolve the effect intensity through the ONE schema — preview shaders,
 * Transformer translation and CPU math agree on the "intensity" key (legacy "amount" is a
 * read-only fallback).
 */
class EffectParameterUnificationTest {

    private fun effect(typeId: String, params: Map<String, Double>) =
        EffectInstance(id = "e1", typeId = typeId, parameters = params)

    @Test
    fun `shaders read intensity`() {
        val g = app.clipforge.media.effects.EffectShaders.generate(
            listOf(effect("effect.brightness", mapOf("intensity" to 0.25))),
        )
        assertEquals(0.25f, g.uniforms.single().value, 1e-6f)
    }

    @Test
    fun `shaders fall back to legacy amount`() {
        val g = app.clipforge.media.effects.EffectShaders.generate(
            listOf(effect("effect.brightness", mapOf("amount" to 0.4))),
        )
        assertEquals(0.4f, g.uniforms.single().value, 1e-6f)
    }

    @Test
    fun `translation reads the same value as shaders`() {
        val legacy = effect("effect.brightness", mapOf("amount" to 0.3))
        val shader = app.clipforge.media.effects.EffectShaders.generate(listOf(legacy))
        val plan = app.clipforge.media.effects.EffectTranslation.planFor(listOf(legacy))
        // Additive offset = intensity — the same number the shader ADDS to every channel.
        assertEquals(app.clipforge.media.effects.EffectTranslation.MappedKind.BRIGHTNESS, plan.first().kind)
        assertEquals(shader.uniforms.single().value, plan.first().brightness!!, 1e-4f)
    }

    @Test
    fun `translation falls back to legacy amount`() {
        val plan = app.clipforge.media.effects.EffectTranslation.planFor(
            listOf(effect("effect.brightness", mapOf("amount" to 0.2))),
        )
        assertEquals(0.2f, plan.first().brightness!!, 1e-4f)
    }

    @Test
    fun `cpu math matches the same resolution`() {
        val fx = effect("effect.brightness", mapOf("amount" to 0.5))
        val (r, _, _) = app.clipforge.core.model.effects.EffectMath.applyChain(0.5f, 0.5f, 0.5f, listOf(fx))
        // brightness +0.5 on 0.5 → 1.0 (clamped)
        assertEquals(1.0f, r, 1e-4f)
    }
}
