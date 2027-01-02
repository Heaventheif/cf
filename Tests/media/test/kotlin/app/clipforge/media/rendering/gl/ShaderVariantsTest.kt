package app.clipforge.media.rendering.gl

import app.clipforge.core.model.project.EffectInstance
import app.clipforge.media.effects.EffectShaders
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The ONE fragment-shader template. */
class ShaderVariantsTest {

    /** Every composition variant that must compile on a device. */
    private fun allCompositionVariants(): Map<String, String> {
        val plain = ShaderSources.compositionFragmentShader()

        // Effects variant with a simple chain (brightness + vignette).
        val simple = EffectShaders.generate(
            listOf(
                EffectInstance(id = "e1", typeId = "effect.brightness", parameters = mapOf("intensity" to 0.5)),
                EffectInstance(id = "e2", typeId = "effect.vignette", parameters = mapOf("intensity" to 0.4)),
            ),
        )
        val simpleEffects = ShaderSources.compositionEffectsTemplate()
            .replace("// EFFECT_DECLARATIONS", simple.declarations)
            .replace("// EFFECT_BODY", simple.body)

        // Effects variant with KERNEL effects (blur + sharpen: multi-tap
        // kernels needing uTexelStep — the de-duplicated declaration check).
        val kernels = EffectShaders.generate(
            listOf(
                EffectInstance(id = "e1", typeId = "effect.blur", parameters = mapOf("intensity" to 0.5)),
                EffectInstance(id = "e2", typeId = "effect.sharpen", parameters = mapOf("intensity" to 0.3)),
            ),
        )
        val blurSharpen = ShaderSources.compositionEffectsTemplate()
            .replace("// EFFECT_DECLARATIONS", kernels.declarations)
            .replace("// EFFECT_BODY", kernels.body)

        return mapOf(
            "plain" to plain,
            "effects-simple" to simpleEffects,
            "effects-blur-sharpen" to blurSharpen,
        )
    }

    @Test
    fun `every shared function body appears EXACTLY once in every variant`() {
        val functionHeads = listOf(
            "float cornerAlpha()",
            "float maskAlpha()",
            "float wipeAlpha()",
            "float chromaAlpha(vec3 c)",
            "vec3 suppressSpill(vec3 c)",
            "vec3 blendOver(vec3 src, vec3 dst, float a)",
        )
        for ((name, shader) in allCompositionVariants()) {
            for (head in functionHeads) {
                val occurrences = Regex(Regex.escape(head)).findAll(shader).count()
                assertEquals("$name must contain $head exactly once", 1, occurrences)
            }
            assertEquals("$name must have exactly one main()", 1,
                Regex("void main\\(\\)").findAll(shader).count())
        }
    }

    @Test
    fun `the uniform set matches the previous lists in every variant`() {
        val expectedUniforms = setOf(
            "uTexture", "uDst", "uBlend", "uOpacity", "uCrop",
            "uMaskShape", "uMaskRect", "uMaskFeather", "uMaskInvert",
            "uWipeEdge", "uWipeOutgoing",
            "uChromaEnabled", "uChromaKey", "uChromaTolSoft", "uChromaSpill",
            "uCorner", "uCornerSize", "uAspect",
            // Professional chroma key (luma/chroma plane keyer, edge shift and feather).
            "uChromaKeyYCbCr", "uChromaAchromatic", "uChromaSpillChannel", "uChromaShift",
            "uChromaFeather",
            // Background removal (subject matte + replacement modes).
            "uCutoutMask", "uCutoutMode", "uCutoutInvert", "uCutoutColor", "uCutoutRange",
            "uCutoutBlur", "uFrameTexel",
            // Effect clock (animated effects) and transition coverage shapes / tint (2026-12-31).
            "uClipTime", "uTransShape", "uTransProgress", "uTransOutgoing", "uTransReverse", "uTransCells",
            "uTransAngle", "uTransFeather", "uTransTint", "uTransShade",
        )
        for ((name, shader) in allCompositionVariants()) {
            // (\w+;\s*//) anchors on the NAME right before the optional trailing comment —
            // "uniform highp float uAspect;" must capture uAspect, not "float".
            val found = Regex("uniform\\s+(?:\\w+\\s+)*(\\w+)\\s*;")
                .findAll(shader).map { it.groupValues[1] }.toSet()
            if (name == "plain") {
                assertEquals("$name uniform set", expectedUniforms, found)
            } else {
                // Effect chains add their own uniforms (uEffN, uTexelStep) —
                // the BASE set must be fully present and unchanged.
                assertTrue("$name must declare every base uniform", found.containsAll(expectedUniforms))
            }
        }
    }

