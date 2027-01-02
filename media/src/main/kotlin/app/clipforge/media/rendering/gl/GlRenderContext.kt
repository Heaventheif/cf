package app.clipforge.media.rendering.gl

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface

/**
 * GlRenderContext (P4 §4.1): owns the EGL context used by the composition renderer. The render
 * thread pattern
 */
class GlRenderContext private constructor(
    private val eglDisplay: EGLDisplay,
    private val eglContext: EGLContext,
    internal val eglSurface: EGLSurface?,
    /** Review A3: true when [eglContext] is OWNED by another GlRenderContext —
     *  release() then destroys only THIS surface and never the shared context. */
    private val sharesContext: Boolean = false,
) {

    /** The display (for EGL extension calls, e.g. eglPresentationTimeANDROID). */
    internal val display: EGLDisplay get() = eglDisplay

    /** The context (for the shared-context window wrapper). */
    internal val context: EGLContext get() = eglContext

    fun makeCurrent(): Boolean {
        if (!EGL14.eglMakeCurrent(
                eglDisplay,
                eglSurface ?: EGL14.EGL_NO_SURFACE,
                eglSurface ?: EGL14.EGL_NO_SURFACE,
                eglContext,
            )
        ) return false
        return true
    }

    /** Presents to the window surface (preview only; offscreen has no swap). */
    fun swap(): Boolean =
        eglSurface != null && EGL14.eglSwapBuffers(eglDisplay, eglSurface)

    /** Destroys context/surface and disconnects the thread. */
    fun release() {
        if (sharesContext) {
            // Secondary surface-only wrapper: unbind from the thread, destroy OUR surface; the context
            // (and the thread-release, which is owned by the primary's release path) stays alive.
            runCatching { EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT) }
            if (eglSurface != null && eglSurface != EGL14.EGL_NO_SURFACE) {
                runCatching { EGL14.eglDestroySurface(eglDisplay, eglSurface) }
            }
            return
        }
        runCatching { EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT) }
        if (eglSurface != null && eglSurface != EGL14.EGL_NO_SURFACE) {
            runCatching { EGL14.eglDestroySurface(eglDisplay, eglSurface) }
        }
        runCatching { EGL14.eglDestroyContext(eglDisplay, eglContext) }
        runCatching { EGL14.eglReleaseThread() }
    }

    companion object {
        private const val EGL_RECORDABLE_ANDROID = 0x3142

        /**
         * Offscreen context for EXPORT: pbuffer 1x1 (resized implicitly by the FBOs the renderer
         * targets — the pbuffer is only a context anchor).
         */
        fun createOffscreen(): GlRenderContext? {
            val (display, config) = initEgl() ?: return null

            val pbuffer = intArrayOf(
                EGL14.EGL_WIDTH, 1,
                EGL14.EGL_HEIGHT, 1,
                EGL14.EGL_NONE,
            )
            val surface = EGL14.eglCreatePbufferSurface(display, config, pbuffer, 0)
            if (surface == null || surface == EGL14.EGL_NO_SURFACE) return null

            val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE)
            val context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
            if (context == null || context == EGL14.EGL_NO_CONTEXT) {
                EGL14.eglDestroySurface(display, surface)
                return null
            }
            return GlRenderContext(display, context, surface)
        }

        /**
         * Window context for PREVIEW: draws into [surface] (e.g. a SurfaceView/TextureView surface
         * owned by the UI layer — NOT released by us; see [release]).
         */
        fun createWindow(surface: android.view.Surface): GlRenderContext? {
            val (display, config) = initEgl() ?: return null

            val winAttribs = intArrayOf(EGL14.EGL_NONE)
            val eglSurface = EGL14.eglCreateWindowSurface(display, config, surface, winAttribs, 0)
            if (eglSurface == null || eglSurface == EGL14.EGL_NO_SURFACE) return null

            val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE)
            val context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
            if (context == null || context == EGL14.EGL_NO_CONTEXT) {
                EGL14.eglDestroySurface(display, eglSurface)
                return null
            }
            return GlRenderContext(display, context, eglSurface)
        }

        /**
         * A window surface for the EXPORT encoder input — created on the SAME
         * display+context as [base], so drawing into it never crosses a context boundary (no texture
         * invalidation).
         */
        fun createWindowOn(surface: android.view.Surface, base: GlRenderContext): GlRenderContext? {
            // Prefer the SAME RGBA8888/ES3/recordable config the base was
            // created with; fall back to any config if none matches.
            val cfg = try { configFor(base.display) } catch (_: IllegalStateException) { return null }
            val eglSurface = EGL14.eglCreateWindowSurface(base.display, cfg, surface, intArrayOf(EGL14.EGL_NONE), 0)
            if (eglSurface == null || eglSurface == EGL14.EGL_NO_SURFACE) return null
            return GlRenderContext(base.display, base.context, eglSurface, sharesContext = true)
        }

        private fun configFor(display: EGLDisplay): EGLConfig {
            // Match the base context's config class (RGBA8888, ES3-capable,
            // recordable for encoder input surfaces).
            val attribs = intArrayOf(
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, 0x40,   // EGL_OPENGL_ES3_BIT
                EGL14.EGL_NONE,
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val num = IntArray(1)
            if (EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, num, 0) && num[0] > 0) {
                return configs[0]!!
            }
            // Unreachable in practice (a valid display always yields one).
            error("No EGLConfig available for the export window surface")
        }

        /** Common EGL bootstrap: display + an RGBA8888 ES3-capable config. */
        private fun initEgl(): Pair<EGLDisplay, EGLConfig>? {
            val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (display == EGL14.EGL_NO_DISPLAY) return null
            val version = IntArray(2)
            if (!EGL14.eglInitialize(display, version, 0, version, 1)) return null

            val attribs = intArrayOf(
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, 0x40,   // EGL_OPENGL_ES3_BIT
                EGL_RECORDABLE_ANDROID, 1,
                EGL14.EGL_NONE,
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val num = IntArray(1)
            if (!EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, num, 0) || num[0] == 0) {
                return null
            }
            return display to configs[0]!!
        }
    }
}
