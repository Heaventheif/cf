package app.clipforge.media.effects

import app.clipforge.core.model.project.EffectInstance
import app.clipforge.core.model.project.Keyframe
import app.clipforge.core.model.project.Transform
import app.clipforge.core.model.project.TransitionInstance
import app.clipforge.media.transition.Transitions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import app.clipforge.core.model.animation.KeyframeEvaluator

/**
 * Tests (Gap remediation plan §Phase 4): the Transformer export path now renders the FULL
 * effect/transform/transition feature set.
 */
class ExportEffectsParityTest {

    private fun effect(typeId: String, intensity: Double) = EffectInstance(
        id = "e-$typeId", typeId = typeId, parameters = mapOf("intensity" to intensity),
    )

    // GL-only effects now reach the Transformer path

    @Test
    fun `custom shader effect builds for GL-only chains`() {
        val chain = listOf(effect("effect.blur", 0.5), effect("effect.vignette", 0.4))
        assertNotNull(CustomShaderEffect.forChain(chain))
    }

    @Test
    fun `custom shader effect returns null for stock-color-only chains`() {
        val chain = listOf(effect("effect.brightness", 0.2))
        assertNull(CustomShaderEffect.forChain(chain))
    }

    @Test
    fun `fragment shader reuses EffectShaders GLSL - single source`() {
        val chain = listOf(effect("effect.vignette", 0.5))
        val shader = CustomShaderEffect.fragmentShaderFor(chain)
        // The generated body from the SAME generator the preview path uses.
        val gen = EffectShaders.generate(chain)
        assertTrue(shader.contains(gen.body.trim()))
        assertTrue(shader.contains("uniform sampler2D uTexture"))
        // Blur kernel effects must declare the texel step uniform.
        val blurShader = CustomShaderEffect.fragmentShaderFor(listOf(effect("effect.blur", 0.5)))
        val blurGen = EffectShaders.generate(listOf(effect("effect.blur", 0.5)))
        assertTrue(blurShader.contains(blurGen.declarations.trim()))
    }

    @Test
    fun `disabled effects are excluded from the custom shader`() {
        val chain = listOf(
            effect("effect.blur", 0.5).copy(enabled = false),
            effect("effect.sharpen", 0.3),
        )
        val shader = CustomShaderEffect.fragmentShaderFor(chain)
        val gen = EffectShaders.generate(chain.filter { it.enabled })
        assertTrue(shader.contains(gen.body.trim()))
    }

    // Keyframed transforms

    @Test
    fun `keyframed scale changes the matrix params between frames`() {
        val keyframes = listOf(
            Keyframe(Keyframe.KeyframeProperty.SCALE, 0L, 0.5),
            Keyframe(Keyframe.KeyframeProperty.SCALE, 2_000_000L, 1.5),
        )
        val e = KeyframedTransformEffect(Transform(), keyframes, clipTimelineStartUs = 1_000_000L)
        assertEquals(0.5f, e.matrixParamsAt(1_000_000L).scale, 1e-6f)  // t=0 → 0.5
        assertEquals(1.0f, e.matrixParamsAt(2_000_000L).scale, 1e-6f)   // midpoint
        assertEquals(1.5f, e.matrixParamsAt(3_000_000L).scale, 1e-6f)  // t=2s → 1.5
    }

    @Test
    fun `identity transform with no keyframes yields identity params`() {
        val e = KeyframedTransformEffect(Transform(), emptyList(), 0L)
        val p = e.matrixParamsAt(1_000_000L)
        assertEquals(0f, p.dx, 1e-6f)      // centered → 0
        assertEquals(0f, p.dy, 1e-6f)
        assertEquals(0f, p.rotation, 1e-6f)
        assertEquals(1f, p.scale, 1e-6f)
    }

    @Test
    fun `position maps from canvas space to matrix space`() {
        val base = Transform(positionX = 0.75f, positionY = 0.25f)
        val e = KeyframedTransformEffect(base, emptyList(), 0L)
        val p = e.matrixParamsAt(0L)
        assertEquals(0.5f, p.dx, 1e-6f)      // (0.75-0.5)*2
        assertEquals(0.5f, p.dy, 1e-6f)     // (0.5-0.25)*2 — Y flipped
    }

    @Test
    fun `rotation and translation compose through keyframe sampling`() {
        val keyframes = listOf(
            Keyframe(Keyframe.KeyframeProperty.ROTATION, 0L, 0.0),
            Keyframe(Keyframe.KeyframeProperty.ROTATION, 2_000_000L, 90.0),
        )
        val base = Transform(positionX = 0.6f, positionY = 0.6f, rotationDegrees = 10f)
        val e = KeyframedTransformEffect(base, keyframes, clipTimelineStartUs = 0L)
        val p = e.matrixParamsAt(1_000_000L)
        // Keyframe values REPLACE the base (KeyframeEvaluator semantics —
        // the SAME evaluator the GL composition path uses; unified).
        assertEquals(45f, p.rotation, 1e-6f)
        assertEquals(0.2f, p.dx, 1e-6f)   // position has NO keyframe → base.
    }

    @Test
    fun `alpha sampling follows the same keyframe curve`() {
        val keyframes = listOf(
            Keyframe(Keyframe.KeyframeProperty.OPACITY, 0L, 1.0),
            Keyframe(Keyframe.KeyframeProperty.OPACITY, 1_000_000L, 0.0),
        )
        val start = 5_000_000L
        assertEquals(1.0f, KeyframedTransformEffect.alphaFor(Transform(), keyframes, start, 5_000_000L), 1e-6f)
        assertEquals(0.5f, KeyframedTransformEffect.alphaFor(Transform(), keyframes, start, 5_500_000L), 1e-6f)
        assertEquals(0.0f, KeyframedTransformEffect.alphaFor(Transform(), keyframes, start, 6_000_000L), 1e-6f)
    }

    // Transitions in export

    @Test
    fun `fade transition visibility curve is time-dependent`() {
        val t = TransitionInstance(id = "tr", typeId = "transition.fade", durationUs = 1_000_000L)
        val boundary = 5_000_000L
        // Same curve the GL composition applies (single evaluator).
        assertEquals(1.0, Transitions.outgoingVisibility(t, boundary, boundary - 600_000L), 1e-9)
        assertEquals(0.5, Transitions.outgoingVisibility(t, boundary, boundary), 1e-9)
        assertEquals(0.0, Transitions.outgoingVisibility(t, boundary, boundary + 600_000L), 1e-9)
        assertEquals(0.0, Transitions.incomingVisibility(t, boundary, boundary - 600_000L), 1e-9)
        assertEquals(1.0, Transitions.incomingVisibility(t, boundary, boundary + 600_000L), 1e-9)
    }

    @Test
    fun `zero-duration transition snaps between states`() {
        val t = TransitionInstance(id = "tr", typeId = "transition.fade", durationUs = 0L)
        val boundary = 5_000_000L
        assertEquals(1.0, Transitions.outgoingVisibility(t, boundary, boundary - 1), 1e-9)
        assertEquals(0.0, Transitions.outgoingVisibility(t, boundary, boundary), 1e-9)
    }
}
