package app.clipforge.media.rendering.gl

import app.clipforge.media.rendering.gl.multipass.SeparableGaussian
import app.clipforge.media.rendering.gl.multipass.MultiPassEffects
import app.clipforge.core.model.project.EffectInstance
import app.clipforge.core.model.feature.EffectParameterSchema
import android.opengl.GLES30
import app.clipforge.media.effects.EffectShaders
import app.clipforge.core.model.rendering.BackgroundRemoval
import app.clipforge.core.model.rendering.CanvasFit
import app.clipforge.core.model.rendering.BlendModes
import app.clipforge.core.model.rendering.ChromaKey
import app.clipforge.core.model.rendering.KeyerView
import app.clipforge.core.model.rendering.Masks
import app.clipforge.media.rendering.RenderScene

/**
 * CompositionRenderer (P4 §4.1): the actual graphics executor. All GL calls run on the GL
 * thread.
 */
class CompositionRenderer {

    /** A texture to draw for one layer (id + is-it-external-OES). */
    data class LayerTexture(
        val id: Int,
        val oes: Boolean = false,
        /** SurfaceTexture transform for OES frames (null = identity). */
        val texMatrix: FloatArray? = null,
        /**
         * PIXEL dimensions of the texture bound to uTexture (the effect kernels'
         * uTexelStep must be one real texel). 0 = unknown (the renderer then falls back to the render
         * target size).
         */
        val texW: Int = 0,
        val texH: Int = 0,
        /** Matte texture of a background-removed layer (CutoutMaskStage, unit 2); 0 = none. */
        val cutoutMask: Int = 0,
    )

    private var program: GlProgram? = null
    private var initialized = false

    /**
     * Background-removal stage (created lazily by [cutoutStageFactory] on the first layer that
     * needs a matte, so projects without a cutout pay nothing). GL thread only.
     */
    internal var cutoutStage: CutoutMaskStage? = null

    /** Creates the cutout stage on first use; null = background removal is not available. */
    internal var cutoutStageFactory: (() -> CutoutMaskStage?)? = null

    /** True in export: every frame waits for its own matte instead of reusing the last one. */
    internal var cutoutBlocking: Boolean = false

    /** Chroma key pre-pass (keyer v2): the clean texture a keyed layer is drawn from. */
    private val keyPass = ChromaKeyPass()

    /** Opens a stored 3D LUT by id; the orchestrator points this at the app's LUT folder. */
    internal var lutLoader: (String) -> java.io.InputStream? = { null }
    private val luts by lazy { LutTextureStore(lutLoader) }
    private var lutsCreated = false

    private fun lutStore(): LutTextureStore {
        if (!lutsCreated) { lutsCreated = true }
        return luts
    }

    /** Background-removal pre-pass: the refined matte and the clean subject texture. */
    private val cutoutPass = CutoutRefinePass()

    /** Background image texture per clip id (the cutout's REPLACE_IMAGE backdrop), set per round. */
    internal var backgroundTextures: Map<String, LayerTexture> = emptyMap()

    /** True when a blocking (export) inference of the current render round produced no matte. */
    internal val cutoutInferenceFailed: Boolean
        get() = cutoutStage?.lastBlockingInferenceFailed == true

    /** New render round: a recovered model must not stay pinned as "failed". */
    internal fun resetCutoutFailure() {
        cutoutStage?.resetFrameFailure()
    }

    /**
     * The pixel dimensions of the current composition target (set by
     * [renderComposited]) — the vertex shader needs them to correct the rotation for the canvas
     * aspect ratio (rotating in normalized 0..1 space on a 16:9 canvas shears the layer).
     */
    internal var targetWidth = 1
    internal var targetHeight = 1

    /**
     * The texture of the accumulation FBO the NEXT layer will composite onto. Set by
     * [renderComposited] before each blend-mode layer; the layer shader samples it as uDst.
     */
    internal var currentDstTexture = 0

    /**
     * Effect-chain programs keyed by the generated body (compiled once per chain).
     *
     * Phase 2.1: BOUNDED with LRU eviction (access-ordered) — the old plain HashMap grew
     * unboundedly with every distinct effect-chain combination the user built, leaking GL
     * programs for the context's lifetime. Render-thread only (see class doc).
     */
    /** The multi-pass blur; its programs live as long as this renderer's GL context. */
    private val multiPassBlur = SeparableGaussian(FboPool())

