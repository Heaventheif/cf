package app.clipforge.media.rendering.gl

import android.opengl.GLES30
import app.clipforge.core.model.rendering.ChromaKey
import app.clipforge.core.model.rendering.ChromaKeyer
import app.clipforge.core.model.rendering.KeyerView
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Chroma key pre-pass (keyer v2). Runs BEFORE the composition shader of a keyed layer and
 * hands it a "clean" texture: the source colour decontaminated and despilled, with the matte in
 * its alpha. The composition shader then applies mask, wipe, corner, blend and the EFFECT CHAIN
 * on that clean picture — no effect can bring the keyed colour back, because it never sees it.
 * GL thread only; every formula mirrors the Kotlin ChromaKeyer (the CPU reference).
 *
 * Matte path (R8 framebuffers at the source resolution, capped at [MASK_MAX_SIDE]):
 *  1. KEY: the chroma pre-smoothed over a small cross, then the key distance -> clip ramp;
 *  2. CHOKE: a true erode / dilate (extremes over two rings of samples) when choke != 0;
 *  3. FEATHER: a separable Gaussian when the feather is on;
 *  4. CLEAN: matte + colour -> the texture the layer is drawn from.
 *
 * View modes (preview only, never exported): the result, the matte (white = kept), the
 * original picture (the pass is skipped) and the result over a checkerboard.
 */
internal class ChromaKeyPass {

    private class Target {
        var id = 0
        var texture = 0
        var width = 0
        var height = 0
        var r8 = false
    }

    private var keyProgram: GlProgram? = null
    private var chokeProgram: GlProgram? = null
    private var blurProgram: GlProgram? = null
    private var cleanProgram: GlProgram? = null
    private val raw = Target()
    private val choked = Target()
    private val blurredH = Target()
    private val blurredV = Target()
    private val clean = Target()

