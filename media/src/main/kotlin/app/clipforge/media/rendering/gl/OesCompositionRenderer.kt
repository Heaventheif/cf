package app.clipforge.media.rendering.gl

import android.opengl.GLES11Ext
import android.opengl.GLES30

/**
 * OesCompositionRenderer (P4 §4.1 → P2 unified): converts one video frame living in
 * GL_TEXTURE_EXTERNAL_OES into a regular GL_TEXTURE_2D by drawing it once through a
 * samplerExternalOES program into a framebuffer.
 */
class OesCompositionRenderer {

    private var program: GlProgram? = null
    private var initialized = false

    fun ensureInitialized() {
        if (initialized) return
        // The OES variant is assembled in ShaderSources too (needs samplerExternalOES + its own
        // #extension, so it stays a separate, minimal CONVERSION shader — everything else goes through
        // the one composition template).
        program = GlProgram(VERTEX_SHADER, ShaderSources.OES_CONVERSION_FRAGMENT_SHADER).also { it.compile() }
        initialized = true
    }

    /**
     * Converts the OES [textureId] into the texture attached to [targetFbo] (a scratch FBO from
     * FboPool, sized [width]x[height]). GL thread only.
     */
    fun convertTo2D(
        textureId: Int,
        targetFbo: Int,
        width: Int,
        height: Int,
        texMatrix: FloatArray = IDENTITY,
    ) {
        if (textureId <= 0) return
        ensureInitialized()
        val p = program ?: return
        // Restore the caller's framebuffer: the composition target is often already bound
        // (the single-layer fast path draws into it right after this conversion).
        val prevFbo = IntArray(1)
        GLES30.glGetIntegerv(GLES30.GL_FRAMEBUFFER_BINDING, prevFbo, 0)
        // Low #15: restore the caller's viewport too — the 0..width/height conversion viewport used
        // to leak into the composition draw that follows.
        val prevViewport = IntArray(4)
        GLES30.glGetIntegerv(GLES30.GL_VIEWPORT, prevViewport, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, targetFbo)
        GLES30.glViewport(0, 0, width, height)
        p.use()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
        p.setInt("uTexture", 0)
        // Apply the SurfaceTexture transform (vertical flip + rotation).
        p.setMat4("uTexMatrix", texMatrix)
        p.drawQuad()
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, prevFbo[0])
        GLES30.glViewport(prevViewport[0], prevViewport[1], prevViewport[2], prevViewport[3])
    }

    fun release() {
        program?.release()
        program = null
        initialized = false
    }

    companion object {
        private val IDENTITY = floatArrayOf(
            1f, 0f, 0f, 0f,
            0f, 1f, 0f, 0f,
            0f, 0f, 1f, 0f,
            0f, 0f, 0f, 1f,
        )

        private const val VERTEX_SHADER = """
            #version 300 es
            layout(location = 0) in vec2 aPos;
            layout(location = 1) in vec2 aUV;
            uniform mat4 uTexMatrix;
            out vec2 vUV;
            void main() {
                vUV = (uTexMatrix * vec4(aUV, 0.0, 1.0)).xy;
                gl_Position = vec4(aPos, 0.0, 1.0);
            }
        """

    }
}
