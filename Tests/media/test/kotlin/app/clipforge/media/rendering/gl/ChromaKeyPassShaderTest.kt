package app.clipforge.media.rendering.gl

import app.clipforge.core.model.rendering.ChromaKeyer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The GLSL of the chroma key pre-pass stays bound to the Kotlin reference: the same luma, the
 * same guard edges and despill weights, and every uniform the shaders declare is one the pass sets.
 */
class ChromaKeyPassShaderTest {

    private fun uniformsOf(source: String): Set<String> =
        Regex("uniform\\s+(?:sampler2D|int|float|vec2|vec3)\\s+(\\w+)\\s*;").findAll(source).map { it.groupValues[1] }.toSet()

    @Test
    fun `every shader declares version 300 es first`() {
        for (source in listOf(ChromaKeyPass.QUAD_VERTEX, ChromaKeyPass.KEY_FRAGMENT, ChromaKeyPass.CHOKE_FRAGMENT, ChromaKeyPass.BLUR_FRAGMENT, ChromaKeyPass.CLEAN_FRAGMENT)) {
            assertEquals("300 es", ShaderSources.versionOf(source))
        }
    }

    @Test
    fun `the shaders carry the reference constants`() {
        val key = ChromaKeyPass.KEY_FRAGMENT
        assertTrue(key.contains("vec3(0.2126, 0.7152, 0.0722)"))
        assertTrue(key.contains("smoothstep(-" + ChromaKeyer.GUARD + ", 0.0, excess)"))
        val clean = ChromaKeyPass.CLEAN_FRAGMENT
        assertTrue(clean.contains("vec3(0.2126, 0.7152, 0.0722)"))
        assertTrue(clean.contains("(0.4 + 0.6 * (1.0 - a))"))
        assertTrue(clean.contains("(1.0 - smoothstep(0.0, 0.5, v)) * smoothstep(0.0, 0.1, u)"))
        assertTrue(clean.contains("if (a >= 0.05)"))
    }

    @Test
    fun `the key and clean shaders declare exactly the uniforms the pass uploads`() {
        assertEquals(
            setOf("uTexture", "uTexel", "uChromaRadius", "uKeyDir", "uKeyChroma", "uKeyY", "uKeySpan", "uAmountMin",
                "uShadowBoost", "uStrength", "uClipBlack", "uClipWhite", "uDominant"),
            uniformsOf(ChromaKeyPass.KEY_FRAGMENT),
        )
        assertEquals(
            setOf("uTexture", "uMask", "uKeyRgb", "uKeyY", "uKeyDir", "uKeyChroma", "uDominant", "uDespill", "uCheckerCell", "uView"),
            uniformsOf(ChromaKeyPass.CLEAN_FRAGMENT),
        )
        assertEquals(setOf("uMask", "uMaskTexel", "uRadius"), uniformsOf(ChromaKeyPass.CHOKE_FRAGMENT))
        assertEquals(setOf("uMask", "uStep"), uniformsOf(ChromaKeyPass.BLUR_FRAGMENT))
    }
}
