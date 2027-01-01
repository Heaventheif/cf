package app.clipforge.media.rendering.gl

import android.opengl.GLES30
import app.clipforge.core.model.rendering.BackgroundRemoval
import kotlin.math.max
import kotlin.math.min

/**
 * Background-removal pre-pass. Runs BEFORE the composition shader of a cutout layer and hands
 * it a "clean" texture: the refined subject matte in the alpha, the decontaminated subject
 * colour, and — for the color / blur / image replacements — the backdrop already composited
 * behind it. The composition shader then draws that texture (mask, wipe, corner, blend and the
 * EFFECT CHAIN on the clean picture). GL thread only.
 *
 * Matte path:
 *  1. CHOKE / FEATHER on the model matte itself (true erode / dilate, Gaussian): the shape of
 *     the matte changes, not just its threshold;
 *  2. UPSAMPLE: the low-resolution matte is scaled to the picture with a joint bilateral filter
 *     guided by the picture's luma, so the matte edge follows the subject's edge;
 *  3. BACKDROP: the background colour blurred in two separable passes, weighted by (1 - matte)
 *     so the subject never bleeds into its own blurred backdrop;
 *  4. CLEAN: the edge colour is recovered against the LOCAL backdrop estimate (decontamination)
 *     and the replacement is composited behind the subject.
 */
internal class CutoutRefinePass {

    private class Target {
        var id = 0
        var texture = 0
        var width = 0
        var height = 0
        var r8 = false
    }

    private var upsampleProgram: GlProgram? = null
    private var backdropProgram: GlProgram? = null
    private var cleanProgram: GlProgram? = null
    private val choked = Target()
    private val featherH = Target()
    private val featherV = Target()
    private val matte = Target()
    private val blurH = Target()
    private val blurV = Target()
    private val clean = Target()

    /**
     * The texture the layer must be drawn from for [settings] with the model matte [maskTex]
     * (the cutout stage's R8 texture of [maskW] x [maskH] texels), or [sourceTex] when nothing
     * can be refined. [background] is the background image texture ([REPLACE_IMAGE]).
     */
    fun process(
        sourceTex: Int,
        srcW: Int,
        srcH: Int,
        maskTex: Int,
        maskW: Int,
        maskH: Int,
        settings: BackgroundRemoval.Settings,
        background: CompositionRenderer.LayerTexture?,
    ): Int {
        val maskOk = maskW > 0 && maskH > 0
        val sourceOk = srcW > 0 && srcH > 0
        if (!maskOk || !sourceOk) return sourceTex
        val scale = min(1.0, ChromaKeyPass.MASK_MAX_SIDE.toDouble() / max(1, max(srcW, srcH)))
        val cw = max(1, (srcW * scale).toInt())
        val ch = max(1, (srcH * scale).toInt())
        ensure(clean, srcW, srcH, r8 = false)
        ensure(matte, cw, ch, r8 = true)
        ensure(blurH, cw, ch, r8 = false)
        ensure(blurV, cw, ch, r8 = false)

        // 1. Choke and feather on the model matte.
        var mask = maskTex
        val radius = (settings.edgeShift * ChromaKeyPass.CHOKE_PIXELS).toFloat()
        if (kotlin.math.abs(radius) >= 0.5f) {
            ensure(choked, maskW, maskH, r8 = true)
            draw(choke(), choked, mask, "uMask") { p ->
                p.setVec2("uMaskTexel", 1f / maskW, 1f / maskH)
                p.setFloat("uRadius", radius)
            }
            mask = choked.texture
        }
        val sigma = (settings.edgeFeather * ChromaKeyPass.FEATHER_PIXELS).toFloat()
        if (sigma >= 0.5f) {
            ensure(featherH, maskW, maskH, r8 = true)
            ensure(featherV, maskW, maskH, r8 = true)
            val step = sigma / 2f
            draw(blur(), featherH, mask, "uMask") { p -> p.setVec2("uStep", step / maskW, 0f) }
            draw(blur(), featherV, featherH.texture, "uMask") { p -> p.setVec2("uStep", 0f, step / maskH) }
            mask = featherV.texture
        }

        // 2. Joint bilateral upsample guided by the picture, through the confidence ramp.
        val (low, high) = BackgroundRemoval.matteRange(settings)
        draw(upsample(), matte, sourceTex, "uTexture") { p ->
            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, mask)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            p.setInt("uMask", 1)
            p.setVec2("uGuideTexel", 1f / srcW, 1f / srcH)
            p.setFloat("uRadius", JOINT_RADIUS_TEXELS)
            p.setFloat("uRangeLow", low.toFloat())
            p.setFloat("uRangeHigh", high.toFloat())
            p.setInt("uInvert", if (settings.invert) 1 else 0)
        }