    @Test
    fun `plain variant has NO splice markers or effect uniforms`() {
        val plain = ShaderSources.compositionFragmentShader()
        assertFalse(plain.contains("// EFFECT_DECLARATIONS"))
        assertFalse(plain.contains("// EFFECT_BODY"))
        assertFalse(plain.contains("uTexelStep"))
        assertFalse(plain.contains("uEff"))
    }

    @Test
    fun `effects variants keep the markers only until splicing`() {
        val effects = ShaderSources.compositionEffectsTemplate()
        assertTrue(effects.contains("// EFFECT_DECLARATIONS"))
        assertTrue(effects.contains("// EFFECT_BODY"))
        // The spliced variants have neither marker left.
        val spliced = ShaderSources.compositionEffectsTemplate()
            .replace("// EFFECT_DECLARATIONS", "uniform float uEff0;")
            .replace("// EFFECT_BODY", "color = color;")
        assertFalse(spliced.contains("// EFFECT_DECLARATIONS"))
        assertFalse(spliced.contains("// EFFECT_BODY"))
    }

    @Test
    fun `kernel chain declares uTexelStep exactly once even with two kernels`() {
        val kernels = EffectShaders.generate(
            listOf(
                EffectInstance(id = "e1", typeId = "effect.blur"),
                EffectInstance(id = "e2", typeId = "effect.sharpen"),
            ),
        )
        assertEquals(1, Regex("uniform vec2 uTexelStep;").findAll(kernels.declarations).count())
    }

    @Test
    fun `every variant declares #version 300 es on the first line`() {
        for ((name, shader) in allCompositionVariants()) {
            assertEquals("$name version", "300 es", ShaderSources.versionOf(shader))
        }
        assertEquals("300 es", ShaderSources.versionOf(ShaderSources.OES_CONVERSION_FRAGMENT_SHADER))
    }

    @Test
    fun `oes variant is a conversion shader with its own extension`() {
        val oes = ShaderSources.OES_CONVERSION_FRAGMENT_SHADER
        assertTrue(oes.contains("#extension GL_OES_EGL_image_external : require"))
        assertTrue(oes.contains("samplerExternalOES"))
        // It must NOT redeclare the composition uniforms — it is a converter.
        assertFalse(oes.contains("uCrop"))
        assertFalse(oes.contains("uOpacity"))
    }

    @Test
    fun `the alpha factor set and order are identical in all variants`() {
        for ((name, shader) in allCompositionVariants()) {
            val mainBody = shader.substringAfter("void main()")
            assertTrue(
                "$name: cornerAlpha must be multiplied in main()",
                Regex("alpha\\s*=\\s*.*cornerAlpha\\(\\)").containsMatchIn(mainBody),
            )
            assertTrue(
                "$name: same factor order",
                mainBody.contains("maskAlpha() * chromaAlpha(src.rgb) * wipeAlpha() * cornerAlpha()"),
            )
        }
    }

