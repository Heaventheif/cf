package app.clipforge.media.rendering.gl

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.TextClip
import app.clipforge.media.rendering.CompositionEngine
import app.clipforge.media.rendering.RenderScene
import app.clipforge.media.rendering.TextRenderer
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.clipforge.core.model.rendering.ContentVersion
import app.clipforge.core.model.rendering.TransientOverride

/**
 * SceneTextureProvider (P4-4 / plan §4.2): feeds the GL composition with TEXTURES for every
 * non-video layer — text, subtitles (both are TextClips), images and overlay logos/watermarks.
 */
class SceneTextureProvider(
    private val context: Context,
    private val textureCache: GlTextureCache = GlTextureCache(),
    private val textRenderer: TextRenderer = TextRenderer(context),
) {

    /**
     * Source ids whose image FAILED to decode (surfaced by the caller as a visible error instead
     * of a silent black layer). Cleared at the start of each obtain round.
     */
    val failedSourceIds: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Image decodes running off the GL thread (DEBT-2): texture key -> the version being decoded. */
    private val decoding = ConcurrentHashMap<String, Long>()

    /** Decoded bitmaps waiting for their upload on the GL thread: texture key -> (version, bitmap). */
    private val staged = ConcurrentHashMap<String, Pair<Long, Bitmap>>()

    private val decodeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun recordImageFailure(sourceId: String) {
        failedSourceIds += sourceId
        android.util.Log.w("SceneTextures", "Image source $sourceId failed to decode")
    }

    /**
     * Resolves the texture for one scene layer. Returns null for video layers (OES path) or when
     * the source cannot be loaded (layer skipped rather than crashing the whole render — plan:
     * corrupt sources produce user-presentable messages, not crashes).
     */
    suspend fun obtain(
        project: EditorProject,
        layer: RenderScene.Layer,
        clip: app.clipforge.core.model.project.Clip?,
        canvasWidth: Int,
        canvasHeight: Int,
    ): CompositionRenderer.LayerTexture? = when (layer.kind) {
        CompositionEngine.Layer.Kind.VIDEO -> null   // OES path, not this provider
        CompositionEngine.Layer.Kind.IMAGE, CompositionEngine.Layer.Kind.OVERLAY -> {
            val sourceId = clip?.sourceRef ?: return null
            val image = project.mediaSources.images.firstOrNull { it.id == sourceId }
                ?: return null
            // Phase 2.1: 64-bit STRUCTURAL version (the old 32-bit hashCode collided → stale
            // textures); the uri moved INTO the version so a relinked id re-decodes.
            // M17: canvas dimensions take part in the version — a LOW→FULL quality upgrade decodes a
            // sharper bitmap, so the cached low-res texture must not stay valid.
            val version = ContentVersion.of(image.uri, image.width, image.height, image.mimeType, canvasWidth, canvasHeight)
            val key = "img:${image.id}"
            // Cache hit → skip the disk decode entirely. decodeImage() opens the content-resolver stream
            // three times and allocates a full bitmap — running it every frame on the render thread
            // stalled preview/export and defeated the texture cache.
            textureCache.peek(key, version)?.let {
                return CompositionRenderer.LayerTexture(it.textureId, oes = false, texW = it.width, texH = it.height)
            }
            val entry = withContext(Dispatchers.IO) {
                decodeImage(image.uri, canvasWidth, canvasHeight)
            }?.let { bitmap ->
                textureCache.obtain(key, bitmap, version)
            } ?: run {
                // Unreadable image — report it instead of a silent black layer (the caller surfaces the list
                // to the user).
                recordImageFailure(image.id)
                return null
            }
            CompositionRenderer.LayerTexture(entry.textureId, oes = false, texW = entry.width, texH = entry.height)
        }
        CompositionEngine.Layer.Kind.TEXT, CompositionEngine.Layer.Kind.SUBTITLE -> {
            val textClip = clip as? TextClip ?: return null
            // Parity: SUBTITLE layers bottom-anchor their text (preview + Transformer rule);
            // TEXT layers center it vertically. The renderer needs the flag to place the
            // glyphs inside the bitmap the same way every other backend does.
            val isSubtitle = layer.kind == CompositionEngine.Layer.Kind.SUBTITLE
            // The KEY is the clip id (stable across edits); the VERSION is the 64-bit structural
            // digest of the RENDER-RELEVANT fields (text + style) — the old whole-clip hashCode
            // both collided (32-bit) and bumped on irrelevant edits (timeline moves re-rendered
            // identical text bitmaps).
            // Typewriter: only the visible leading characters are drawn (the sample comes from the scene).
            val drawn = textClip.withVisibleText(layer.textVisibleFraction)
            val key = "text:${textClip.id}"
            val version = ContentVersion.of(drawn.text, drawn.style, isSubtitle, canvasWidth, canvasHeight)
            // Cache hit → skip the (expensive) bitmap render entirely, exactly like the image
            // path skips its disk decode. Without this peek, render() ran every frame on the GL
            // thread and the texture cache was defeated.
            textureCache.peek(key, version)?.let {
                return CompositionRenderer.LayerTexture(it.textureId, oes = false, texW = it.width, texH = it.height)
            }
            val bitmap = textRenderer.render(drawn, canvasWidth, canvasHeight, isSubtitle) ?: return null
            val entry = textureCache.obtain(key, bitmap, version) ?: return null
            CompositionRenderer.LayerTexture(entry.textureId, oes = false, texW = entry.width, texH = entry.height)
        }
    }

    /**
     * ONE streaming pass (ImageDecoder — minSdk 36, always available): bounds, sampled pixels
     * and EXIF orientation resolved with a SINGLE content-resolver open. The old path opened the
     * source THREE times (bounds, pixels, EXIF), rotated via a second full-size bitmap and LEAKED
     * the unrotated one. ImageDecoder applies the EXIF rotation in-decode; the power-of-two
     * sample rule (ImageDecode.sampleSize) is symmetric in its axes, so the decoded dimensions
     * match the old decode-then-rotate output exactly, whatever orientation the header reports.
     */
    private fun decodeImage(uri: String, canvasWidth: Int, canvasHeight: Int): Bitmap? = runCatching {
        val source = ImageDecoder.createSource(context.contentResolver, Uri.parse(uri))
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            // Sample down to roughly canvas resolution: never decode the full
            // 12MP photo into RAM when the canvas is 1080p (streaming rule).
            decoder.setTargetSampleSize(
                ImageDecode.sampleSize(
                    info.size.width, info.size.height, maxOf(canvasWidth, canvasHeight),
                ),
            )
            // GLUtils.texImage2D needs a CPU-readable bitmap — HARDWARE bitmaps (ImageDecoder's
            // possible default) throw when uploaded to a GL texture.
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    }.getOrNull()

    /**
     * Synchronous variant for the GL-thread orchestrator: decodes on the current thread instead of
     * A coroutine dispatcher. the clip lookup is a per-project index built once per call
     * (the old 4-way flatMap scan repeated per non-video layer per frame).
     */
    /**
     * The texture of one image SOURCE by id — the cutout's background image — through the same
     * cache as the layer textures. Null when the source is unknown or fails to decode.
     */
    fun imageBySource(project: EditorProject, sourceId: String, canvasWidth: Int, canvasHeight: Int): CompositionRenderer.LayerTexture? =
        runCatching {
            val image = project.mediaSources.images.firstOrNull { it.id == sourceId } ?: return@runCatching null
            val version = ContentVersion.of(image.uri, image.width, image.height, image.mimeType, canvasWidth, canvasHeight)
            val key = "img:${image.id}"
            textureCache.peek(key, version)?.let {
                return@runCatching CompositionRenderer.LayerTexture(it.textureId, oes = false, texW = it.width, texH = it.height)
            }
            val bitmap = decodeImage(image.uri, canvasWidth, canvasHeight)
                ?: run {
                    recordImageFailure(image.id)
                    return@runCatching null
                }
            val entry = textureCache.obtain(key, bitmap, version) ?: return@runCatching null
            CompositionRenderer.LayerTexture(entry.textureId, oes = false, texW = entry.width, texH = entry.height)
        }.getOrNull()

    /**
     * Resolves the texture for one scene layer on the GL thread.
     *
     * [waitForDecode] false (preview) never decodes an image here: a cache miss starts the decode
     * on an IO thread, the layer is skipped this frame, and [onReady] asks for one more frame
     * once the bitmap has landed — the next call only uploads it. True (export) decodes inline,
     * so an export never misses a layer (DEBT-2).
     */
    fun obtainBlocking(
        project: EditorProject,
        layer: RenderScene.Layer,
        canvasWidth: Int,
        canvasHeight: Int,
        override: app.clipforge.core.model.rendering.TransientOverride? = null,
        waitForDecode: Boolean = true,
        onReady: () -> Unit = {},
    ): CompositionRenderer.LayerTexture? = runCatching {
        // Live text-style drag + LIVE TYPING (TextPanel): the override's style/text REPLACE the
        // clip's persisted style/text for this frame only. The copy changes the clip's hashCode
        // → the text-texture cache version moves with it, so every change re-renders the bitmap
        // exactly once and releases the stale one through the cache's LRU.
        val clip = clipIndex(project)[layer.clipId]?.let { c ->
            val live = override?.takeIf { it.clipId == c.id && c is TextClip }
            if (live != null && c is TextClip) {
                var applied: TextClip = c
                live.text?.let { applied = applied.copy(text = it) }
                live.textStyle?.let { applied = applied.copy(style = it) }
                applied
            } else {
                c
            }
        }
        when (layer.kind) {
            CompositionEngine.Layer.Kind.VIDEO -> null   // OES path
            CompositionEngine.Layer.Kind.IMAGE, CompositionEngine.Layer.Kind.OVERLAY -> {
                val sourceId = clip?.sourceRef ?: return@runCatching null
                val image = project.mediaSources.images.firstOrNull { it.id == sourceId }
                    ?: return@runCatching null
                val version = ContentVersion.of(image.uri, image.width, image.height, image.mimeType, canvasWidth, canvasHeight)
                val key = "img:${image.id}"
                // Cache hit → skip the disk decode (see obtain()).
                textureCache.peek(key, version)?.let {
                    return@runCatching CompositionRenderer.LayerTexture(it.textureId, oes = false, texW = it.width, texH = it.height)
                }
                staged.remove(key)?.let { (stagedVersion, stagedBitmap) ->
                    if (stagedVersion == version) {
                        decoding.remove(key)
                        val entry = textureCache.obtain(key, stagedBitmap, version) ?: return@runCatching null
                        return@runCatching CompositionRenderer.LayerTexture(
                            entry.textureId, oes = false, texW = entry.width, texH = entry.height,
                        )
                    }
                    stagedBitmap.recycle()
                }
                if (!waitForDecode) {
                    if (decoding.putIfAbsent(key, version) == null) decodeElsewhere(image, key, version, canvasWidth, canvasHeight, onReady)
                    return@runCatching null
                }
                val bitmap = decodeImage(image.uri, canvasWidth, canvasHeight)
                    ?: run {
                        recordImageFailure(image.id)
                        return@runCatching null
                    }
                val entry = textureCache.obtain(key, bitmap, version)
                    ?: return@runCatching null
                CompositionRenderer.LayerTexture(entry.textureId, oes = false, texW = entry.width, texH = entry.height)
            }
            CompositionEngine.Layer.Kind.TEXT, CompositionEngine.Layer.Kind.SUBTITLE -> {
                var textClip = clip as? TextClip ?: return@runCatching null
                // Same anchor rule as obtain(): subtitles bottom-anchor, text centers.
                val isSubtitle = layer.kind == CompositionEngine.Layer.Kind.SUBTITLE
                textClip = textClip.withVisibleText(layer.textVisibleFraction)
                // Same rule as obtain(): id-stable key + 64-bit structural version, peek BEFORE render.
                val key = "text:${textClip.id}"
                val version = ContentVersion.of(textClip.text, textClip.style, isSubtitle, canvasWidth, canvasHeight)
                textureCache.peek(key, version)?.let {
                    return@runCatching CompositionRenderer.LayerTexture(it.textureId, oes = false, texW = it.width, texH = it.height)
                }
                val bitmap = textRenderer.render(textClip, canvasWidth, canvasHeight, isSubtitle)
                    ?: return@runCatching null
                val entry = textureCache.obtain(key, bitmap, version)
                    ?: return@runCatching null
                CompositionRenderer.LayerTexture(entry.textureId, oes = false, texW = entry.width, texH = entry.height)
            }
        }
    }.onFailure {
        // Never swallow silently: a missing text/image layer must leave a trace.
        android.util.Log.w("SceneTextures", "Layer ${layer.clipId} (${layer.kind}) failed to build a texture", it)
    }.getOrNull()

    /** The clip with only its visible leading characters (typewriter animation); unchanged otherwise. */
    private fun TextClip.withVisibleText(fraction: Double?): TextClip {
        if (fraction == null) return this
        val visible = app.clipforge.core.model.animation.TextAnimation.visibleText(text, fraction)
        return if (visible == text) this else copy(text = visible)
    }

    /** Decodes on an IO thread and stages the bitmap; the GL thread uploads it on its next call. */
    private fun decodeElsewhere(
        image: app.clipforge.core.model.project.ImageSource,
        key: String,
        version: Long,
        canvasWidth: Int,
        canvasHeight: Int,
        onReady: () -> Unit,
    ) {
        decodeScope.launch {
            val bitmap = decodeImage(image.uri, canvasWidth, canvasHeight)
            if (bitmap == null) recordImageFailure(image.id) else staged[key] = version to bitmap
            decoding.remove(key)
            onReady()
        }
    }

    fun release() {
        clipIndexFor = null
        clipIndexMap = null
        decodeScope.cancel()
        staged.values.forEach { it.second.recycle() }
        staged.clear()
        decoding.clear()
        textureCache.evictAll()
        textRenderer.clearCache()
        failedSourceIds.clear()
    }

    /**
     * clipId → clip over every track (video/overlay/text/subtitle). The map is built ONCE per
     * project INSTANCE and reused across frames (render thread only — this provider is owned 1:1
     * by its orchestrator); a new project (copy → new identity) rebuilds it. The old version
     * reallocated the whole HashMap on EVERY obtainBlocking call, i.e. per non-video layer per
     * frame.
     */
    private var clipIndexFor: EditorProject? = null
    private var clipIndexMap: Map<String, app.clipforge.core.model.project.Clip>? = null

    private fun clipIndex(project: EditorProject): Map<String, app.clipforge.core.model.project.Clip> {
        clipIndexMap?.takeIf { clipIndexFor === project }?.let { return it }
        val t = project.timeline
        val map = HashMap<String, app.clipforge.core.model.project.Clip>(32)
        t.videoTracks.forEach { it.clips.forEach { map[it.id] = it } }
        t.overlayTracks.forEach { it.clips.forEach { map[it.id] = it } }
        t.textTracks.forEach { it.clips.forEach { map[it.id] = it } }
        t.subtitleTracks.forEach { it.clips.forEach { map[it.id] = it } }
        clipIndexFor = project
        clipIndexMap = map
        return map
    }
}