    private val effectPrograms = object : LinkedHashMap<String, GlProgram>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, GlProgram>): Boolean {
            if (size > MAX_EFFECT_PROGRAMS) {
                eldest.value.release()
                return true
            }
            return false
        }
    }

    fun ensureInitialized() {
        if (initialized) return
        program = GlProgram(VERTEX_SHADER, FRAGMENT_SHADER).also { it.compile() }
        // Phase 2.1: PRE-WARM the common single-effect shader variants so the first use of a
        // one-effect clip no longer compiles+links mid-frame (the frame hitch the review
        // flagged). Multi-effect chains still compile lazily on first use.
        for (typeId in EffectShaders.PREWARM_TYPE_IDS) {
            val gen = EffectShaders.generate(
                listOf(
                    app.clipforge.core.model.project.EffectInstance(
                        id = "prewarm-$typeId", typeId = typeId,
                    ),
                ),
            )
            if (gen.body.isEmpty()) continue
            effectPrograms.getOrPut(gen.body) {
                GlProgram(
                    VERTEX_SHADER,
                    FRAGMENT_SHADER_WITH_EFFECTS
                        .replace("// EFFECT_DECLARATIONS", gen.declarations)
                        .replace("// EFFECT_BODY", gen.body),
                ).also { it.compile() }
            }
        }
        initialized = true
    }

    /** Base program + (optional) effect-variant program for a layer. */
    private fun programFor(layer: RenderScene.Layer): GlProgram {
        val chain = layer.effects.filter { EffectShaders.supports(it.typeId) }
        if (chain.isEmpty()) return program ?: error("not initialized")
        val gen = EffectShaders.generate(chain)
        if (gen.body.isEmpty()) return program ?: error("not initialized")
        return effectPrograms.getOrPut(gen.body) {
            GlProgram(
                VERTEX_SHADER,
                FRAGMENT_SHADER_WITH_EFFECTS
                    .replace("// EFFECT_DECLARATIONS", gen.declarations)
                    .replace("// EFFECT_BODY", gen.body),
            ).also { it.compile() }
        }
    }

    /** The layer rect moved / scaled by the transition's motion (slide, push, zoom, roll). */
    private fun transitionRect(base: RenderScene.Rect, tr: RenderScene.TransitionState?): RenderScene.Rect {
        if (tr == null) return base
        var rect = base
        if (tr.spatialOffsetX != 0.0) {
            val dx = tr.spatialOffsetX.toFloat() * rect.width
            rect = rect.copy(left = rect.left + dx, right = rect.right + dx)
        }
        if (tr.spatialOffsetY != 0.0) {
            val dy = tr.spatialOffsetY.toFloat() * rect.height
            rect = rect.copy(top = rect.top + dy, bottom = rect.bottom + dy)
        }
        if (tr.scale != 1.0 || tr.scaleX != 1.0) {
            val cx = (rect.left + rect.right) / 2f
            val cy = (rect.top + rect.bottom) / 2f
            val w = rect.width * tr.scale.toFloat() * tr.scaleX.toFloat() / 2f
            val h = rect.height * tr.scale.toFloat() / 2f
            rect = RenderScene.Rect(cx - w, cy - h, cx + w, cy + h)
        }
        return rect
    }

    /** Catalog transition coverage shape + tint uniforms (alpha-only transitions leave them off). */
    private fun applyTransitionShape(tr: RenderScene.TransitionState?, p: GlProgram) {
        p.setInt("uTransShape", tr?.shape?.ordinal ?: 0)
        p.setFloat("uTransProgress", (tr?.shapeProgress ?: 0.0).toFloat())
        p.setInt("uTransOutgoing", if (tr?.shapeOutgoing == true) 1 else 0)
        p.setInt("uTransReverse", if (tr?.shapeReverse == true) 1 else 0)
        p.setFloat("uTransCells", tr?.shapeCells ?: 0f)
        p.setFloat("uTransAngle", tr?.shapeAngleDeg ?: 0f)
        p.setFloat("uTransFeather", tr?.shapeFeather ?: 0.02f)
        p.setFloat("uTransShade", (tr?.shade ?: 0.0).coerceIn(0.0, 1.0).toFloat())
        val tintAmount = (tr?.tintAmount ?: 0.0).coerceIn(0.0, 1.0)
        val tint = tr?.tintColor
        if (tint != null && tintAmount > 0.0) {
            p.setVec4(
                "uTransTint",
                ((tint shr 16) and 0xFF).toFloat() / 255f,
                ((tint shr 8) and 0xFF).toFloat() / 255f,
                (tint and 0xFF).toFloat() / 255f,
                tintAmount.toFloat(),
            )
        } else {
            p.setVec4("uTransTint", 1f, 1f, 1f, 0f)
        }
    }

    /** Applies the effect-chain uniforms of [layer] on program [p]. */
    private fun applyEffectUniforms(layer: RenderScene.Layer, p: GlProgram, texW: Int, texH: Int) {
        val chain = layer.effects.filter { EffectShaders.supports(it.typeId) }
        // The program itself is still compiled once per chain (programFor, keyed by the generated
        // body); this path allocates near zero per frame.
        // Animated effect bodies read the clip-local clock (a missing uniform on a program
        // without one is a harmless GL no-op).
        p.setFloat("uClipTime", layer.localTimeUs / 1_000_000f)
        val uniforms = EffectShaders.uniformValues(chain)
        if (uniforms.isEmpty()) return
        for (u in uniforms) p.setFloat(u.name, u.value)
        // Texel step for kernels: one texel of the ACTUAL bound texture in UV space
        // — 1/textureWidth, 1/textureHeight.
        val w = if (texW > 0) texW else targetWidth
        val h = if (texH > 0) texH else targetHeight
        p.setVec2("uTexelStep", QuadMath.texelStep(w, h).x, QuadMath.texelStep(w, h).y)
    }

    /**
     * Renders [layers] (back-to-front as given by RenderScene.buildAt) into the currently bound
     * framebuffer. The caller binds the target FBO and viewport BEFORE calling; this draws one
     * textured quad per layer.
     */
    fun render(layers: List<Pair<RenderScene.Layer, LayerTexture>>) {
        ensureInitialized()
        if (program == null) return
        for ((layer, tex) in layers) {
            if (tex.id <= 0) continue   // OES frames are converted to 2D upstream
            val p = programFor(layer)
            p.use()
            applyEffectUniforms(layer, p, tex.texW, tex.texH)
            // The LUT effect samples a 3D texture on unit 3; without a loadable table the shader
            // reads uLutSize = 0 and leaves the colour untouched.
            val lut = layer.lutId?.takeIf { layer.effects.any { it.typeId == "effect.lut" } }?.let { lutStore().load(it) }
            if (lut != null) {
                GLES30.glActiveTexture(GLES30.GL_TEXTURE3)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, lut.texture)
                GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
                p.setInt("uLut", 3)
            }
            p.setFloat("uLutSize", lut?.size?.toFloat() ?: 0f)
            // Blend state is PER LAYER: readback blend modes (MULTIPLY/…) compute the full composite in
            // the shader (blendOver already folds dst in) and write it with blending OFF; enabling GL
            // blending here would double-apply the blend.
            if (layer.blend == BlendModes.BlendMode.NORMAL) {
                GLES30.glEnable(GLES30.GL_BLEND)
            } else {
                GLES30.glDisable(GLES30.GL_BLEND)
            }
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex.id)
            p.setInt("uTexture", 0)

            // Bind uDst to the CURRENT accumulation target's texture so blend modes that read the
            // destination sample real pixels.
            GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, currentDstTexture)
            p.setInt("uDst", 1)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)

            // Transition resolution (plan §4.3): visibility multiplies
            // opacity, spatial offset shifts the rect, zoom scales it.
            val tr = layer.transition
            val opacity = (layer.transform.opacity *
                (tr?.visibility ?: 1.0)).coerceIn(0.0, 1.0).toFloat()
            val rect = transitionRect(layer.rect, tr)

            // Destination rect (normalized canvas space; GL y-up).
            p.setVec4("uDest", rect.left, 1f - rect.bottom, rect.width, rect.height)
            // Source crop (normalized texture space, y-flipped for GL).
            p.setVec4(
                "uCrop",
                layer.cropLeft, 1f - layer.cropBottom,
                layer.cropRight - layer.cropLeft, layer.cropBottom - layer.cropTop,
            )
            p.setFloat("uOpacity", opacity)
            p.setFloat(
                "uRotation",
                layer.transform.rotationDegrees.toFloat() + (tr?.rotationDegrees ?: 0.0).toFloat(),
            )
            // Aspect correction: x and y of the normalized canvas are different pixel
            // lengths — pass the ratio so the rotation stays rigid in pixel space.
            p.setFloat("uAspect", targetWidth.toFloat() / targetHeight.toFloat())
            p.setInt("uBlend", blendIndex(layer.blend))

            // One texel of the source texture: the chroma edge feather and the backdrop blur step
            // in source texels (same dimensions the effect kernels use for uTexelStep).
            val texW = if (tex.texW > 0) tex.texW else targetWidth
            val texH = if (tex.texH > 0) tex.texH else targetHeight
            p.setVec2("uFrameTexel", 1f / texW, 1f / texH)

            // Chroma key uniforms (null = disabled path in the shader). The key color travels
            // pre-projected into the luma/chroma plane (ChromaKey.keyPlane) so the shader never
            // derives it per pixel; CPU and GPU read the same numbers.
            val ck = layer.chromaKey
            if (ck != null) {
                val (keyY, keyCb, keyCr) = ChromaKey.keyPlane(ck)
                p.setInt("uChromaEnabled", 1)
                p.setVec3("uChromaKey", ck.keyR, ck.keyG, ck.keyB)
                p.setVec3("uChromaKeyYCbCr", keyY.toFloat(), keyCb.toFloat(), keyCr.toFloat())
                p.setInt("uChromaAchromatic", if (ChromaKey.isAchromatic(ck)) 1 else 0)
                p.setInt("uChromaSpillChannel", ChromaKey.spillChannel(ck.keyR, ck.keyG, ck.keyB))
                p.setVec2("uChromaTolSoft", ck.tolerance.toFloat(), ck.softness.toFloat())
                p.setFloat("uChromaSpill", ck.spillSuppression.toFloat())
                p.setFloat("uChromaShift", ck.edgeShift.toFloat())
                p.setFloat("uChromaFeather", ck.edgeFeather.toFloat())
            } else {
                p.setInt("uChromaEnabled", 0)
                p.setVec3("uChromaKey", 0f, 1f, 0f)
                p.setVec3("uChromaKeyYCbCr", 0.587f, -0.587f, -0.587f)
                p.setInt("uChromaAchromatic", 0)
                p.setInt("uChromaSpillChannel", -1)
                p.setVec2("uChromaTolSoft", 0.35f, 0.15f)
                p.setFloat("uChromaSpill", 0f)
                p.setFloat("uChromaShift", 0f)
                p.setFloat("uChromaFeather", 0f)
            }

            // Background removal: the matte texture (unit 2) and the replacement settings.
            val br = layer.backgroundRemoval
            if (br != null) {
                GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex.cutoutMask)
                GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
                p.setInt("uCutoutMask", 2)
                // Shader modes: 1 transparent, 2 color backdrop, 3 blurred backdrop.
                p.setInt("uCutoutMode", BackgroundRemoval.replacementIndex(br) + 1)
                p.setInt("uCutoutInvert", if (br.invert) 1 else 0)
                val (low, high) = BackgroundRemoval.matteRange(br)
                p.setVec2("uCutoutRange", low.toFloat(), high.toFloat())
                p.setVec4(
                    "uCutoutColor",
                    ((br.replacementColor shr 16) and 0xFF).toFloat() / 255f,
                    ((br.replacementColor shr 8) and 0xFF).toFloat() / 255f,
                    (br.replacementColor and 0xFF).toFloat() / 255f,
                    1f,
                )
                p.setFloat("uCutoutBlur", br.backgroundBlur.toFloat())
            } else {
                p.setInt("uCutoutMode", 0)
            }

            val mask = layer.mask
            if (mask != null) {
                p.setInt("uMaskShape", if (mask.shape == Masks.Mask.Shape.RECTANGLE) 1 else 2)
                p.setVec4(
                    "uMaskRect",
                    mask.centerX - mask.halfWidth, 1f - (mask.centerY + mask.halfHeight),
                    2f * mask.halfWidth, 2f * mask.halfHeight,
                )
                p.setFloat("uMaskFeather", mask.feather.coerceIn(0.0, 0.5).toFloat())
                p.setInt("uMaskInvert", if (mask.invert) 1 else 0)
            } else {
                p.setInt("uMaskShape", 0)
                p.setVec4("uMaskRect", 0f, 0f, 1f, 1f)
                p.setFloat("uMaskFeather", 0f)
                p.setInt("uMaskInvert", 0)
            }

            // Wipe transition edge: -1 disables; otherwise the layer is visible only up to (incoming) /
            // beyond (outgoing) the edge x.
            p.setFloat("uWipeEdge", (tr?.wipeEdge ?: -1.0).toFloat())
            p.setInt("uWipeOutgoing", if (tr?.wipeOutgoing == true) 1 else 0)
            applyTransitionShape(tr, p)

            // PiP shape + rounded-corner radius in PIXEL-PROPORTIONAL units — the space
            // cornerAlpha() now measures its SDF in (x scaled by the canvas aspect, so 1 unit ==
            // canvasHeight pixels on BOTH axes). Single source: QuadMath.cornerRadiusPp picks
            // the shorter side AFTER the aspect scaling (min(w·aspect, h)) — the local copy
            // scaled the normalized shorter side conditionally and distorted corners for
            // pixel-wide-but-normalized-narrow layers.
            val aspect = targetWidth.toFloat() / targetHeight.toFloat()
            val rPp = QuadMath.cornerRadiusPp(
                layer.transform.cornerRadius.toFloat(),
                rect.width.toFloat(),
                rect.height.toFloat(),
                aspect,
            )
            p.setFloat("uCorner", rPp)
            // Layer size in normalized canvas units (the shader scales x by
            // uAspect itself, mirroring QuadMath.cornerSdf).
            p.setVec2("uCornerSize", rect.width, rect.height)

            // Premultiplied alpha compositing for NORMAL and the additive family; MULTIPLY/SCREEN/OVERLAY
            // need dst readback.
            GLES30.glBlendFuncSeparate(
                GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA,
                GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA,
            )
            p.drawQuad()
        }
        GLES30.glDisable(GLES30.GL_BLEND)
    }

    fun release() {
        program?.release()
        program = null
        effectPrograms.values.forEach { it.release() }
        effectPrograms.clear()
        multiPassBlur.releaseGl()
        if (lutsCreated) luts.releaseGl()
        cutoutStage?.release()
        cutoutStage = null
        keyPass.release()
        cutoutPass.release()
        backgroundTextures = emptyMap()
        initialized = false
    }

    /**
     * The matte texture of a background-removed [layer] for the frame in [srcTex] (a 2D texture
     * of [srcW] x [srcH] texels). 0 when the layer keeps its background. GL thread only.
     */
    private fun cutoutMaskFor(
        layer: RenderScene.Layer,
        srcTex: Int,
        srcW: Int,
        srcH: Int,
        timelineUs: Long,
    ): Int {
        val settings = layer.backgroundRemoval ?: return 0
        val stage = cutoutStage
            ?: cutoutStageFactory?.invoke()?.also { cutoutStage = it }
            ?: return 0
        // The matte belongs to a frame in time: a video layer is keyed by the timeline instant
        // drawn, a still image by a constant (its picture never changes).
        val frameUs = if (layer.kind == app.clipforge.media.rendering.CompositionEngine.Layer.Kind.VIDEO) timelineUs else 0L
        return stage.maskTextureFor(
            layer.clipId, srcTex, srcW, srcH, settings, blocking = cutoutBlocking, frameUs = frameUs,
        )
    }

    /** The layer the composition draws, with the texture it samples (a keyed layer: the clean one). */
    private class Drawable(
        val layer: RenderScene.Layer,
        val texture: Int,
        /** Pixel size of [texture]; the pre-passes may replace the source with a smaller one. */
        val texW: Int,
        val texH: Int,
        /** A pooled target [texture] lives in; released after the layer is drawn. */
        val blurTarget: FboPool.Fbo? = null,
    )

    /**
     * A keyer-v2 layer goes through the key pre-pass first: the composition draws its clean
     * texture and carries no chroma settings, so it neither keys nor despills a second time and
     * the effect chain works on the clean picture. Every other layer is drawn as it is.
     */
    private fun drawable(
        layer: RenderScene.Layer,
        srcTex: Int,
        srcW: Int,
        srcH: Int,
        cutoutMask: Int,
    ): Drawable {
        var current = layer
        var texture = srcTex
        var blurTarget: FboPool.Fbo? = null
        // Background removal: the model matte is refined and composited into a clean texture
        // (see CutoutRefinePass); the composition then draws it like any other picture.
        val br = layer.backgroundRemoval
        if (br != null && cutoutMask != 0) {
            val input = BackgroundRemoval.Matte.inputSizeFor(srcW, srcH, BackgroundRemoval.matteMaxSide(br.matteResolution))
            val background = backgroundTextures[layer.clipId]
            // A background image that cannot be loaded falls back to the color backdrop.
            val effective = if (br.replacement == BackgroundRemoval.REPLACE_IMAGE && background == null) {
                br.copy(replacement = BackgroundRemoval.REPLACE_COLOR)
            } else {
                br
            }
            texture = cutoutPass.process(texture, srcW, srcH, cutoutMask, input.contentW, input.contentH, effective, background)
            current = current.copy(backgroundRemoval = null)
        }
        val ck = current.chromaKey ?: return blurLayer(current, texture, srcW, srcH, blurTarget)
        if (ck.keyerVersion != ChromaKey.KEYER_V2) return blurLayer(current, texture, srcW, srcH, blurTarget)
        val clean = keyPass.process(texture, srcW, srcH, ck, layer.keyerView)
        // The matte and checkerboard views are diagnostics: the effect chain stays out of them.
        val diagnostic = layer.keyerView != KeyerView.RESULT && layer.keyerView != KeyerView.ORIGINAL
        current = current.copy(chromaKey = null, effects = if (diagnostic) emptyList() else current.effects)
        return blurLayer(current, clean, srcW, srcH, blurTarget)
    }

    /**
     * Multi-pass effects: the blur runs as a separable Gaussian into a pooled target BEFORE the
     * composition draws the layer (MultiPassEffects), and the effect leaves the layer's chain so
     * the single-pass body in the composition shader is not applied a second time.
     */
    private fun blurLayer(
        layer: RenderScene.Layer,
        texture: Int,
        texW: Int,
        texH: Int,
        previousTarget: FboPool.Fbo?,
    ): Drawable {
        val effect = MultiPassEffects.applied(layer.effects)
            ?: return Drawable(layer, texture, texW, texH, previousTarget)
        val radius = MultiPassEffects.radiusTexels(effectIntensity(effect), texW, texH)
        if (radius < MIN_BLUR_RADIUS) return Drawable(layer, texture, texW, texH, previousTarget)
        val target = multiPassBlur.blur(texture, texW, texH, radius)
        return Drawable(
            // Exactly the instance the pre-pass applied goes; a second blur on the layer stays.
            layer.copy(effects = layer.effects.filterNot { it === effect }),
            target.texture,
            target.width,
            target.height,
            target,
        )
    }

    private fun effectIntensity(effect: EffectInstance): Double =
        runCatching { EffectParameterSchema.intensityOf(effect) }.getOrDefault(0.0)

    /**
     * renderComposited / P2 unified: renders [layers] into [targetFbo]. All GL on the render
     * thread. The caller must NOT bind a framebuffer.
     */
    fun renderComposited(
        layers: List<Pair<RenderScene.Layer, LayerTexture>>,
        oes: OesCompositionRenderer,
        targetFbo: Int,
        width: Int,
        height: Int,
        pool: FboPool,
        background: FloatArray? = null,
    ) {
        ensureInitialized()
        if (program == null) return
        // BUG-11: the composition is drawn through a viewport with the CANVAS aspect when the
        // target's pixel aspect differs (the encoder's aligned size, e.g. 1920×1088 for a
        // 1920×1080 canvas); the remainder of the target keeps the background color.
        viewport = compositionViewport ?: CanvasFit.Viewport(0, 0, width, height)

        // Aspect for the rotation correction.
        targetWidth = width
        targetHeight = height

        // Phase 2.2 FAST PATH: a frame with exactly ONE NORMAL-blend layer renders straight
        // into the caller's target FBO — no acc/spare pool acquisitions, no clear+blit
        // ping-pong. Bit-identical result: with one layer over the background clear, the
        // accumulation buffer would only ever hold (bg clear, then the layer) before being
        // copied verbatim to the target.
        // Mattes of clips that stopped drawing (removed, background removal switched off) are freed.
        cutoutStage?.retainOnly(
            layers.filter { it.first.backgroundRemoval != null }.mapTo(HashSet()) { it.first.clipId },
        )

        val drawable = layers.filter { it.second.id > 0 }
        if (drawable.size == 1 && drawable[0].first.blend == BlendModes.BlendMode.NORMAL) {
            renderSingleLayerDirect(drawable[0], oes, targetFbo, width, height, pool, background)
            return
        }

        var acc = pool.acquire(width, height)      // accumulation (draw target)
        var spare = pool.acquire(width, height)     // ping-pong partner (uDst source / write target on readback)
        try {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, acc.id)
        applyCompositionViewport()
        // P2.9: the CANVAS background color (was hardcoded opaque black); null = black.
        val bg = background ?: floatArrayOf(0f, 0f, 0f, 1f)
        GLES30.glClearColor(bg[0], bg[1], bg[2], bg[3])
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)

        for ((layer, tex) in layers) {
            if (tex.id <= 0) continue
            val srcTex: Int
            // The conversion's ACTUAL dims flow into LayerTexture so the effect kernels step by real
            // texels of the texture being sampled.
            var convW = 0
            var convH = 0
            var convScratch: FboPool.Fbo? = null
            if (tex.oes) {
                // P2.9: PHYSICAL pixel aspect via MuxPlan.oesScratchSize — layer.rect is in
                // normalized canvas units (1.0 X = width px, 1.0 Y = height px), so the FBO's
                // pixel aspect is (rectW·width)/(rectH·height). The old normalized rectW/rectH
                // ratio overshot: a 16:9 video at a square-ish rect allocated a 1920×1920
                // scratch (4/9 of the pixels wasted; on 4K exports ~33 MB per layer).
                val (scratchW, scratchH) = app.clipforge.media.rendering.gl.MuxPlan.oesScratchSize(
                    layer.rect.width, layer.rect.height, width, height,
                )
                convW = scratchW
                convH = scratchH
                convScratch = pool.acquire(convW, convH)
                if (tex.texMatrix != null) oes.convertTo2D(tex.id, convScratch.id, convW, convH, tex.texMatrix)
                else oes.convertTo2D(tex.id, convScratch.id, convW, convH)
                srcTex = convScratch.texture
            } else {
                srcTex = tex.id
            }
            // The matte comes from the texture that will actually be sampled (the converted frame
            // for video), so a crop or a source-size change keeps the mask aligned.
            val cutoutMask = cutoutMaskFor(
                layer, srcTex,
                if (convScratch != null) convW else tex.texW,
                if (convScratch != null) convH else tex.texH,
                frameTimeUs,
            )
            // The key pre-pass binds its own FBOs like the cutout stage: run it before the target.
            val srcW = if (convScratch != null) convW else tex.texW
            val srcH = if (convScratch != null) convH else tex.texH
            val d = drawable(layer, srcTex, srcW, srcH, cutoutMask)
            val readback = layer.blend != BlendModes.BlendMode.NORMAL
            try {
            if (readback) {
                // Readback path. The write target must START from the current accumulation (copy acc into it
                // first) — the blend layer's quad covers only its rect; everywhere else the accumulation must
                // be preserved, not left as stale pool content.
                val writeTarget = spare
                blit(acc.id, writeTarget.id, width, height)
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, writeTarget.id)
                applyCompositionViewport()
                currentDstTexture = acc.texture
                GLES30.glDisable(GLES30.GL_BLEND)
                // The sampled texture is the CONVERTED frame (source-aspect
                // scratch), so its texel step uses the conversion dims.
                render(listOf(d.layer to LayerTexture(d.texture, oes = false, texW = d.texW, texH = d.texH, cutoutMask = cutoutMask)))
                val tmp = acc; acc = spare; spare = tmp
            } else {
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, acc.id)
                applyCompositionViewport()
                currentDstTexture = 0
                render(listOf(d.layer to LayerTexture(d.texture, oes = false, texW = d.texW, texH = d.texH, cutoutMask = cutoutMask)))
            }
            } finally {
                d.blurTarget?.let { it.owner.release(it) }
                // The converted frame was consumed by the draw above — give the scratch back BEFORE the next
                // layer's conversion (one scratch at a time; the pool keeps it warm at its size).
                if (convScratch != null) pool.release(convScratch)
            }
        }

        // Final accumulation → caller's target.
        blit(acc.id, targetFbo, width, height)
        } finally {
            // Release the pool entries on EVERY path — an exception mid-compositing
            // must not leak acc/spare out of the pool (a finite resource) until
            // evictAll.
            pool.release(acc)
            pool.release(spare)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        }
    }

    /**
     * The Phase 2.2 single-layer fast path: clear the target with the canvas background and
     * draw the one layer straight into it (see renderComposited).
     */
    private fun renderSingleLayerDirect(
        layerAndTex: Pair<RenderScene.Layer, LayerTexture>,
        oes: OesCompositionRenderer,
        targetFbo: Int,
        width: Int,
        height: Int,
        pool: FboPool,
        background: FloatArray?,
    ) {
        val (layer, tex) = layerAndTex
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, targetFbo)
        applyCompositionViewport()
        val bg = background ?: floatArrayOf(0f, 0f, 0f, 1f)
        GLES30.glClearColor(bg[0], bg[1], bg[2], bg[3])
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        var convScratch: FboPool.Fbo? = null
        var blurTarget: FboPool.Fbo? = null
        try {
            val srcTex: Int
            val convW: Int
            val convH: Int
            if (tex.oes) {
                val (scratchW, scratchH) = app.clipforge.media.rendering.gl.MuxPlan.oesScratchSize(
                    layer.rect.width, layer.rect.height, width, height,
                )
                convW = scratchW
                convH = scratchH
                convScratch = pool.acquire(convW, convH)
                if (tex.texMatrix != null) oes.convertTo2D(tex.id, convScratch.id, convW, convH, tex.texMatrix)
                else oes.convertTo2D(tex.id, convScratch.id, convW, convH)
                srcTex = convScratch.texture
            } else {
                srcTex = tex.id
                convW = 0
                convH = 0
            }
            val cutoutMask = cutoutMaskFor(
                layer, srcTex,
                if (convScratch != null) convW else tex.texW,
                if (convScratch != null) convH else tex.texH,
                frameTimeUs,
            )
            val srcW = if (convScratch != null) convW else tex.texW
            val srcH = if (convScratch != null) convH else tex.texH
            val d = drawable(layer, srcTex, srcW, srcH, cutoutMask)
            blurTarget = d.blurTarget
            currentDstTexture = 0
            // The OES conversion (and the cutout stage, and the key pass) bind their own FBO;
            // bind the target again before drawing.
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, targetFbo)
            applyCompositionViewport()
            // The pre-passes may have replaced the source with a smaller texture: the texel step
            // must follow THAT size, not the source's.
            render(
                listOf(
                    d.layer to LayerTexture(d.texture, oes = false, texW = d.texW, texH = d.texH, cutoutMask = cutoutMask),
                ),
            )
        } finally {
            blurTarget?.let { it.owner.release(it) }
            if (convScratch != null) pool.release(convScratch)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        }
    }

    /**
     * Where the composition is placed inside the render target (BUG-11 aspect fit): a viewport
     * with the CANVAS aspect, set by the orchestrator per frame; null = the whole target.
     */
    var compositionViewport: CanvasFit.Viewport? = null

    /**
     * The timeline instant of the round being rendered (set by the orchestrator next to
     * [compositionViewport]): the cutout stage keys every matte to it.
     */
    var frameTimeUs: Long = 0L

    /** The viewport of the current renderComposited call. */
    private var viewport = CanvasFit.Viewport(0, 0, 0, 0)

    /** Every composition draw goes through here so all passes share the same placement. */
    private fun applyCompositionViewport() {
        val vp = viewport
        GLES30.glViewport(vp.x, vp.y, vp.width, vp.height)
    }

    /** glBlitFramebuffer copy between two complete FBOs of the same size. */
    private fun blit(fromFbo: Int, toFbo: Int, width: Int, height: Int) {
        if (fromFbo == toFbo) return
        GLES30.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, fromFbo)
        GLES30.glBindFramebuffer(GLES30.GL_DRAW_FRAMEBUFFER, toFbo)
        GLES30.glBlitFramebuffer(
            0, 0, width, height, 0, 0, width, height,
            GLES30.GL_COLOR_BUFFER_BIT, GLES30.GL_NEAREST,
        )
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    private fun blendIndex(mode: BlendModes.BlendMode): Int = when (mode) {
        BlendModes.BlendMode.NORMAL -> 0
        BlendModes.BlendMode.MULTIPLY -> 1
        BlendModes.BlendMode.SCREEN -> 2
        BlendModes.BlendMode.OVERLAY -> 3
        BlendModes.BlendMode.ADD -> 4
        BlendModes.BlendMode.DARKEN -> 5
        BlendModes.BlendMode.LIGHTEN -> 6
    }

    companion object {
        /**
         * Phase 2.1: the effect-program LRU bound (single-effect chains + common stacks). Raised
         * from 24 when the catalog grew to ~50 effects: several clips with different chains must
         * not evict each other's programs every frame.
         */
        private const val MAX_EFFECT_PROGRAMS = 64

        /** Below this radius in texels the blur is indistinguishable from the source; its pre-pass is skipped. */
        private const val MIN_BLUR_RADIUS = 0.05f

        // The quad now spans uDest.zw (the layer's own size on the canvas) — see QuadMath for the pure
        // twin of this math (unit-tested).
        internal const val VERTEX_SHADER = """
            #version 300 es
            layout(location = 0) in vec2 aPos;
            layout(location = 1) in vec2 aUV;
            uniform vec4 uDest;         // x, y, w, h in normalized canvas space
            uniform float uRotation;     // degrees
            uniform highp float uAspect; // canvas width/height — rotation aspect fix
            out vec2 vUV;
            out vec2 vCanvas;            // position on the normalized canvas (0..1)
            void main() {
                // UV of the source texture inside the crop window.
                vUV = aUV;
                // Destination quad on the canvas, rotated around its center.
                // the quad is scaled by uDest.zw so every layer
                // renders at its OWN size (PiP, portrait-on-landscape, scaled
                // overlays), not full canvas size.
                // The rotation happens in PIXEL-equivalent
                // space, not normalized canvas space — on a 16:9 canvas the
                // normalized x and y are different pixel lengths, so rotating
                // there sheared/stretched the layer. Scale y by 1/uAspect
                // into pixel-proportional space, rotate, scale back; the
                // rotation stays rigid (uAspect = width/height).
                float rad = radians(uRotation);
                mat2 rot = mat2(cos(rad), -sin(rad), sin(rad), cos(rad));
                vec2 centered = vec2(aPos.x * 0.5 * uDest.z, aPos.y * 0.5 * uDest.w);
                vec2 square = vec2(centered.x, centered.y / uAspect);
                vec2 rotated = rot * square;
                vec2 backToCanvas = vec2(rotated.x, rotated.y * uAspect);
                vec2 center = vec2(uDest.x + uDest.z * 0.5, uDest.y + uDest.w * 0.5);
                vCanvas = backToCanvas + center;
                gl_Position = vec4(vCanvas * 2.0 - 1.0, 0.0, 1.0);
            }
        """

        /**
         * NOTE on OES: video surfaces decode into GL_TEXTURE_EXTERNAL_OES, which requires
         * samplerExternalOES and its own GLSL #extension — mixing it with sampler2D in one program is
         * invalid.
         */
        internal val FRAGMENT_SHADER: String = ShaderSources.compositionFragmentShader()

        /**
         * The SAME template, markers kept — the effect chain is spliced at compile time by
         * [programFor] (declarations before main, body after the spill-suppress step; `color`, `uv`,
         * `uCrop`, `uTexture`, `vCanvas` are in scope for the generated code).
         */
        internal val FRAGMENT_SHADER_WITH_EFFECTS: String = ShaderSources.compositionEffectsTemplate()

    }
}