    /**
     * With uBlend != 0 the shader already folded dst into its output via blendOver — the final
     * composite must be written with alpha 1.0 and NO second multiplication by the layer alpha.
     */
    @Test
    fun `blend readback writes the final composite once`() {
        for ((name, shader) in allCompositionVariants()) {
            val mainBody = shader.substringAfter("void main()").substringBefore("}\n    \"\"\"")
            // Exactly one final write per branch.
            assertEquals("$name: exactly one vec4(color, 1.0) write", 1,
                Regex("vec4\\(color, 1\\.0\\)").findAll(mainBody).count())
            assertEquals("$name: exactly one premultiplied write", 1,
                Regex("vec4\\(color \\* alpha, alpha\\)").findAll(mainBody).count())
            // The premultiplied write sits in the else (NORMAL) branch, AFTER
            // the readback branch — the two are exclusive, never both executed.
            val readbackWrite = mainBody.indexOf("vec4(color, 1.0)")
            val premultWrite = mainBody.indexOf("vec4(color * alpha, alpha)")
            assertTrue("$name: readback write must come first", readbackWrite < premultWrite)
            // blendOver's result feeds the final write DIRECTLY — the fixed
            // shape is `color = blendOver(...); fragColor = vec4(color, 1.0);`.
            assertTrue(
                "$name: blendOver result must feed the alpha-1 write directly",
                Regex("color = blendOver\\([^;]*\\);\\s*fragColor = vec4\\(color, 1\\.0\\);")
                    .containsMatchIn(mainBody),
            )
        }
    }

    /**
     * cornerAlpha() must measure its SDF in pixel-proportional space — the x offset and the x
     * half-size are both scaled by uAspect (single factor each), matching QuadMath.cornerSdf — AND
     * carry the canonical trailing `- uCorner` term of the rounded-box SDF (without it the
     * interior of the corner square mis-evaluates).
     */
    @Test
    fun `corner sdf scales x by the canvas aspect exactly once`() {
        for ((name, shader) in allCompositionVariants()) {
            val fn = shader.substringBefore("float maskAlpha()").substringAfter("float cornerAlpha()")
            // The point offset's x and the half-size's x each carry ONE aspect factor.
            assertTrue(
                "$name: x offset scaled by uAspect",
                fn.contains("p.x * halfSize.x * 2.0 * uAspect"),
            )
            assertTrue(
                "$name: x half-size scaled by uAspect",
                fn.contains("vec2(halfSize.x * uAspect, halfSize.y)"),
            )
            // The canonical trailing -uCorner (rounded-box SDF) is present.
            assertTrue(
                "$name: canonical - uCorner term present",
                fn.contains("min(max(q.x, q.y), 0.0) - uCorner"),
            )
            assertFalse(fn.contains("* uAspect) * 0.5"))
        }
    }

    /**
     * wipeAlpha() must sweep the LAYER's own quad (vUV.x), never the canvas x — a PiP/overlay clip
     * was clipped by its position ON the canvas, so the wipe reached into the wrong part of the
     * picture and layers far right were hidden/revealed regardless of their own bounds.
     */
    @Test
    fun `wipe edge sweeps the layer-local uv never the canvas`() {
        for ((name, shader) in allCompositionVariants()) {
            val fn = shader.substringBefore("float chromaAlpha").substringAfter("float wipeAlpha()")
            assertTrue("$name: wipe compares vUV.x", fn.contains("smoothstep(edge - 0.01, edge + 0.01, vUV.x)"))
            assertFalse("$name: wipe must NOT use vCanvas.x", fn.contains("vCanvas.x"))
        }
    }

    /**
     * The layer's alpha stack still factors wipeAlpha exactly once between mask and chroma (order
     * locked by the shared template).
     */
    @Test
    fun `wipe alpha stays in the alpha factor chain exactly once`() {
        for ((name, shader) in allCompositionVariants()) {
            val mainBody = shader.substringAfter("void main()")
            assertEquals("$name: wipeAlpha factored once", 1,
                Regex("wipeAlpha\\(\\)").findAll(mainBody).count())
            assertTrue("$name: wipe after chroma, before corner",
                mainBody.contains("chromaAlpha(src.rgb) * wipeAlpha() * cornerAlpha()"))
        }
    }
}
