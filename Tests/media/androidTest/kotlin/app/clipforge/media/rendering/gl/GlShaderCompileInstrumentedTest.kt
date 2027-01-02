package app.clipforge.media.rendering.gl

import android.opengl.EGL14
import android.opengl.GLES30
import androidx.test.runner.AndroidJUnit4
import app.clipforge.core.model.project.EffectInstance
import app.clipforge.media.effects.EffectShaders
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Compiles EVERY shader variant from the ShaderVariantsTest catalogue on a REAL EGL context:
 * the JVM test can only assert text; this test catches what lenient drivers hide and strict
 * drivers reject (the PowerVR "#version must be on the first line" class of failure).
 */
@RunWith(AndroidJUnit4::class)
class GlShaderCompileInstrumentedTest {

    private var display: EGLDisplayHandle? = null

    /** Minimal offscreen EGL context (GLES 3.0) with a 1x1 pbuffer, current. */
    @Before
    fun setUpEglContext() {
        display = EGLDisplayHandle.create()
        assertTrue("EGL context could not be created", display != null)
    }

    @After
    fun tearDownEglContext() {
        display?.release()
        display = null
    }

    /** The full variant catalogue (mirrors ShaderVariantsTest). */
    private fun variants(): Map<String, String> {
        val simple = EffectShaders.generate(
            listOf(
                EffectInstance(id = "e1", typeId = "effect.brightness", parameters = mapOf("intensity" to 0.5)),
                EffectInstance(id = "e2", typeId = "effect.vignette", parameters = mapOf("intensity" to 0.4)),
            ),
        )
        val kernels = EffectShaders.generate(
            listOf(
                EffectInstance(id = "e1", typeId = "effect.blur", parameters = mapOf("intensity" to 0.5)),
                EffectInstance(id = "e2", typeId = "effect.sharpen", parameters = mapOf("intensity" to 0.3)),
            ),
        )
        val effects = ShaderSources.compositionEffectsTemplate()
        return mapOf(
            "plain" to ShaderSources.compositionFragmentShader(),
            "effects-simple" to effects
                .replace("// EFFECT_DECLARATIONS", simple.declarations)
                .replace("// EFFECT_BODY", simple.body),
            "effects-blur-sharpen" to effects
                .replace("// EFFECT_DECLARATIONS", kernels.declarations)
                .replace("// EFFECT_BODY", kernels.body),
            "oes-conversion" to ShaderSources.OES_CONVERSION_FRAGMENT_SHADER,
        )
    }

    /**
     * CustomShaderEffect (the TRANSFORMER path's GL-only effects shader): compiled on a real
     * EGL context for every GL-only effect family. Review: this was never compiled anywhere —
     * the vec4/vec3 template mismatch (:media #6) shipped because no test ever fed the
     * generated source to a driver.
     */
    @Test
    fun customShaderEffectFragmentCompilesForEveryGlOnlyEffect() {
        val families = listOf(
            listOf(EffectInstance(id = "e1", typeId = "effect.blur", parameters = mapOf("intensity" to 0.5))),
            listOf(EffectInstance(id = "e1", typeId = "effect.sharpen", parameters = mapOf("intensity" to 0.3))),
            listOf(EffectInstance(id = "e1", typeId = "effect.vignette", parameters = mapOf("intensity" to 0.4))),
            listOf(EffectInstance(id = "e1", typeId = "effect.colorgrade", parameters = mapOf("intensity" to 0.5))),
            listOf(EffectInstance(id = "e1", typeId = "effect.temperature", parameters = mapOf("intensity" to 0.2))),
            listOf(EffectInstance(id = "e1", typeId = "effect.tint", parameters = mapOf("intensity" to 0.2))),
            listOf( // the whole family chained, like a real multi-effect clip
                EffectInstance(id = "e1", typeId = "effect.temperature", parameters = mapOf("intensity" to 0.2)),
                EffectInstance(id = "e2", typeId = "effect.vignette", parameters = mapOf("intensity" to 0.4)),
                EffectInstance(id = "e3", typeId = "effect.blur", parameters = mapOf("intensity" to 0.5)),
            ),
        )
        for (chain in families) {
            val source = app.clipforge.media.effects.CustomShaderEffect.fragmentShaderFor(chain)
            assertTrue(
                "CustomShaderEffect produced no source for ${chain.map { it.typeId }}",
                source.isNotBlank(),
            )
            val fragment = compile(source, "custom-shader-${chain.first().typeId}")
            assertTrue(
                "CustomShaderEffect fragment for ${chain.map { it.typeId }} must compile",
                fragment != 0,
            )
            GLES30.glDeleteShader(fragment)
        }
    }