        // 3. Backdrop blurred without the subject (normalized convolution: colour and weight).
        val blurRadius = max(settings.backgroundBlur * BLUR_PIXELS.toDouble(), DECONTAMINATE_PIXELS.toDouble()).toFloat()
        val step = blurRadius / 2f / cw
        draw(backdrop(), blurH, sourceTex, "uSrc") { p ->
            bindMatte(p, matte.texture)
            p.setVec2("uStep", step, 0f)
            p.setVec2("uWeight", 1f, 0f)
        }
        draw(backdrop(), blurV, blurH.texture, "uSrc") { p ->
            bindMatte(p, matte.texture)
            p.setVec2("uStep", 0f, blurRadius / 2f / ch)
            p.setVec2("uWeight", 0f, 1f)
        }

        // 4. Clean colour + backdrop composite.
        val mode = BackgroundRemoval.replacementIndex(settings) + 1
        val finalMatte = matte.texture
        val finalBlur = blurV.texture
        draw(clean(), clean, sourceTex, "uTexture") { p ->
            bindMatte(p, finalMatte)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, finalBlur)
            // Without a background image the sampler reads the matte: the image branch is off.
            GLES30.glActiveTexture(GLES30.GL_TEXTURE3)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, background?.id?.takeIf { it > 0 } ?: finalMatte)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            p.setInt("uBgBlur", 2)
            p.setInt("uBackground", 3)
            if (background != null && background.id > 0) {
                val layerAspect = srcW.toDouble() / srcH
                val imageAspect = background.texW.toDouble().coerceAtLeast(1.0) / background.texH.coerceAtLeast(1)
                val (w0, h0, _) = BackgroundRemoval.backgroundUv(
                    0.0, 0.0, layerAspect, imageAspect, settings.backgroundFit, settings.backgroundZoom, 0.0, 0.0,
                )
                val (w1, h1, _) = BackgroundRemoval.backgroundUv(
                    1.0, 1.0, layerAspect, imageAspect, settings.backgroundFit, settings.backgroundZoom, 0.0, 0.0,
                )
                p.setVec4("uBgWindow", w0.toFloat(), h0.toFloat(), (w1 - w0).toFloat(), (h1 - h0).toFloat())
                p.setVec2("uBgPan", (settings.backgroundPanX * 0.5).toFloat(), (settings.backgroundPanY * 0.5).toFloat())
            }
            p.setInt("uMode", mode)
            p.setVec4(
                "uCutoutColor",
                ((settings.replacementColor shr 16) and 0xFF).toFloat() / 255f,
                ((settings.replacementColor shr 8) and 0xFF).toFloat() / 255f,
                (settings.replacementColor and 0xFF).toFloat() / 255f,
                1f,
            )
        }
        return clean.texture
    }

    /** Frees every GL object. Idempotent. */
    fun release() {
        listOf(choked, featherH, featherV, matte, blurH, blurV, clean).forEach { t ->
            if (t.id != 0) GLES30.glDeleteFramebuffers(1, intArrayOf(t.id), 0)
            if (t.texture != 0) GLES30.glDeleteTextures(1, intArrayOf(t.texture), 0)
            t.id = 0
            t.texture = 0
            t.width = 0
            t.height = 0
        }
        listOf(chokeProgram, blurProgram, upsampleProgram, backdropProgram, cleanProgram).forEach { it?.release() }
        chokeProgram = null
        blurProgram = null
        upsampleProgram = null
        backdropProgram = null
        cleanProgram = null
    }

    private fun choke(): GlProgram = chokeProgram ?: GlProgram(ChromaKeyPass.QUAD_VERTEX, ChromaKeyPass.CHOKE_FRAGMENT)
        .also { it.compile(); chokeProgram = it }

    private fun blur(): GlProgram = blurProgram ?: GlProgram(ChromaKeyPass.QUAD_VERTEX, ChromaKeyPass.BLUR_FRAGMENT)
        .also { it.compile(); blurProgram = it }

    private fun upsample(): GlProgram = upsampleProgram ?: program(UPSAMPLE_FRAGMENT) { upsampleProgram = it }

    private fun backdrop(): GlProgram = backdropProgram ?: program(BACKDROP_FRAGMENT) { backdropProgram = it }

    private fun clean(): GlProgram = cleanProgram ?: program(CLEAN_FRAGMENT) { cleanProgram = it }

    private fun program(source: String, store: (GlProgram) -> Unit): GlProgram =
        GlProgram(ChromaKeyPass.QUAD_VERTEX, source).also { it.compile(); store(it) }

    private var chokeProgram: GlProgram? = null
    private var blurProgram: GlProgram? = null

    private fun bindMatte(p: GlProgram, texture: Int) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        p.setInt("uMatte", 1)
    }

    /** Creates or resizes [t] (R8 or RGBA8, linear, clamped). */
    private fun ensure(t: Target, width: Int, height: Int, r8: Boolean) {
        val sameSize = t.width == width && t.height == height && t.r8 == r8
        if (t.id != 0 && sameSize) return
        if (t.id != 0) GLES30.glDeleteFramebuffers(1, intArrayOf(t.id), 0)
        if (t.texture != 0) GLES30.glDeleteTextures(1, intArrayOf(t.texture), 0)
        val tex = IntArray(1)
        GLES30.glGenTextures(1, tex, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex[0])
        // GLES 3.0 table 3.2: an RGBA8 texture takes GL_RED nowhere; the format must follow the
        // internal format or the call raises GL_INVALID_OPERATION and the texture stays incomplete.
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D,
            0,
            if (r8) GLES30.GL_R8 else GLES30.GL_RGBA8,
            width,
            height,
            0,
            if (r8) GLES30.GL_RED else GLES30.GL_RGBA,
            GLES30.GL_UNSIGNED_BYTE,
            null,
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        val fb = IntArray(1)
        GLES30.glGenFramebuffers(1, fb, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fb[0])
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, tex[0], 0,
        )
        t.id = fb[0]
        t.texture = tex[0]
        t.width = width
        t.height = height
        t.r8 = r8
    }

    /** Draws the fullscreen quad of [p] into [t]; [tex] is unit 0 as [sampler], [uniforms] does the rest. */
    private fun draw(p: GlProgram, t: Target, tex: Int, sampler: String, uniforms: (GlProgram) -> Unit) {
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, t.id)
        GLES30.glViewport(0, 0, t.width, t.height)
        p.use()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
        p.setInt(sampler, 0)
        uniforms(p)
        p.drawQuad()
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    companion object {
        /** Full backdrop blur in texels of the matte chain; the minimum that still decontaminates. */
        const val BLUR_PIXELS = 40f
        const val DECONTAMINATE_PIXELS = 6f

        /** Reach of the joint bilateral taps, in texels of the picture. */
        const val JOINT_RADIUS_TEXELS = 2f

        private val UPSAMPLE_FRAGMENT = """
            #version 300 es
            precision highp float;
            in vec2 vUV;
            uniform sampler2D uTexture;
            uniform sampler2D uMask;
            uniform vec2 uGuideTexel;
            uniform float uRadius;
            uniform float uRangeLow;
            uniform float uRangeHigh;
            uniform int uInvert;
            out vec4 fragColor;

            float luma(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }

            void main() {
                float g0 = luma(texture(uTexture, vUV).rgb);
                float sum = 0.0;
                float wsum = 0.0;
                // 3 x 3 joint bilateral taps: the low-resolution matte is weighed by the picture's
                // similarity around the tap, so the edge lands on the subject's own edge.
                for (int j = -1; j <= 1; j++) {
                    for (int i = -1; i <= 1; i++) {
                        vec2 o = vec2(float(i), float(j)) * uRadius * uGuideTexel;
                        float spatial = (i == 0 ? 2.0 : 1.0) * (j == 0 ? 2.0 : 1.0);
                        float dc = luma(texture(uTexture, vUV + o).rgb) - g0;
                        float w = spatial * exp(-dc * dc / 0.02);
                        sum += w * texture(uMask, vUV + o).r;
                        wsum += w;
                    }
                }
                float a = smoothstep(uRangeLow, uRangeHigh, sum / max(wsum, 1e-5));
                if (uInvert == 1) a = 1.0 - a;
                fragColor = vec4(a, 0.0, 0.0, 1.0);
            }
        """.trimIndent()

        private val BACKDROP_FRAGMENT = """
            #version 300 es
            precision highp float;
            in vec2 vUV;
            uniform sampler2D uSrc;
            uniform sampler2D uMatte;
            uniform vec2 uStep;
            uniform vec2 uWeight;
            out vec4 fragColor;

            // The backdrop's share of a pixel: its colour and the weight (1 - matte).
            vec4 weighted(vec2 uv) {
                float a = texture(uMatte, uv).r;
                return vec4(texture(uSrc, uv).rgb * (1.0 - a), 1.0 - a);
            }

            void main() {
                // Horizontal pass over the weighted picture, vertical pass over that result:
                // two separable Gaussian passes, so the subject never bleeds into its backdrop.
                vec4 acc;
                if (uWeight.x > 0.5) {
                    acc = weighted(vUV) * 0.2270270270;
                    acc += (weighted(vUV + uStep) + weighted(vUV - uStep)) * 0.1945945946;
                    vec2 s2 = uStep * 2.0;
                    acc += (weighted(vUV + s2) + weighted(vUV - s2)) * 0.1216216216;
                    vec2 s3 = uStep * 3.0;
                    acc += (weighted(vUV + s3) + weighted(vUV - s3)) * 0.0540540541;
                    vec2 s4 = uStep * 4.0;
                    acc += (weighted(vUV + s4) + weighted(vUV - s4)) * 0.0162162162;
                } else {
                    acc = texture(uSrc, vUV) * 0.2270270270;
                    acc += (texture(uSrc, vUV + uStep) + texture(uSrc, vUV - uStep)) * 0.1945945946;
                    vec2 s2 = uStep * 2.0;
                    acc += (texture(uSrc, vUV + s2) + texture(uSrc, vUV - s2)) * 0.1216216216;
                    vec2 s3 = uStep * 3.0;
                    acc += (texture(uSrc, vUV + s3) + texture(uSrc, vUV - s3)) * 0.0540540541;
                    vec2 s4 = uStep * 4.0;
                    acc += (texture(uSrc, vUV + s4) + texture(uSrc, vUV - s4)) * 0.0162162162;
                }
                fragColor = acc;
            }
        """.trimIndent()

        private val CLEAN_FRAGMENT = """
            #version 300 es
            precision highp float;
            in vec2 vUV;
            uniform sampler2D uTexture;
            uniform sampler2D uMatte;
            uniform sampler2D uBgBlur;
            uniform sampler2D uBackground;
            uniform vec4 uBgWindow;
            uniform vec2 uBgPan;
            uniform int uMode;
            uniform vec4 uCutoutColor;
            out vec4 fragColor;

            void main() {
                vec4 src = texture(uTexture, vUV);
                float a = texture(uMatte, vUV).r;
                // The local backdrop: the blurred background colour divided by its blurred weight.
                vec4 bgw = texture(uBgBlur, vUV);
                vec3 localBg = bgw.a > 1e-4 ? bgw.rgb / bgw.a : src.rgb;
                // Decontamination: the backdrop's share of an edge pixel is removed.
                vec3 fg = a >= 0.05 ? clamp((src.rgb - localBg * (1.0 - a)) / a, 0.0, 1.0) : src.rgb;
                vec3 color;
                float alpha;
                if (uMode == 1) {
                    color = fg;
                    alpha = a * src.a;
                } else if (uMode == 2) {
                    color = mix(uCutoutColor.rgb, fg, a);
                    alpha = src.a;
                } else if (uMode == 3) {
                    color = mix(localBg, fg, a);
                    alpha = src.a;
                } else {
                    vec2 buv = uBgWindow.xy + vUV * uBgWindow.zw + uBgPan * uBgWindow.zw;
                    float inside = (buv.x >= 0.0 && buv.x <= 1.0 && buv.y >= 0.0 && buv.y <= 1.0) ? 1.0 : 0.0;
                    color = mix(texture(uBackground, buv).rgb * inside, fg, a);
                    alpha = src.a * max(inside, a);
                }
                fragColor = vec4(color, alpha);
            }
        """.trimIndent()
    }
}