    /**
     * The texture the layer must be drawn from: the clean matte-colour texture for [settings],
     * or [sourceTex] itself in the ORIGINAL view. The returned texture has [srcW] x [srcH]
     * texels like the source and stays valid until the next call.
     */
    fun process(sourceTex: Int, srcW: Int, srcH: Int, settings: ChromaKey.Settings, view: String): Int {
        if (view == KeyerView.ORIGINAL) return sourceTex
        val scale = min(1.0, MASK_MAX_SIDE.toDouble() / max(1, max(srcW, srcH)))
        val mw = max(1, (srcW * scale).toInt())
        val mh = max(1, (srcH * scale).toInt())
        ensure(raw, mw, mh, r8 = true)
        ensure(clean, srcW, srcH, r8 = false)
        val key = ChromaKeyer.keyOf(settings)

        // 1. Key distance -> matte.
        draw(keyProgram(KEY_FRAGMENT), raw, sourceTex) { p ->
            p.setVec2("uTexel", 1f / srcW, 1f / srcH)
            p.setFloat("uChromaRadius", CHROMA_RADIUS_TEXELS)
            p.setVec2("uKeyDir", key.dirX.toFloat(), key.dirY.toFloat())
            p.setFloat("uKeyChroma", max(key.chroma, 1e-4).toFloat())
            p.setFloat("uKeyY", key.y.toFloat())
            p.setFloat("uKeySpan", key.span.toFloat())
            p.setFloat("uAmountMin", (ChromaKeyer.AMOUNT_MIN * key.chroma).toFloat())
            p.setFloat("uShadowBoost", (settings.shadow * ChromaKeyer.SHADOW_BOOST).toFloat())
            p.setFloat("uStrength", settings.strength.toFloat())
            p.setFloat("uClipBlack", settings.clipBlack.toFloat())
            p.setFloat("uClipWhite", settings.clipWhite.toFloat())
            p.setInt("uDominant", key.dominant)
        }
        var mask = raw.texture

        // 2. Choke: erode (positive) or dilate (negative) over a disc of samples.
        val radius = (settings.choke * CHOKE_PIXELS).toFloat()
        if (abs(radius) >= 0.5f) {
            ensure(choked, mw, mh, r8 = true)
            draw(chokeProgram(CHOKE_FRAGMENT), choked, mask) { p ->
                p.setVec2("uMaskTexel", 1f / mw, 1f / mh)
                p.setFloat("uRadius", radius)
            }
            mask = choked.texture
        }

        // 3. Feather: separable Gaussian, horizontal then vertical.
        val sigma = (settings.edgeFeather * FEATHER_PIXELS).toFloat()
        if (sigma >= 0.5f) {
            ensure(blurredH, mw, mh, r8 = true)
            ensure(blurredV, mw, mh, r8 = true)
            val step = sigma / 2f
            draw(blurProgram(BLUR_FRAGMENT), blurredH, mask) { p -> p.setVec2("uStep", step / mw, 0f) }
            draw(blurProgram(BLUR_FRAGMENT), blurredV, blurredH.texture) { p -> p.setVec2("uStep", 0f, step / mh) }
            mask = blurredV.texture
        }

        // 4. Clean colour + matte (or the matte / checkerboard view).
        val finalMask = mask
        draw(cleanProgram(CLEAN_FRAGMENT), clean, sourceTex) { p ->
            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, finalMask)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            p.setInt("uMask", 1)
            p.setVec3("uKeyRgb", settings.keyR, settings.keyG, settings.keyB)
            p.setFloat("uKeyY", key.y.toFloat())
            p.setVec2("uKeyDir", key.dirX.toFloat(), key.dirY.toFloat())
            p.setFloat("uKeyChroma", max(key.chroma, 1e-4).toFloat())
            p.setInt("uDominant", key.dominant)
            p.setFloat("uDespill", settings.despill.toFloat())
            val cellPx = CHECKER_PX * max(1f, srcW / 640f)
            p.setVec2("uCheckerCell", cellPx / srcW, cellPx / srcH)
            p.setInt("uView", if (view == KeyerView.MASK) 1 else if (view == KeyerView.CHECKER) 2 else 0)
        }
        return clean.texture
    }

    /** Frees every GL object. Idempotent. */
    fun release() {
        listOf(raw, choked, blurredH, blurredV, clean).forEach { t ->
            if (t.id != 0) GLES30.glDeleteFramebuffers(1, intArrayOf(t.id), 0)
            if (t.texture != 0) GLES30.glDeleteTextures(1, intArrayOf(t.texture), 0)
            t.id = 0
            t.texture = 0
            t.width = 0
            t.height = 0
        }
        listOf(keyProgram, chokeProgram, blurProgram, cleanProgram).forEach { it?.release() }
        keyProgram = null
        chokeProgram = null
        blurProgram = null
        cleanProgram = null
    }

    private fun keyProgram(source: String): GlProgram =
        keyProgram ?: GlProgram(QUAD_VERTEX, source).also { it.compile(); keyProgram = it }

    private fun chokeProgram(source: String): GlProgram =
        chokeProgram ?: GlProgram(QUAD_VERTEX, source).also { it.compile(); chokeProgram = it }

    private fun blurProgram(source: String): GlProgram =
        blurProgram ?: GlProgram(QUAD_VERTEX, source).also { it.compile(); blurProgram = it }

    private fun cleanProgram(source: String): GlProgram =
        cleanProgram ?: GlProgram(QUAD_VERTEX, source).also { it.compile(); cleanProgram = it }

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

    /** Draws the fullscreen quad of [p] into [t], sampling [tex] on unit 0 as [sampler]. */
    private fun draw(p: GlProgram, t: Target, tex: Int, uniforms: (GlProgram) -> Unit) {
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, t.id)
        GLES30.glViewport(0, 0, t.width, t.height)
        p.use()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
        p.setInt(if (p === keyProgram || p === cleanProgram) "uTexture" else "uMask", 0)
        uniforms(p)
        p.drawQuad()
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    companion object {
        /** Longest side of the matte framebuffers (a 4K still keys at 2048, like in export). */
        const val MASK_MAX_SIDE = 2048

        /** Full choke / feather in pixels of the matte. */
        const val CHOKE_PIXELS = 8f
        const val FEATHER_PIXELS = 8f

        /** Radius of the chroma pre-smoothing cross, in source texels. */
        const val CHROMA_RADIUS_TEXELS = 1f

        /** Edge of a checkerboard square in pixels (scaled with the source width). */
        const val CHECKER_PX = 16f

        internal val QUAD_VERTEX = """
            #version 300 es
            layout(location = 0) in vec2 aPos;
            layout(location = 1) in vec2 aUV;
            out vec2 vUV;
            void main() {
                vUV = aUV;
                gl_Position = vec4(aPos, 0.0, 1.0);
            }
        """.trimIndent()

        internal val KEY_FRAGMENT = """
            #version 300 es
            precision highp float;
            in vec2 vUV;
            uniform sampler2D uTexture;
            uniform vec2 uTexel;
            uniform float uChromaRadius;
            uniform vec2 uKeyDir;
            uniform float uKeyChroma;
            uniform float uKeyY;
            uniform float uKeySpan;
            uniform float uAmountMin;
            uniform float uShadowBoost;
            uniform float uStrength;
            uniform float uClipBlack;
            uniform float uClipWhite;
            uniform int uDominant;
            out vec4 fragColor;

            const vec3 LUMA = vec3(0.2126, 0.7152, 0.0722);

            vec2 chromaOf(vec3 rgb) {
                float y = dot(rgb, LUMA);
                return vec2(rgb.b - y, rgb.r - y);
            }

            void main() {
                vec4 src = texture(uTexture, vUV);
                // Chroma pre-smoothing: the matte reads the chroma averaged over a small cross,
                // so noise in the screen no longer speckles the edge.
                vec2 cc = chromaOf(src.rgb);
                if (uChromaRadius > 0.0) {
                    vec2 r = uTexel * uChromaRadius;
                    cc = (cc
                        + chromaOf(texture(uTexture, vUV + vec2(r.x, 0.0)).rgb)
                        + chromaOf(texture(uTexture, vUV - vec2(r.x, 0.0)).rgb)
                        + chromaOf(texture(uTexture, vUV + vec2(0.0, r.y)).rgb)
                        + chromaOf(texture(uTexture, vUV - vec2(0.0, r.y)).rgb)) / 5.0;
                }
                float y = dot(src.rgb, LUMA);
                float d;
                if (uDominant < 0) {
                    d = abs(y - uKeyY) / uKeySpan + min(1.0, length(cc) * 2.0);
                } else {
                    float along = dot(cc, uKeyDir);
                    float across = sqrt(max(0.0, dot(cc, cc) - along * along));
                    float bright = clamp(y / max(uKeyY, 1e-4), 0.0, 1.0);
                    float boosted = along * (1.0 + uShadowBoost * (1.0 - bright));
                    float gap = max(0.0, uAmountMin - boosted);
                    d = sqrt(gap * gap + pow(across / uStrength, 2.0)) / uKeyChroma;
                }
                float a = smoothstep(uClipBlack, uClipWhite, d);
                if (uDominant >= 0) {
                    // The key's dominant channel must lead the pixel too.
                    float dom = uDominant == 0 ? src.r : (uDominant == 1 ? src.g : src.b);
                    float o1 = uDominant == 0 ? src.g : src.r;
                    float o2 = uDominant == 2 ? src.g : src.b;
                    float excess = dom - max(o1, o2);
                    a = max(a, 1.0 - smoothstep(-0.05, 0.0, excess));
                }
                fragColor = vec4(a, 0.0, 0.0, 1.0);
            }
        """.trimIndent()

        internal val CHOKE_FRAGMENT = """
            #version 300 es
            precision mediump float;
            in vec2 vUV;
            uniform sampler2D uMask;
            uniform vec2 uMaskTexel;
            uniform float uRadius;
            out vec4 fragColor;

            void main() {
                float r = abs(uRadius);
                float m = texture(uMask, vUV).r;
                // True erode (positive radius) / dilate (negative): the extremes over two
                // rings of samples around the pixel.
                if (r >= 0.5) {
                    for (int i = 0; i < 16; i++) {
                        float ang = float(i % 8) * 0.7853981634;
                        float ring = i < 8 ? 1.0 : 0.7;
                        vec2 o = vec2(cos(ang), sin(ang)) * r * ring * uMaskTexel;
                        float s = texture(uMask, vUV + o).r;
                        m = uRadius > 0.0 ? min(m, s) : max(m, s);
                    }
                }
                fragColor = vec4(m, 0.0, 0.0, 1.0);
            }
        """.trimIndent()

        internal val BLUR_FRAGMENT = """
            #version 300 es
            precision mediump float;
            in vec2 vUV;
            uniform sampler2D uMask;
            uniform vec2 uStep;
            out vec4 fragColor;

            void main() {
                float sum = texture(uMask, vUV).r * 0.2270270270;
                sum += (texture(uMask, vUV + uStep).r + texture(uMask, vUV - uStep).r) * 0.1945945946;
                vec2 s2 = uStep * 2.0;
                sum += (texture(uMask, vUV + s2).r + texture(uMask, vUV - s2).r) * 0.1216216216;
                vec2 s3 = uStep * 3.0;
                sum += (texture(uMask, vUV + s3).r + texture(uMask, vUV - s3).r) * 0.0540540541;
                vec2 s4 = uStep * 4.0;
                sum += (texture(uMask, vUV + s4).r + texture(uMask, vUV - s4).r) * 0.0162162162;
                fragColor = vec4(sum, 0.0, 0.0, 1.0);
            }
        """.trimIndent()

        internal val CLEAN_FRAGMENT = """
            #version 300 es
            precision highp float;
            in vec2 vUV;
            uniform sampler2D uTexture;
            uniform sampler2D uMask;
            uniform vec3 uKeyRgb;
            uniform float uKeyY;
            uniform vec2 uKeyDir;
            uniform float uKeyChroma;
            uniform int uDominant;
            uniform float uDespill;
            uniform vec2 uCheckerCell;
            uniform int uView;
            out vec4 fragColor;

            const vec3 LUMA = vec3(0.2126, 0.7152, 0.0722);

            float channel(vec3 c, int i) { return i == 0 ? c.r : (i == 1 ? c.g : c.b); }

            void main() {
                vec4 src = texture(uTexture, vUV);
                float a = texture(uMask, vUV).r;
                if (uView == 1) {
                    fragColor = vec4(vec3(a), 1.0);
                    return;
                }
                vec3 rgb = src.rgb;
                // Decontamination: the backdrop's share of an edge pixel is removed, with the
                // key dimmed to the pixel's own brightness as the backdrop estimate.
                if (a >= 0.05) {
                    float scale = clamp(dot(rgb, LUMA) / max(uKeyY, 1e-4), 0.0, 1.0);
                    rgb = clamp((rgb - uKeyRgb * scale * (1.0 - a)) / a, 0.0, 1.0);
                }
                // Despill, luminance preserving, in proportion to the key hue the pixel carries
                // and to its closeness to the matte edge.
                if (uDominant >= 0 && uDespill > 0.0) {
                    float y = dot(rgb, LUMA);
                    vec2 cc = vec2(rgb.b - y, rgb.r - y);
                    float along = dot(cc, uKeyDir);
                    float u = along / uKeyChroma;
                    float v = sqrt(max(0.0, dot(cc, cc) - along * along)) / uKeyChroma;
                    float onHue = (1.0 - smoothstep(0.0, 0.5, v)) * smoothstep(0.0, 0.1, u);
                    float weight = uDespill * onHue * (0.4 + 0.6 * (1.0 - a));
                    int o1 = uDominant == 0 ? 1 : 0;
                    int o2 = uDominant == 2 ? 1 : 2;
                    float dom = channel(rgb, uDominant);
                    float c1 = channel(rgb, o1);
                    float c2 = channel(rgb, o2);
                    float excess = dom - max(c1, c2);
                    if (excess > 0.0 && weight > 0.0) {
                        float cut = excess * weight;
                        float lost = channel(LUMA, uDominant) * cut;
                        float w1 = max(c1, channel(LUMA, o1));
                        float w2 = max(c2, channel(LUMA, o2));
                        float spread = lost / max(channel(LUMA, o1) * w1 + channel(LUMA, o2) * w2, 1e-6);
                        float nd = dom - cut;
                        float n1 = clamp(c1 + spread * w1, 0.0, 1.0);
                        float n2 = clamp(c2 + spread * w2, 0.0, 1.0);
                        if (uDominant == 0) rgb = vec3(nd, n1, n2);
                        else if (uDominant == 1) rgb = vec3(n1, nd, n2);
                        else rgb = vec3(n1, n2, nd);
                    }
                }
                if (uView == 2) {
                    vec2 cell = floor(vUV / uCheckerCell);
                    float odd = mod(cell.x + cell.y, 2.0);
                    vec3 board = mix(vec3(0.72), vec3(0.36), odd);
                    fragColor = vec4(mix(board, rgb, a), 1.0);
                    return;
                }
                fragColor = vec4(rgb, a * src.a);
            }
        """.trimIndent()
    }
}