    @Test
    fun everyVariantCompilesOnARealEglContext() {
        for ((name, fragmentSource) in variants()) {
            val fragment = compile(fragmentSource, "fragment-$name")
            assertTrue("$name: fragment must compile", fragment != 0)
            GLES30.glDeleteShader(fragment)
        }
    }

    @Test
    fun everyVariantLinksWithItsVertexShader() {
        val oesVertex = """
            #version 300 es
            layout(location = 0) in vec2 aPos;
            layout(location = 1) in vec2 aUV;
            uniform mat4 uTexMatrix;
            out vec2 vUV;
            void main() {
                vUV = (uTexMatrix * vec4(aUV, 0.0, 1.0)).xy;
                gl_Position = vec4(aPos, 0.0, 1.0);
            }
        """.trimIndent()
        val compositionVertex = CompositionRenderer.VERTEX_SHADER

        for ((name, fragmentSource) in variants()) {
            val vertex = compile(
                if (name == "oes-conversion") oesVertex else compositionVertex,
                "vertex-$name",
            )
            val fragment = compile(fragmentSource, "fragment-$name")
            val program = GLES30.glCreateProgram()
            GLES30.glAttachShader(program, vertex)
            GLES30.glAttachShader(program, fragment)
            GLES30.glLinkProgram(program)
            val linked = IntArray(1)
            GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, linked, 0)
            assertTrue(
                "$name must link: ${GLES30.glGetProgramInfoLog(program)}",
                linked[0] == GLES30.GL_TRUE,
            )
            GLES30.glDeleteProgram(program)
            GLES30.glDeleteShader(vertex)
            GLES30.glDeleteShader(fragment)
        }
    }

    private fun compile(source: String, label: String): Int {
        val normalized = ShaderSources.normalize(source)
        val shader = GLES30.glCreateShader(GLES30.GL_FRAGMENT_SHADER)
        GLES30.glShaderSource(shader, normalized)
        GLES30.glCompileShader(shader)
        val compiled = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, compiled, 0)
        assertEquals(
            "$label must compile: ${GLES30.glGetShaderInfoLog(shader)}",
            GLES30.GL_TRUE,
            compiled[0],
        )
        return shader
    }

    /** Tiny EGL context holder: offscreen GLES 3.0 context + 1x1 pbuffer, current. */
    private class EGLDisplayHandle private constructor(
        private val display: android.opengl.EGLDisplay,
        private val context: android.opengl.EGLContext,
        private val surface: android.opengl.EGLSurface,
    ) {
        companion object {
            fun create(): EGLDisplayHandle? {
                val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
                if (display == EGL14.EGL_NO_DISPLAY) return null
                val version = IntArray(2)
                if (!EGL14.eglInitialize(display, version, 0, version, 1)) return null

                val configAttribs = intArrayOf(
                    EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                    EGL14.EGL_RENDERABLE_TYPE, 0x40,   // EGL_OPENGL_ES3_BIT
                    EGL14.EGL_NONE,
                )
                val configs = arrayOfNulls<android.opengl.EGLConfig>(1)
                val numConfigs = IntArray(1)
                if (!EGL14.eglChooseConfig(display, configAttribs, 0, configs, 0, configs.size, numConfigs, 0) ||
                    numConfigs[0] < 1
                ) return null

                val pbufferAttribs = intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE)
                val surface = EGL14.eglCreatePbufferSurface(display, configs[0], pbufferAttribs, 0)
                if (surface == null || surface == EGL14.EGL_NO_SURFACE) return null

                val contextAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE)
                val context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, contextAttribs, 0)
                if (context == EGL14.EGL_NO_CONTEXT) return null

                if (!EGL14.eglMakeCurrent(display, surface, surface, context)) return null
                return EGLDisplayHandle(display, context, surface)
            }
        }

        fun release() {
            // Unbind and destroy THIS context's surface + context only — never
            // eglTerminate(EGL_DEFAULT_DISPLAY): that tears down EGL for the whole
            // process and breaks every later test in the same instrumentation run.
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(display, surface)
            EGL14.eglDestroyContext(display, context)
        }
    }
}
