package app.clipforge.media.rendering.gl

import android.opengl.EGL14
import android.opengl.GLES30
import androidx.test.runner.AndroidJUnit4
import app.clipforge.core.model.project.EffectInstance
import app.clipforge.core.model.animation.KeyframeEvaluator
import app.clipforge.media.effects.EffectShaders
import app.clipforge.core.model.rendering.BlendModes
import app.clipforge.core.model.rendering.Masks
import app.clipforge.media.rendering.RenderScene
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * DEFECT A (readback blend black holes) — DEVICE TEST: renders a masked MULTIPLY layer over a
 * backdrop through the REAL CompositionRenderer readback path (acc → blit → GL_BLEND off) and
 * asserts the pixels OUTSIDE the mask keep the backdrop. The old
 * `if (alpha <= 0.0) { fragColor = vec4(0.0); return; }` wrote transparent black there and
 * punched holes in the pre-populated target. Complement of the string-level assertions in
 * ShaderSourcesTest; needs a real EGL context (compile-only in the JVM sandbox, runs on
 * a device via :media:connectedDebugAndroidTest).
 */
@RunWith(AndroidJUnit4::class)
class MaskedReadbackBlendInstrumentedTest {

    private companion object {
        const val W = 64
        const val H = 48
    }

    private var display: EglContextHandle? = null

    @Before
    fun setUpEglContext() {
        display = EglContextHandle.create()
        assertTrue("EGL context could not be created", display != null)
    }

    @After
    fun tearDownEglContext() {
        display?.release()
        display = null
    }

    /** Minimal self-contained offscreen GLES 3.0 context (same recipe as the compile test). */
    private class EglContextHandle private constructor(
        private val display: android.opengl.EGLDisplay,
        private val context: android.opengl.EGLContext,
        private val surface: android.opengl.EGLSurface,
    ) {
        companion object {
            fun create(): EglContextHandle? {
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
                return EglContextHandle(display, context, surface)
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

    /** A WxH texture filled with one color. */
    private fun solidTexture(r: Int, g: Int, b: Int): Int {
        val tex = IntArray(1)
        GLES30.glGenTextures(1, tex, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex[0])
        val pixels = IntArray(W * H) { 0xFF shl 24 or (b shl 16) or (g shl 8) or r }
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, W, H, 0,
            GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE,
            java.nio.ByteBuffer.allocateDirect(W * H * 4)
                .order(java.nio.ByteOrder.nativeOrder())
                .apply { asIntBuffer().put(pixels) },
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        return tex[0]
    }

    private fun layer(
        texId: Int,
        blend: BlendModes.BlendMode,
        mask: Masks.Mask?,
    ): Pair<RenderScene.Layer, CompositionRenderer.LayerTexture> {
        val l = RenderScene.Layer(
            clipId = "clip-masked",
            kind = app.clipforge.media.rendering.CompositionEngine.Layer.Kind.IMAGE,
            z = 1,
            rect = RenderScene.Rect(0f, 0f, 1f, 1f),
            transform = KeyframeEvaluator.TransformSample(
                positionX = 0.5, positionY = 0.5, scale = 1.0, rotationDegrees = 0.0, opacity = 1.0,
            ),
            blend = blend,
            mask = mask,
            effects = listOf(
                EffectInstance(id = "e1", typeId = "effect.brightness", parameters = mapOf("intensity" to 0.5)),
            ),
        )
        return l to CompositionRenderer.LayerTexture(texId, oes = false, texW = W, texH = H)
    }

    /** Reads the FBO's color pixels as native-order ARGB ints. */
    private fun readPixels(fbo: FboPool.Fbo): IntArray {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo.id)
        val buf = java.nio.ByteBuffer.allocateDirect(W * H * 4).order(java.nio.ByteOrder.nativeOrder())
        GLES30.glReadPixels(0, 0, W, H, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
        val native = IntArray(W * H)
        buf.asIntBuffer().get(native)
        // glReadPixels returns RGBA bytes; as ARGB ints (big-endian view) each pixel is
        // 0xAABBGGRR — normalize to 0xAARRGGBB for the assertions. NOTE: Kotlin infix
        // `shl`/`and`/`or` share precedence, so every shift/mask needs explicit parens.
        return IntArray(W * H) { i ->
            val v = native[i]
            ((0xFF shl 24) or ((v and 0xFF) shl 16) or (((v shr 8) and 0xFF) shl 8) or ((v shr 16) and 0xFF))
        }
    }

    /**
     * A MASKED MULTIPLY layer over a white backdrop: inside the mask the backdrop is
     * multiplied by the layer color; OUTSIDE the mask the white backdrop must SURVIVE —
     * the early-return bug replaced it with black.
     */
    @Test
    fun maskedMultiplyKeepsTheBackdropOutsideTheMask() {
        val backdropTex = solidTexture(255, 255, 255)          // white base layer (NORMAL)
        val overlayTex = solidTexture(128, 128, 128)           // gray MULTIPLY layer
        // A small centered rect mask: everything outside its 0.3-wide window has alpha 0.
        val mask = Masks.Mask(
            shape = Masks.Mask.Shape.RECTANGLE,
            centerX = 0.5f, centerY = 0.5f, halfWidth = 0.15f, halfHeight = 0.15f, feather = 0.0,
        )

        val renderer = CompositionRenderer()
        val pool = FboPool()
        val oes = OesCompositionRenderer()
        val backdrop = RenderScene.Layer(
            clipId = "clip-backdrop",
            kind = app.clipforge.media.rendering.CompositionEngine.Layer.Kind.IMAGE,
            z = 0,
            rect = RenderScene.Rect(0f, 0f, 1f, 1f),
            transform = KeyframeEvaluator.TransformSample(
                positionX = 0.5, positionY = 0.5, scale = 1.0, rotationDegrees = 0.0, opacity = 1.0,
            ),
        )

        val target = pool.acquire(W, H)
        try {
            renderer.renderComposited(
                layers = listOf(
                    backdrop to CompositionRenderer.LayerTexture(backdropTex, oes = false, texW = W, texH = H),
                    layer(overlayTex, BlendModes.BlendMode.MULTIPLY, mask),
                ),
                oes = oes,
                targetFbo = target.id,
                width = W,
                height = H,
                pool = pool,
            )

            val px = readPixels(target)
            // OUTSIDE the mask (corner pixel): the white backdrop, NOT black (glReadPixels
            // is bottom-up: row 0 is the BOTTOM; the mask covers the center either way).
            assertEquals(
                "outside the mask the backdrop must survive (was: black holes)",
                0xFFFFFFFF.toInt(),
                px[0],
            )
            // INSIDE the mask (center pixel): white × gray ≈ 0.5 gray under MULTIPLY.
            val center = px[(H / 2) * W + W / 2]
            assertTrue(
                "inside the mask MULTIPLY must darken the backdrop (got ${"0x" + Integer.toHexString(center)})",
                ((center shr 16) and 0xFF) < 200,
            )
        } finally {
            pool.release(target)
        }
    }
}
