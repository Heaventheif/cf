@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.clipforge.media.effects


import android.content.Context
import android.opengl.GLES30
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import app.clipforge.core.model.project.EffectInstance

/**
 * CustomShaderEffect: bridges the project's GL-only effects (blur / sharpen / vignette /
 * colorgrade) into the Media3 TRANSFORMER export path. Media3 calls [drawFrame] on its GL
 * thread with the input texture bound; we run the program and draw a fullscreen quad.
 */
class CustomShaderEffect private constructor(
    private val chain: List<EffectInstance>,
) : GlEffect {

    override fun toGlShaderProgram(context: Context, useHardwareTexture: Boolean): BaseGlShaderProgram =
        ShaderProgram(chain)

    /** Pure: the fragment shader this chain renders through. */
    fun fragmentShaderFor(): String = Companion.fragmentShaderFor(chain)

    companion object {
        /**
         * Effect ids rendered through the shared EffectShaders GLSL: every effect the schema
         * marks TRANSFORMER_CUSTOM_SHADER (blur/sharpen/vignette/colorgrade, the additive
         * temperature/tint — Phase 3.1 parity fix, Media3's RgbAdjustment is scale-only — and
         * the whole EffectShaderCatalog). They ride the SAME shader the GL composition path
         * uses, so preview and export match by construction.
         */
        private val GL_ONLY_TYPES: Set<String> = app.clipforge.core.model.feature.EffectParameterSchema
            .shaderTypeIds

        /**
         * Builds the effect for the GL-only subset of [effects]. Stock-color effects
         * (brightness/contrast/…) are handled by [EffectTranslation] with native Media3 objects — this
         * class only takes what that path CANNOT, so a chain never renders twice.
         */
        fun forChain(effects: List<EffectInstance>): CustomShaderEffect? {
            val glOnly = effects.filter { it.enabled && it.typeId in GL_ONLY_TYPES }
            if (glOnly.isEmpty()) return null
            return CustomShaderEffect(glOnly)
        }

        /** Fragment template for the Transformer path. */
        fun fragmentShaderFor(effects: List<EffectInstance>): String {
            val chain = effects.filter { it.enabled && it.typeId in GL_ONLY_TYPES }
            if (chain.isEmpty()) return ""
            val gen = EffectShaders.generate(chain)
            return FRAGMENT_TEMPLATE
                .replace("// EFFECT_DECLARATIONS", gen.declarations)
                .replace("// EFFECT_BODY", gen.body)
        }

        private const val FRAGMENT_TEMPLATE = """
            #version 300 es
            // highp, like the composition template: kernels divide by uTexelStep (~1/2000)
            // and mediump would jitter pixelate / halftone grids on large sources.
            precision highp float;
            in vec2 vUV;
            uniform sampler2D uTexture;
            uniform vec4 uCrop;          // sampling window (x, y, w, h); full frame on this path
            uniform float uClipTime;   // clip-local time in seconds (same clock as the composition template)
            out vec4 fragColor;
            // EFFECT_DECLARATIONS
            void main() {
                // Same cropped sampling coordinate the composition shader's
                // main() computes (EffectShaders kernels reference uv/uCrop).
                vec2 uv = vec2(uCrop.x + vUV.x * uCrop.z, uCrop.y + vUV.y * uCrop.w);
                vec2 vCanvas = vUV;      // full-frame path: layer == canvas
                // The effect body (EffectShaders.generate()) operates on a VEC3 color exactly
                // like ShaderSources.FRAGMENT_TEMPLATE does (dot(color, vec3(...)),
                // color = vec3(...), clamp(color, 0.0, 1.0)). The old `vec4 color =`
                // declaration made every generated kernel fail GLSL ES 3.00 compilation
                // (no vec4<-vec3 assignment, no dot(vec4, vec3)).
                vec4 src = texture(uTexture, uv);
                vec3 color = src.rgb;
                // EFFECT_BODY
                fragColor = vec4(color, src.a);
            }
        """

        private const val VERTEX_SHADER = """
            #version 300 es
            layout(location = 0) in vec2 aPos;
            layout(location = 1) in vec2 aUV;
            out vec2 vUV;
            void main() {
                vUV = aUV;
                gl_Position = vec4(aPos, 0.0, 1.0);
            }
        """
    }

    /**
     * The per-frame program. drawFrame receives the INPUT texture id and must render into the
     * CURRENT framebuffer (Media3 has already bound the output framebuffer + viewport for us — the
     * documented contract of BaseGlShaderProgram.drawFrame).
     */
    private class ShaderProgram(chain: List<EffectInstance>) : BaseGlShaderProgram(true, 1) {

        private val gen = EffectShaders.generate(chain.filter { it.enabled })
        private var programHandle = 0
        private var quadVao = 0
        private var quadVbo = 0
        private val uniforms = HashMap<String, Int>()
        private var textureWidth = 1
        private var textureHeight = 1

        override fun configure(inputWidth: Int, inputHeight: Int): androidx.media3.common.util.Size {
            textureWidth = inputWidth
            textureHeight = inputHeight
            if (programHandle == 0) {
                val vs = compile(GLES30.GL_VERTEX_SHADER, VERTEX_SHADER)
                val fs = compile(GLES30.GL_FRAGMENT_SHADER, fragmentText())
                val p = GLES30.glCreateProgram()
                GLES30.glAttachShader(p, vs)
                GLES30.glAttachShader(p, fs)
                GLES30.glLinkProgram(p)
                val linked = IntArray(1)
                GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, linked, 0)
                GLES30.glDeleteShader(vs)
                GLES30.glDeleteShader(fs)
                if (linked[0] != GLES30.GL_TRUE) {
                    val log = GLES30.glGetProgramInfoLog(p) ?: ""
                    GLES30.glDeleteProgram(p)
                    throw VideoFrameProcessingException("Effect shader link failed: $log")
                }
                programHandle = p
                createQuad()
            }
            return androidx.media3.common.util.Size(inputWidth, inputHeight)
        }

        private fun fragmentText(): String =
            FRAGMENT_TEMPLATE
                .replace("// EFFECT_DECLARATIONS", gen.declarations)
                .replace("// EFFECT_BODY", gen.body)

        private fun createQuad() {
            val vao = IntArray(1); GLES30.glGenVertexArrays(1, vao, 0); quadVao = vao[0]
            GLES30.glBindVertexArray(quadVao)
            val vbo = IntArray(1); GLES30.glGenBuffers(1, vbo, 0); quadVbo = vbo[0]
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, quadVbo)
            GLES30.glBufferData(
                GLES30.GL_ARRAY_BUFFER,
                QUAD.size * 4,
                floatBufferOf(QUAD),
                GLES30.GL_STATIC_DRAW,
            )
            GLES30.glEnableVertexAttribArray(0)
            GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 16, 0)
            GLES30.glEnableVertexAttribArray(1)
            GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 16, 8)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
            GLES30.glBindVertexArray(0)
        }

        override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
            GLES30.glUseProgram(programHandle)
            GLES30.glBindVertexArray(quadVao)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, inputTexId)
            uniform("uTexture", 0)
            // Effect intensity uniforms (one per effect in the chain).
            for (u in gen.uniforms) uniform(u.name, u.value)
            // Texel step for kernel-based effects (blur/sharpen).
            uniform("uTexelStep", 1f / textureWidth, 1f / textureHeight)
            // Full-frame crop window (the generated kernels read
            // uv/uCrop — same environment as the composition shader).
            uniform("uCrop", 0f, 0f, 1f, 1f)
            // Animated effects (flicker, strobe, VHS tracking, heat) read the frame's own time.
            uniform("uClipTime", presentationTimeUs / 1_000_000f)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
            GLES30.glBindVertexArray(0)
        }

        /**
         * BaseGlShaderProgram defines release() — override it so Media3's teardown
         * actually deletes the program + VAO/VBO instead of relying on context destruction to clean
         * them up.
         */
        override fun release() {
            super.release()
            if (programHandle != 0) { GLES30.glDeleteProgram(programHandle); programHandle = 0 }
            if (quadVbo != 0) { GLES30.glDeleteBuffers(1, intArrayOf(quadVbo), 0); quadVbo = 0 }
            if (quadVao != 0) { GLES30.glDeleteVertexArrays(1, intArrayOf(quadVao), 0); quadVao = 0 }
        }

        private fun uniform(name: String, value: Float) {
            val loc = uniforms.getOrPut(name) { GLES30.glGetUniformLocation(programHandle, name) }
            if (loc >= 0) GLES30.glUniform1f(loc, value)
        }

        private fun uniform(name: String, value: Int) {
            val loc = uniforms.getOrPut(name) { GLES30.glGetUniformLocation(programHandle, name) }
            if (loc >= 0) GLES30.glUniform1i(loc, value)
        }

        private fun uniform(name: String, v0: Float, v1: Float) {
            val loc = uniforms.getOrPut(name) { GLES30.glGetUniformLocation(programHandle, name) }
            if (loc >= 0) GLES30.glUniform2f(loc, v0, v1)
        }

        private fun uniform(name: String, v0: Float, v1: Float, v2: Float, v3: Float) {
            val loc = uniforms.getOrPut(name) { GLES30.glGetUniformLocation(programHandle, name) }
            if (loc >= 0) GLES30.glUniform4f(loc, v0, v1, v2, v3)
        }

        private fun compile(type: Int, source: String): Int {
            // `#version` must be the first line (GLSL ES spec) — normalize raw-
            // string sources (see ShaderSources).
            val s = GLES30.glCreateShader(type)
            GLES30.glShaderSource(s, app.clipforge.media.rendering.gl.ShaderSources.normalize(source))
            GLES30.glCompileShader(s)
            val compiled = IntArray(1)
            GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, compiled, 0)
            if (compiled[0] != GLES30.GL_TRUE) {
                val log = GLES30.glGetShaderInfoLog(s) ?: ""
                GLES30.glDeleteShader(s)
                throw VideoFrameProcessingException("Effect shader compile failed: $log")
            }
            return s
        }

        private companion object {
            val QUAD = floatArrayOf(
                -1f, -1f, 0f, 0f,
                1f, -1f, 1f, 0f,
                -1f, 1f, 0f, 1f,
                1f, 1f, 1f, 1f,
            )

            private val BYTE_ORDER = java.nio.ByteOrder.nativeOrder()

            fun floatBufferOf(arr: FloatArray): java.nio.FloatBuffer =
                java.nio.ByteBuffer.allocateDirect(arr.size * 4)
                    .order(BYTE_ORDER)
                    .asFloatBuffer()
                    .put(arr)
                    .also { it.flip() }
        }
    }
}
