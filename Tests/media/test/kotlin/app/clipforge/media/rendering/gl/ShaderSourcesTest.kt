package app.clipforge.media.rendering.gl

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import app.clipforge.core.model.rendering.Masks

/**
 * Regression test for the PowerVR P0005 crash ("#version must be on the first line
 * in a program"): every GLSL source in the app is a Kotlin `const` raw string that starts with
 * a blank line + indentation before `#version`, and strict mobile GL compilers reject that.
 */
class ShaderSourcesTest {

    /** Exactly the shape of the crashing const (blank line + indent). */
    private val rawStringSource = """
            #version 300 es
            precision mediump float;
            in vec2 vUV;
            out vec4 fragColor;
            void main() {
                fragColor = vec4(1.0);
            }
        """

    @Test
    fun `normalize puts #version on the first line`() {
        val normalized = ShaderSources.normalize(rawStringSource)
        assertTrue(normalized.startsWith("#version 300 es"))
        assertEquals("#version 300 es", normalized.lineSequence().first())
    }

    @Test
    fun `normalize keeps the shader body intact`() {
        val normalized = ShaderSources.normalize(rawStringSource)
        assertTrue(normalized.contains("precision mediump float;"))
        assertTrue(normalized.contains("fragColor = vec4(1.0);"))
        // Interior indentation is preserved (only leading blank lines are cut).
        assertTrue(normalized.contains("    fragColor = vec4(1.0);"))
    }

    @Test
    fun `normalize trims trailing blank lines too`() {
        val withTrailing = "#version 300 es\nvoid main() {}\n\n\n"
        assertEquals("#version 300 es\nvoid main() {}", ShaderSources.normalize(withTrailing))
    }

    @Test
    fun `already-normal sources pass through unchanged`() {
        val perfect = "#version 300 es\nvoid main() {}"
        assertEquals(perfect, ShaderSources.normalize(perfect))
    }

    @Test
    fun `all-blank input collapses to empty`() {
        assertEquals("", ShaderSources.normalize("   \n\t\n  "))
    }

    @Test
    fun `version reads back the declared token`() {
        assertEquals("300 es", ShaderSources.versionOf(rawStringSource))
        assertNull(ShaderSources.versionOf("void main() {}"))
    }

    /** The exact const blocks from the app must normalize to spec-legal form. */
    @Test
    fun `the real app shader constants normalize correctly`() {
        // Same text as GlProgram.FULLSCREEN_QUAD_VS (const, so no trimIndent).
        val vs = """
            #version 300 es
            layout(location = 0) in vec2 aPos;
            layout(location = 1) in vec2 aUV;
            out vec2 vUV;
            void main() {
                vUV = aUV;
                gl_Position = vec4(aPos, 0.0, 1.0);
            }
        """
        val normalized = ShaderSources.normalize(vs)
        assertTrue(normalized.startsWith("#version 300 es"))
        assertTrue(normalized.endsWith("}"))      // no trailing newline noise
        assertEquals("300 es", ShaderSources.versionOf(normalized))
    }

    // The composition shader contract (GL cannot run in JVM tests, so the
    // assertions are string-level against the internal shader constants of CompositionRenderer).

    /** The vertex shader scales the quad by uDest.z AND uDest.w. */
    @Test
    fun `vertex shader scales the quad by uDest zw`() {
        val vs = ShaderSources.normalize(CompositionRenderer.VERTEX_SHADER)
        assertTrue(vs.contains("aPos.x * 0.5 * uDest.z"))
        assertTrue(vs.contains("aPos.y * 0.5 * uDest.w"))
        // The aspect compensation must be pixel-rigid: y divided into the compensated
        // space, multiplied back after the rotation (uAspect = width/height).
        assertTrue(vs.contains("centered.y / uAspect"))
        assertTrue(vs.contains("rotated.y * uAspect"))
    }

    @Test
    fun `composition vertex and fragment declare uAspect with matching highp precision`() {
        val vertex = ShaderSources.normalize(CompositionRenderer.VERTEX_SHADER)
        val fragment = ShaderSources.normalize(CompositionRenderer.FRAGMENT_SHADER)

        assertTrue(vertex.contains("uniform highp float uAspect;"))
        assertTrue(fragment.contains("uniform highp float uAspect;"))
    }

    /** BOTH fragment variants multiply cornerAlpha() in main(). */
    @Test
    fun `both fragment shaders multiply cornerAlpha into alpha`() {
        for (shader in listOf(
            ShaderSources.normalize(CompositionRenderer.FRAGMENT_SHADER),
            ShaderSources.normalize(CompositionRenderer.FRAGMENT_SHADER_WITH_EFFECTS),
        )) {
            val mainBody = shader.substringAfter("void main()")
            assertTrue(
                "cornerAlpha() must be applied in main()",
                Regex("alpha\\s*=\\s*.*cornerAlpha\\(\\)").containsMatchIn(mainBody),
            )
            // Same factor set, same order (mask, chroma, wipe, corner).
            assertTrue(mainBody.contains("maskAlpha() * chromaAlpha(src.rgb) * wipeAlpha() * cornerAlpha()"))
        }
    }

    /** Masks evaluate the layer-local vUV, not the canvas space. */
    @Test
    fun `maskAlpha evaluates layer-local vUV in both shaders`() {
        for (shader in listOf(
            ShaderSources.normalize(CompositionRenderer.FRAGMENT_SHADER),
            ShaderSources.normalize(CompositionRenderer.FRAGMENT_SHADER_WITH_EFFECTS),
        )) {
            val maskFn = shader.substringBefore("float wipeAlpha()").substringAfter("float maskAlpha()")
            assertTrue("maskAlpha must use vUV", maskFn.contains("vUV - vec2(uMaskRect.x"))
        }
    }

    /**
     * DEFECT A (readback blend black holes): a zero-alpha fragment must DISCARD, never
     * `fragColor = vec4(0.0); return;`. The readback path (uBlend != 0: MULTIPLY, SCREEN,
     * OVERLAY, ADD, DARKEN, LIGHTEN) disables GL_BLEND and pre-populates the target with the
     * accumulated composition — an early write of transparent black erases that backdrop
     * wherever mask/chroma/wipe/corner-radius alpha is 0. `discard` leaves the
     * pre-populated target untouched. NORMAL mode (uBlend == 0) goes through
     * glBlendFunc ONE/ONE_MINUS_SRC_ALPHA and is unaffected by either form.
     */
    @Test
    fun `zero-alpha fragments discard instead of writing transparent black`() {
        for (shader in listOf(
            ShaderSources.normalize(CompositionRenderer.FRAGMENT_SHADER),
            ShaderSources.normalize(CompositionRenderer.FRAGMENT_SHADER_WITH_EFFECTS),
        )) {
            val mainBody = shader.substringAfter("void main()")
            assertTrue(
                "the alpha<=0 branch must discard",
                Regex("if\\s*\\(\\s*alpha\\s*<=\\s*0\\.0\\s*\\)\\s*discard;").containsMatchIn(mainBody),
            )
            assertFalse(
                "the alpha<=0 branch must never write-and-return (black holes in readback blend)",
                "fragColor = vec4(0.0); return;" in mainBody,
            )
            // The discard guard sits BEFORE the readback blend branch it protects.
            val discardAt = mainBody.indexOf("discard;")
            val blendAt = mainBody.indexOf("if (uBlend != 0)")
            assertTrue("discard must precede the uBlend readback branch", discardAt in 0 until blendAt)
        }
    }
}
