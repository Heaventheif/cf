@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package app.clipforge.media.effects


import android.content.Context
import android.opengl.GLES30
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import app.clipforge.media.transition.Transitions
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * TransitionAlphaEffect: renders fade / dissolve transitions in the Media3 TRANSFORMER export
 * path.
 */
class TransitionAlphaEffect private constructor(
    private val visibility: (Long) -> Double,
) : GlEffect {

    override fun toGlShaderProgram(context: Context, useHardwareTexture: Boolean): BaseGlShaderProgram =
        Program(visibility)

    /**
     * Pure: the layer visibility (0..1) at the presentation time Media3 hands the effect — the
     * composition timeline in microseconds, see `TransformerExportService.itemEffectPresentationTimeUs`.
     * The GL program draws with exactly this value (no GL context needed to evaluate it).
     */
    fun visibilityAt(presentationTimeUs: Long): Double = visibility(presentationTimeUs).coerceIn(0.0, 1.0)

    companion object {
        /** Effect for a clip EXITING through a transition at [boundaryUs]. */
        fun outgoing(
            transition: app.clipforge.core.model.project.TransitionInstance,
            boundaryUs: Long,
        ): TransitionAlphaEffect = TransitionAlphaEffect { t ->
            Transitions.outgoingVisibility(transition, boundaryUs, t)
        }

        /** Effect for a clip ENTERING through a transition at [boundaryUs]. */
        fun incoming(
            transition: app.clipforge.core.model.project.TransitionInstance,
            boundaryUs: Long,
        ): TransitionAlphaEffect = TransitionAlphaEffect { t ->
            Transitions.incomingVisibility(transition, boundaryUs, t)
        }

        /**
         * Preview-parity variants: the fade runs across the CLIP window
         * ([clipStartUs]..[clipStartUs]+span incoming, end-span..end outgoing), exactly like
         * [Transitions.progressWithinClip] in the GL composition path — NOT centered on the boundary
         * (which started every exported clip at 50% opacity and halved the fade duration).
         */
        fun incomingWithinClip(
            transition: app.clipforge.core.model.project.TransitionInstance,
            clipStartUs: Long,
            clipEndUs: Long,
        ): TransitionAlphaEffect = TransitionAlphaEffect { t ->
            Transitions.progressWithinClip(transition, clipStartUs, clipEndUs, t, incoming = true) ?: 1.0
        }

        fun outgoingWithinClip(
            transition: app.clipforge.core.model.project.TransitionInstance,
            clipStartUs: Long,
            clipEndUs: Long,
        ): TransitionAlphaEffect = TransitionAlphaEffect { t ->
            (Transitions.progressWithinClip(transition, clipStartUs, clipEndUs, t, incoming = false)
                ?.let { 1.0 - it }) ?: 1.0
        }
    }

    /** Alpha-multiply program (single input, full-screen quad, premultiplied). */
    private class Program(
        private val visibility: (Long) -> Double,
    ) : BaseGlShaderProgram(true, 1) {

        private var programHandle = 0
        private var quadVao = 0
        private var quadVbo = 0

        override fun configure(inputWidth: Int, inputHeight: Int): androidx.media3.common.util.Size {
            if (programHandle == 0) {
                val vs = compile(GLES30.GL_VERTEX_SHADER, VERTEX_SHADER)
                val fs = compile(GLES30.GL_FRAGMENT_SHADER, FRAGMENT_SHADER)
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
                    throw VideoFrameProcessingException("Transition shader link failed: $log")
                }
                programHandle = p

                val vao = IntArray(1); GLES30.glGenVertexArrays(1, vao, 0); quadVao = vao[0]
                GLES30.glBindVertexArray(quadVao)
                val vbo = IntArray(1); GLES30.glGenBuffers(1, vbo, 0); quadVbo = vbo[0]
                GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, quadVbo)
                GLES30.glBufferData(
                    GLES30.GL_ARRAY_BUFFER, QUAD.size * 4,
                    floatBufferOf(QUAD), GLES30.GL_STATIC_DRAW,
                )
                GLES30.glEnableVertexAttribArray(0)
                GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 16, 0)
                GLES30.glEnableVertexAttribArray(1)
                GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 16, 8)
                GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
                GLES30.glBindVertexArray(0)
            }
            return androidx.media3.common.util.Size(inputWidth, inputHeight)
        }

        override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
            val alpha = visibility(presentationTimeUs).coerceIn(0.0, 1.0).toFloat()
            if (alpha <= 0f) {
                // Fully invisible: draw nothing (the previous frame's result stays — but the input is opaque
                // black-backed; clearing to transparent is the correct "gone" state).
            }
            GLES30.glUseProgram(programHandle)
            GLES30.glBindVertexArray(quadVao)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, inputTexId)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(programHandle, "uTexture"), 0)
            GLES30.glUniform1f(GLES30.glGetUniformLocation(programHandle, "uAlpha"), alpha)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
            GLES30.glBindVertexArray(0)
        }

        /**
         * BaseGlShaderProgram defines release() — override it so Media3's teardown
         * actually deletes the program + VAO/VBO.
         */
        override fun release() {
            super.release()
            if (programHandle != 0) { GLES30.glDeleteProgram(programHandle); programHandle = 0 }
            if (quadVbo != 0) { GLES30.glDeleteBuffers(1, intArrayOf(quadVbo), 0); quadVbo = 0 }
            if (quadVao != 0) { GLES30.glDeleteVertexArrays(1, intArrayOf(quadVao), 0); quadVao = 0 }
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
                throw VideoFrameProcessingException("Transition shader compile failed: $log")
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

            fun floatBufferOf(arr: FloatArray): java.nio.FloatBuffer =
                ByteBuffer.allocateDirect(arr.size * 4)
                    .order(ByteOrder.nativeOrder())
                    .asFloatBuffer()
                    .put(arr)
                    .also { it.flip() }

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

            private const val FRAGMENT_SHADER = """
                #version 300 es
                precision mediump float;
                in vec2 vUV;
                uniform sampler2D uTexture;
                uniform float uAlpha;
                out vec4 fragColor;
                void main() {
                    vec4 c = texture(uTexture, vUV);
                    fragColor = vec4(c.rgb * uAlpha, c.a * uAlpha);
                }
            """
        }
    }
}
