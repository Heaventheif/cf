package app.clipforge.media.rendering.gl

import android.content.Context
import android.opengl.GLES30
import android.view.Surface
import app.clipforge.core.model.project.EditorProject
import app.clipforge.media.rendering.RenderScene
import app.clipforge.core.model.timeline.TimelineRenderPlan
import app.clipforge.core.model.rendering.TransientOverride
import app.clipforge.core.model.rendering.CanvasFit

/**
 * CompositionOrchestrator: THE single call path from the timeline to pixels. Threading: all GL
 * work runs on the render thread that the caller (GlPreviewController /
 * CompositionExportService) provides.
 */
class CompositionOrchestrator(
    private val context: Context,
    width: Int,
    height: Int,
    /**
     * Export mode for background removal: every frame waits for its own subject matte. The
     * preview leaves it off and reuses the last matte between (throttled) inferences.
     */
    private val cutoutBlocking: Boolean = false,
    /**
     * Preview: invoked on the cutout worker when a matte finished and waits to be shown (the
     * preview controller renders once more to upload it — a paused video shows its cutout
     * without a touch). Null in export.
     */
    private val onCutoutMatteReady: (() -> Unit)? = null,
) {
    /** Render size; changed live by the preview quality governor via [resize]. */
    @Volatile private var width: Int = width
    @Volatile private var height: Int = height

    /** Live resolution change (GL thread). FboPool is keyed by size, so old FBOs are simply evicted. */
    fun resize(newWidth: Int, newHeight: Int) {
        if (newWidth == width && newHeight == height) return
        width = newWidth; height = newHeight
        fboPool.evictAll()
    }

    /** The OES source of a clip (null when no decoder is attached). */
    fun videoSource(clipId: String): VideoTextureSource? = videoSources[clipId]

    /** Frees ONE clip's OES texture + frame-notify thread when its decoder is closed (GL thread). */
    fun releaseVideoSource(clipId: String) {
        videoSources.remove(clipId)?.release()
    }

    /** Decoder handoff: the same OES surface now serves [to] (GL thread). */
    fun renameVideoSource(from: String, to: String) {
        val src = videoSources.remove(from) ?: return
        videoSources.remove(to)?.release()
        videoSources[to] = src
    }

    /** Per video clipId: its OES texture source (decoder surface target). */
    private val videoSources = HashMap<String, VideoTextureSource>()

    private val renderer = CompositionRenderer().also {
        // Imported 3D LUTs live in <files>/luts/<id>.cube in every engine that owns a context.
        // The id comes from the project (an imported archive can say anything), so only a plain id
        // is turned into a path, and the file must sit in the LUT folder itself.
        val lutsDir = java.io.File(context.filesDir, "luts")
        it.lutLoader = { id ->
            if (!app.clipforge.core.model.command.SetClipLutCommand.isStoredLutId(id)) null
            else {
                val file = java.io.File(lutsDir, "$id.cube")
                val canonicalLuts = lutsDir.canonicalFile
                if (file.canonicalFile.parentFile == canonicalLuts && file.isFile) file.inputStream() else null
            }
        }
        it.cutoutBlocking = cutoutBlocking
        // The cutout stage is created on first use by the renderer (GL thread): zero cost
        // without a background-removed layer.
        it.cutoutStageFactory = {
            CutoutMaskStage(CutoutSegmenter.create(context), CutoutReadinessHolder.readiness, onCutoutMatteReady)
        }
    }
    private val oesRenderer = OesCompositionRenderer()
    private val fboPool = FboPool()
    private val textureProvider = SceneTextureProvider(context)
    private val colorSampler = SourceColorSampler(fboPool, oesRenderer)
    private var frameRendered = false

    /**
     * Creates (once) the OES source for [clipId] and returns the decoder target Surface the caller
     * must render into. Idempotent per clip. GL thread only.
     */
    fun attachVideoSource(clipId: String): Surface? {
        if (!frameRendered) ensureGl()
        return videoSources.getOrPut(clipId) { VideoTextureSource() }
            .setup()
    }

    /**
     * Latches the newest decoder frame for a video clip, WAITING for its arrival first (review
     * A4). GL thread only.
     */
    fun updateVideoFrame(clipId: String, waitForArrival: Boolean = false, seenBefore: Long = -1L) {
        videoSources[clipId]?.let { src ->
            when {
                waitForArrival && seenBefore >= 0 -> src.awaitArrivalAfter(seenBefore, 100L)
                waitForArrival -> src.awaitNewFrame()
                else -> src.updateFrame()
            }
        }
    }

    /**
     * Renders the frame at [timelineUs] of [project] into [targetFbo] (0 = the window surface
     * bound by the caller). GL thread only.
     */
    fun renderFrame(
        project: EditorProject,
        renderPlan: TimelineRenderPlan,
        timelineUs: Long,
        targetFbo: Int = 0,
        override: app.clipforge.core.model.rendering.TransientOverride? = null,
    ): Int {
        ensureGl()
        // P2.11: failed-source ids are per-ROUND state — a fresh render round starts clean so a
        // source that recovered (file reappeared, transient decode failure) does not stay pinned
        // as a "failed" badge forever.
        textureProvider.failedSourceIds.clear()
        renderer.resetCutoutFailure()
        // P2.9: the CANVAS background color reaches every clear/gap frame (was always black).
        val background = RenderScene.parseBackgroundHex(project.canvas.backgroundHex)
        val scene = RenderScene.buildAt(project, timelineUs, override)
        if (scene.isEmpty()) {
            // Gap or empty timeline: the CANVAS background (defaults to black). The eyedropper
            // must not keep sampling a layer of the previous frame.
            clearTarget(targetFbo, background)
            colorSampler.remember(emptyList())
            return 0
        }
        val layersWithTex = scene.mapNotNull { layer ->
            val tex = when (layer.kind) {
                app.clipforge.media.rendering.CompositionEngine.Layer.Kind.VIDEO ->
                    videoSources[layer.clipId]?.let {
                        // texW/texH = the CONVERTED 2D texture size (the OES frame is rasterized into a canvas-sized
                        // scratch, see OesCompositionRenderer.convertTo2D) — the effect kernels' texel step must match
                        // The texture actually sampled.
                        CompositionRenderer.LayerTexture(
                            it.texture, oes = true, texMatrix = it.transformMatrix,
                            texW = width, texH = height,
                        )
                    }
                // Preview skips an image layer while it decodes elsewhere and asks for one more
                // frame when it is ready; export decodes inline and never misses a layer (DEBT-2).
                else -> textureProvider.obtainBlocking(
                    project, layer, width, height, override,
                    waitForDecode = cutoutBlocking,
                    onReady = { onCutoutMatteReady?.invoke() },
                )
            }
            if (tex == null) null else layer to tex
        }
        // BUG-11: undistorted picture inside an aligned export size (full viewport when the
        // target already has the canvas aspect — the preview and ordinary exports).
        renderer.compositionViewport =
            CanvasFit.viewport(project.canvas.width, project.canvas.height, width, height)
        renderer.frameTimeUs = timelineUs
        renderer.backgroundTextures = backgroundTexturesFor(project, layersWithTex)
        colorSampler.remember(layersWithTex)
        renderer.renderComposited(
            layers = layersWithTex,
            oes = oesRenderer,
            targetFbo = targetFbo,
            width = width,
            height = height,
            pool = fboPool,
            background = background,
        )
        return layersWithTex.size
    }

    /**
     * Image sources that failed to decode during the LAST renderFrame (names for the user — never
     * a silent black layer).
     */
    val failedImageSourceIds: List<String>
        get() = textureProvider.failedSourceIds.toList()

    /**
     * True when a background-removal inference of the LAST renderFrame produced no matte
     * (export only — every frame waits for its own). The export must fail by name: the frame
     * would otherwise carry its full background and still be reported as a successful cutout.
     */
    val cutoutInferenceFailed: Boolean
        get() = renderer.cutoutInferenceFailed

    /** The background image texture of every cutout layer that replaces its backdrop with an image. */
    private fun backgroundTexturesFor(
        project: EditorProject,
        layers: List<Pair<RenderScene.Layer, CompositionRenderer.LayerTexture>>,
    ): Map<String, CompositionRenderer.LayerTexture> = layers.mapNotNull { (layer, _) ->
        val br = layer.backgroundRemoval ?: return@mapNotNull null
        val sourceId = br.backgroundSourceId ?: return@mapNotNull null
        if (br.replacement != app.clipforge.core.model.rendering.BackgroundRemoval.REPLACE_IMAGE) return@mapNotNull null
        textureProvider.imageBySource(project, sourceId, width, height)?.let { layer.clipId to it }
    }.toMap()

    /**
     * Median source colour (ARGB) under the canvas point ([canvasX] right, [canvasY] down, 0..1)
     * of the clip's SOURCE picture (before any effect), for the chroma key eyedropper. Null when
     * the point misses the clip or no frame was rendered yet. GL thread only.
     */
    fun sampleKeyColor(clipId: String, canvasX: Float, canvasY: Float, radiusPx: Int): Int? =
        colorSampler.sampleBox(clipId, canvasX, canvasY, radiusPx, width, height)

    /** Median source colour (ARGB) of the clip's frame border: the automatic screen estimate. GL thread only. */
    fun sampleScreenColor(clipId: String): Int? = colorSampler.sampleBorder(clipId)

    /** Frees every GL object (context loss / teardown). Idempotent. */
    fun releaseGl() {
        releaseVideoSources()
        releaseRenderers()
    }

    /**
     * The video sources: the decoders' OUTPUT Surfaces and their GL textures. A Surface may die
     * only after the codec that renders into it is gone (`PreviewVideoDecoder.release` says so),
     * so the preview detach path calls this AFTER its codecs stopped — never before.
     */
    fun releaseVideoSources() {
        videoSources.values.forEach { it.release() }
        videoSources.clear()
    }

    /** Every GL object no decoder renders into; safe to call while decoders are still alive. */
    fun releaseRenderers() {
        renderer.release()
        oesRenderer.release()
        colorSampler.release()
        fboPool.evictAll()
        textureProvider.release()
        frameRendered = false
    }

    private fun ensureGl() {
        if (!frameRendered) {
            renderer.ensureInitialized()
            oesRenderer.ensureInitialized()
            frameRendered = true
        }
    }

    private fun clearTarget(targetFbo: Int, background: FloatArray? = null) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, targetFbo)
        GLES30.glViewport(0, 0, width, height)
        val bg = background ?: floatArrayOf(0f, 0f, 0f, 1f)
        GLES30.glClearColor(bg[0], bg[1], bg[2], bg[3])
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }
}
