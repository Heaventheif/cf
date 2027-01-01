package app.clipforge.media.preview

import android.opengl.EGL14
import android.opengl.EGLExt
import android.opengl.GLES30
import app.clipforge.media.rendering.gl.GlRenderContext

/** Window framebuffer size in pixels (minimum 1x1). */
internal fun previewWindowSize(g: GlRenderContext): Pair<Int, Int> {
    val a = IntArray(1)
    EGL14.eglQuerySurface(g.display, g.eglSurface, EGL14.EGL_WIDTH, a, 0); val w = a[0]
    EGL14.eglQuerySurface(g.display, g.eglSurface, EGL14.EGL_HEIGHT, a, 0)
    return w.coerceAtLeast(1) to a[0].coerceAtLeast(1)
}

/**
 * Blits the offscreen [tgt] FBO to the window surface and presents it at [presentationNanos].
 * The presentation timestamp is set from the frame pacer so the surface queues the right vsync.
 */
internal fun presentPreviewFrame(g: GlRenderContext, tgt: PreviewTarget, presentationNanos: Long) {
    val (ww, wh) = previewWindowSize(g)
    GLES30.glDisable(GLES30.GL_SCISSOR_TEST)      // blit honours scissor; a leftover scissor would crop the preview
    GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, tgt.fbo)
    GLES30.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, 0)
    GLES30.glBlitFramebuffer(0, 0, tgt.width, tgt.height, 0, 0, ww, wh, GLES30.GL_COLOR_BUFFER_BIT, GLES30.GL_LINEAR)
    GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    EGLExt.eglPresentationTimeANDROID(g.display, g.eglSurface, presentationNanos)
    g.swap()
}

    // offscreen target

    /** FBO the composition renders into at preview resolution; blitted (scaled) to the window. */
    internal class PreviewTarget(var width: Int, var height: Int) {
        var fbo = 0
            private set
        private var tex = 0
        /** Reused id scratch (GL id queries and deletes; GL thread only). */
        private val scratch = IntArray(1)

        init { create() }

        private fun create() {
            GLES30.glGenTextures(1, scratch, 0); tex = scratch[0]
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, width, height, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glGenFramebuffers(1, scratch, 0); fbo = scratch[0]
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
            GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, tex, 0)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        }

        fun resize(w: Int, h: Int) { release(); width = w; height = h; create() }

        fun release() {
            // The id lands in the REUSED scratch before each delete (two throwaway
            // intArrayOf per quality-resize were pure render-thread churn).
            if (fbo != 0) { scratch[0] = fbo; GLES30.glDeleteFramebuffers(1, scratch, 0); fbo = 0 }
            if (tex != 0) { scratch[0] = tex; GLES30.glDeleteTextures(1, scratch, 0); tex = 0 }
        }
    }
