package app.clipforge.media.rendering.gl

import android.opengl.GLES30
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * GlProgram (P4 §4.1): thin, reusable wrapper around an OpenGL ES 3.0 shader pair. All GL
 * calls happen on the thread owning the EGL context (the render thread) — this class never
 * creates its own context.
 */
/**
 * One linked shader program with a full-screen quad. [name] appears in every failure message
 * and log line, so a device log names the shader that did not compile instead of a bare type.
 */
class GlProgram(
    private val vertexSource: String,
    private val fragmentSource: String,
    private val name: String = "program",
) {

    class GlException(message: String) : RuntimeException(message)

    companion object {
        /** Fullscreen quad in clip space: two triangles. */
        private val QUAD = floatArrayOf(
            -1f, -1f, 0f, 0f,
            1f, -1f, 1f, 0f,
            -1f, 1f, 0f, 1f,
            1f, 1f, 1f, 1f,
        )
        private const val QUAD_STRIDE = 4 * 4   // 4 floats per vertex

        fun check(name: String) {
            val err = GLES30.glGetError()
            if (err != GLES30.GL_NO_ERROR) throw GlException("GL error $err after $name")
        }
    }

    private var program = 0
    private var quadVao = 0
    private var quadVbo = 0
    private val uniformCache = HashMap<String, Int>()

    fun compile() {
        if (program != 0) return
        val vs = compileShader(GLES30.GL_VERTEX_SHADER, vertexSource)
        val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, fragmentSource)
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
            report("program link failed", log)
            throw GlException("Shader '$name' program link failed: ${log.trim()}")
        }
        program = p

        // Fullscreen quad VAO/VBO.
        val vao = IntArray(1); GLES30.glGenVertexArrays(1, vao, 0); quadVao = vao[0]
        GLES30.glBindVertexArray(quadVao)
        val vbo = IntArray(1); GLES30.glGenBuffers(1, vbo, 0); quadVbo = vbo[0]
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, quadVbo)
        GLES30.glBufferData(
            GLES30.GL_ARRAY_BUFFER,
            QUAD.size * 4,      // 4 bytes per float
            quadBuffer(),
            GLES30.GL_STATIC_DRAW,
        )
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, QUAD_STRIDE, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, QUAD_STRIDE, 8)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glBindVertexArray(0)
    }

    fun use() {
        if (program == 0) throw GlException("GlProgram used before compile()")
        GLES30.glUseProgram(program)
        GLES30.glBindVertexArray(quadVao)
    }

    fun uniform(name: String): Int =
        uniformCache.getOrPut(name) { GLES30.glGetUniformLocation(program, name) }

    fun setInt(name: String, v: Int) { GLES30.glUniform1i(uniform(name), v) }
    fun setFloat(name: String, v: Float) { GLES30.glUniform1f(uniform(name), v) }
    fun setVec2(name: String, x: Float, y: Float) { GLES30.glUniform2f(uniform(name), x, y) }
    fun setVec3(name: String, x: Float, y: Float, z: Float) { GLES30.glUniform3f(uniform(name), x, y, z) }
    fun setVec4(name: String, x: Float, y: Float, z: Float, w: Float) {
        GLES30.glUniform4f(uniform(name), x, y, z, w)
    }

    fun setMat4(name: String, m: FloatArray) {
        GLES30.glUniformMatrix4fv(uniform(name), 1, false, m, 0)
    }

    fun drawQuad() {
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
    }

    fun release() {
        if (program != 0) { GLES30.glDeleteProgram(program); program = 0 }
        if (quadVbo != 0) { GLES30.glDeleteBuffers(1, intArrayOf(quadVbo), 0); quadVbo = 0 }
        if (quadVao != 0) { GLES30.glDeleteVertexArrays(1, intArrayOf(quadVao), 0); quadVao = 0 }
        uniformCache.clear()
    }

    /** A failed compile or link is logged with the shader's first lines; the info log alone often names only a line number. */
    private fun report(step: String, log: String) {
        android.util.Log.e("ClipForgeShader", "Shader '$name' $step: ${log.trim()}")
    }

    private fun quadBuffer(): FloatBuffer =
        ByteBuffer.allocateDirect(QUAD.size * 4).order(ByteOrder.nativeOrder())
            .asFloatBuffer().apply { put(QUAD); position(0) }

    private fun compileShader(type: Int, source: String): Int {
        // `#version` must be the first line (GLSL ES spec). The const raw-string sources
        // start with a blank line; strict mobile compilers (PowerVR P0005) reject that.
        // Normalize first.
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, ShaderSources.normalize(source))
        GLES30.glCompileShader(shader)
        val ok = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] != GLES30.GL_TRUE) {
            val log = GLES30.glGetShaderInfoLog(shader) ?: ""
            GLES30.glDeleteShader(shader)
            report("shader compile failed ($type)", log)
            throw GlException("Shader '$name' compile failed ($type): ${log.trim()}")
        }
        return shader
    }
}
