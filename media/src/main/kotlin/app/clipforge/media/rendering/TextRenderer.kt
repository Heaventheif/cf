package app.clipforge.media.rendering

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import app.clipforge.core.model.project.TextClip
import app.clipforge.core.model.project.TextStyle
import android.util.LruCache

/**
 * Pure font-id mapping shared by draw() and measureBounds() (the editor writes
 * "sans"/"cursive" but the renderer only matched "sans-serif" — measurement and drawing could
 * never agree).
 */
internal enum class TypefaceFamily { DEFAULT, SANS_SERIF, SERIF, MONOSPACE, CURSIVE }

/** Maps the editor's font family id to a platform family. */
internal fun resolveTypefaceFamily(fontFamily: String?): TypefaceFamily = when (fontFamily) {
    "sans", "sans-serif" -> TypefaceFamily.SANS_SERIF
    "cursive" -> TypefaceFamily.CURSIVE
    "serif" -> TypefaceFamily.SERIF
    "monospace" -> TypefaceFamily.MONOSPACE
    else -> TypefaceFamily.DEFAULT   // null / "default" / unknown ids
}

/**
 * TextRenderer: renders text clips to cached Bitmaps (one per clip+style).
 *
 * OPEN for test doubles only (SceneTextureProvider's cache-key tests substitute a counting
 * renderer to observe how often the bitmap is actually produced).
 */
open class TextRenderer(context: Context) : app.clipforge.media.api.TextMeasurement {

    // Text geometry is RESOLUTION-INDEPENDENT: every pixel size scales with the bitmap width
    // (canvasWidth / REF_WIDTH_PX), so the preview (any quality), the on-canvas selection frame
    // and the export (360p..4K) all show the text at the SAME proportion of the picture.
    private fun unit(width: Int): Float = width / REF_WIDTH_PX

    // Key: clipId|textHash|styleHash|canvasWidth. Byte-bounded.
    private val cache = object : LruCache<String, Bitmap>(DEFAULT_CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }

    /** Renders [clip] onto [canvasWidth] px wide bitmap; cached until invalidated. */
    open fun render(clip: TextClip, canvasWidth: Int, canvasHeight: Int, isSubtitle: Boolean = false): Bitmap? {
        if (clip.text.isBlank() || canvasWidth <= 0) return null
        // The bitmap HEIGHT depends on canvasHeight too (the min bitmap height follows the
        // canvas): one key per (clip, width, height) — a 720p-keyed bitmap must never be
        // served for a 1080p canvas of the same width. The anchor participates in the key:
        // centered vs bottom-anchored text are DIFFERENT bitmaps.
        val key = cacheKey(clip, canvasWidth, canvasHeight, isSubtitle)
        cache.get(key)?.let { return it }

        val bitmap = draw(clip, canvasWidth, canvasHeight, isSubtitle) ?: return null
        cache.put(key, bitmap)
        return bitmap
    }

    /**
     * The ONE StaticLayout builder for draw()'s fill AND stroke passes (and measureBounds' own
     * layout follows the same spacing/padding): line spacing and include-pad must be identical
     * in both passes, or multi-line STROKE text misaligns from its fill — the stroke layout
     * lacked the fill's spacing/padding and drifted a line or more on wrapped text.
     */
    private fun buildLayout(
        content: CharSequence,
        paint: TextPaint,
        width: Int,
        alignment: Layout.Alignment,
    ): StaticLayout = StaticLayout.Builder.obtain(content, 0, content.length, paint, width)
        .setAlignment(alignment)
        .setLineSpacing(2f * unit(width), 1f)
        .setIncludePad(true)
        .build()

    /**
     * The layout [draw] paints and [measureBounds] frames: the text laid out once, and shrunk
     * (through [paint]) just enough when it is taller than the canvas. Both callers must share
     * it, or the selection frame describes a text the picture never shows.
     */
    private fun fittedLayout(
        content: CharSequence,
        paint: TextPaint,
        width: Int,
        height: Int,
        alignment: Layout.Alignment,
    ): StaticLayout {
        var layout = buildLayout(content, paint, width, alignment)
        // Low #14: wrapped text taller than the canvas used to grow the bitmap past the canvas
        // height and then get vertically squashed into the canvas-aspect quad. Shrink the font
        // just enough to fit instead.
        if (height > 0 && layout.height + 16 > height) {
            val scale = ((height - 16).coerceAtLeast(1)).toFloat() / layout.height.toFloat()
            paint.textSize *= scale.coerceIn(0.2f, 1f)
            layout = buildLayout(content, paint, width, alignment)
        }
        return layout
    }

    /**
     * Vertical placement PARITY with the preview/Transformer paths: regular text is
     * vertically CENTERED on the canvas (PreviewTextOverlay aligns it Center; media3's
     * default anchor is the frame center); subtitles are BOTTOM-anchored (preview:
     * BottomCenter + padding; Transformer: backgroundFrameAnchor y = -0.8). The renderer
     * applies the same rule INSIDE the bitmap: the text block is offset within the
     * [height]-tall bitmap instead of always hugging y = 0 (the old top-edge placement
     * disagreed with every other backend).
     */
    private fun anchorOffsetY(isSubtitle: Boolean, height: Int, layoutHeight: Int): Float =
        if (isSubtitle) {
            (height - layoutHeight).coerceAtLeast(0).toFloat() * SUBTITLE_ANCHOR_FROM_BOTTOM
        } else {
            ((height - layoutHeight).coerceAtLeast(0).toFloat()) / 2f
        }

    private fun draw(clip: TextClip, width: Int, height: Int, isSubtitle: Boolean): Bitmap? {
        val style = clip.style
        val fontSizePx = style.fontSizeSp * BASE_PX_PER_SP * unit(width)
        val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = parseColor(style.colorHex, 0xFFFFFFFF.toInt())
            textSize = fontSizePx
            // RTL support: Android's StaticLayout handles Arabic shaping natively
            // when the text direction is detected; we hint with bidi flags.
            isSubpixelText = true
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }

        val typeface = resolveTypeface(style.fontFamily, style.bold)
        textPaint.typeface = typeface

        val alignment = when (style.alignment) {
            TextStyle.TextAlignment.START -> Layout.Alignment.ALIGN_NORMAL
            TextStyle.TextAlignment.CENTER -> Layout.Alignment.ALIGN_CENTER
            else -> Layout.Alignment.ALIGN_OPPOSITE
        }

        // FLOAT text sizing in BOTH passes (no AbsoluteSizeSpan): the Int-truncating span
        // could shift wrapped lines relative to the fill paint's own (float) metrics, so
        // the stroke layout and the measure layout disagreed with the drawn fill.
        val content = directionalText(clip.text, style.rtl)

        val layout = fittedLayout(content, textPaint, width, height, alignment)

        val bitmapHeight = height.coerceAtLeast(layout.height + 16)
        val bitmap = Bitmap.createBitmap(width, bitmapHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val offsetY = anchorOffsetY(isSubtitle, bitmapHeight, layout.height)

        // Optional background box behind the text block (moves with the text).
        style.backgroundColorHex?.let { bgHex ->
            val bgPaint = Paint().apply { color = parseColor(bgHex, 0x80000000.toInt()) }
            canvas.drawRect(0f, offsetY, width.toFloat(), offsetY + layout.height.toFloat() + 8f, bgPaint)
        }

        // Optional shadow.
        if (style.shadowRadiusPx > 0f) {
            textPaint.setShadowLayer(style.shadowRadiusPx * unit(width), 0f, 0f, 0xFF000000.toInt())
        } else {
            textPaint.clearShadowLayer()
        }

        canvas.save()
        canvas.translate(0f, offsetY)
        if (style.strokeColorHex != null && style.strokeWidthPx > 0f) {
            // Pass 1: stroke — SAME layout geometry as the fill pass (the shared builder
            // applies the fill's line spacing + include-pad, so multi-line strokes align).
            val strokePaint = TextPaint(textPaint).apply {
                color = parseColor(style.strokeColorHex, 0xFF000000.toInt())
                setStyle(Paint.Style.STROKE)
                strokeWidth = strokeWidthFor(style, width)
                // The stroke must not ALSO cast the fill's shadow (the stroke pass is
                // drawn first and underlies the fill: a shadowed stroke + shadowed fill
                // double-shadowed every glyph).
                clearShadowLayer()
            }
            val strokeLayout = buildLayout(content, strokePaint, width, alignment)
            strokeLayout.draw(canvas)
        }
        // Pass 2: fill.
        layout.draw(canvas)
        canvas.restore()
        return bitmap
    }

    private fun strokeWidthFor(style: app.clipforge.core.model.project.TextStyle, width: Int): Float =
        style.strokeWidthPx * 2f * unit(width)

    /**
     * TIGHT content bounds of [clip]'s text inside its layer bitmap, as FRACTIONS of the bitmap
     * (left, top, right, bottom in 0..1) — what the editor's selection frame must hug. Applies
     * the SAME vertical anchor as draw() (centered regular text / bottom-anchored subtitles),
     * so the frame hugs the glyphs at the position the bitmap actually draws them.
     */
    override fun measureBounds(clip: TextClip, width: Int, height: Int, isSubtitle: Boolean): FloatArray? {
        if (clip.text.isBlank() || width <= 0 || height <= 0) return null
        // Phase 2.1: 64-bit structural digest instead of two 32-bit hashCodes (collision = stale
        // selection frame).
        val key = "m|${clip.id}|${app.clipforge.core.model.rendering.ContentVersion.of(clip.text, clip.style)}|$width|$height|$isSubtitle"
        boundsCache.get(key)?.let { return it }
        val style = clip.style
        val u = unit(width)
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = style.fontSizeSp * BASE_PX_PER_SP * u
            isSubpixelText = true
            // measurement resolves the typeface through the
            // SAME function as draw() — they can never disagree again.
            typeface = resolveTypeface(style.fontFamily, style.bold)
        }
        val alignment = when (style.alignment) {
            TextStyle.TextAlignment.START -> Layout.Alignment.ALIGN_NORMAL
            TextStyle.TextAlignment.CENTER -> Layout.Alignment.ALIGN_CENTER
            else -> Layout.Alignment.ALIGN_OPPOSITE
        }
        val content = directionalText(clip.text, style.rtl)
        val layout = fittedLayout(content, paint, width, height, alignment)
        var left = Float.MAX_VALUE
        var right = 0f
        for (i in 0 until layout.lineCount) {
            left = minOf(left, layout.getLineLeft(i))
            right = maxOf(right, layout.getLineRight(i))
        }
        if (left == Float.MAX_VALUE || right <= left) return null
        val bitmapH = height.coerceAtLeast(layout.height + 16).toFloat()
        // The anchor the DRAW pass uses for the same (clip, width, height, anchor).
        val offsetY = anchorOffsetY(isSubtitle, bitmapH.toInt(), layout.height)
        // Margin for stroke / shadow so the frame never cuts the glow; the background box
        // (when set) spans the full width, exactly as draw() paints it.
        val margin = (style.strokeWidthPx * u * 2f) / 2f + style.shadowRadiusPx * u
        var l = left - margin
        var r = right + margin
        var t = offsetY - margin
        var b = offsetY + layout.height.toFloat() + margin
        if (style.backgroundColorHex != null) { l = 0f; r = width.toFloat(); t = offsetY; b = offsetY + layout.height + 8f }
        val out = floatArrayOf(
            (l / width).coerceIn(0f, 1f),
            (t / bitmapH).coerceIn(0f, 1f),
            (r / width).coerceIn(0f, 1f),
            (b / bitmapH).coerceIn(0f, 1f),
        )
        boundsCache.put(key, out)
        return out
    }

    private val boundsCache = LruCache<String, FloatArray>(64)

    /**
     * Forces an RTL paragraph when the style says RTL: a leading RIGHT-TO-LEFT MARK makes
     * StaticLayout's first-strong-character heuristic resolve the paragraph RTL (Arabic/RTL
     * alignment) even for mixed-content lines. The mark itself is zero-width — it never renders.
     */
    private fun directionalText(text: String, rtl: Boolean): String =
        if (rtl) "$RTL_MARK$text" else text

    /** Frees memory (onTrimMemory). */
    fun clearCache() = cache.evictAll()

    /** The ONE typeface resolution used by BOTH draw() and measureBounds(). */
    internal fun resolveTypeface(fontFamily: String?, bold: Boolean): Typeface {
        val base = when (resolveTypefaceFamily(fontFamily)) {
            TypefaceFamily.SANS_SERIF -> Typeface.SANS_SERIF
            TypefaceFamily.SERIF -> Typeface.SERIF
            TypefaceFamily.MONOSPACE -> Typeface.MONOSPACE
            TypefaceFamily.CURSIVE ->
                runCatching { Typeface.create("cursive", Typeface.NORMAL) }
                    .getOrDefault(Typeface.DEFAULT)
            TypefaceFamily.DEFAULT -> Typeface.DEFAULT
        }
        return if (bold) Typeface.create(base, Typeface.BOLD) else base
    }

    private fun cacheKey(clip: TextClip, width: Int, height: Int, isSubtitle: Boolean): String =
        "${clip.id}|${app.clipforge.core.model.rendering.ContentVersion.of(clip.text, clip.style)}|$width|$height|$isSubtitle"

    private fun parseColor(hex: String?, fallback: Int): Int =
        hex?.let { runCatching { android.graphics.Color.parseColor(it) }.getOrNull() } ?: fallback

    companion object {
        const val DEFAULT_CACHE_BYTES = 16 * 1024 * 1024   // 16 MiB
        const val REF_WIDTH_PX = 720f       // reference canvas width for all text pixel sizes
        const val BASE_PX_PER_SP = 4f       // px per sp at the reference width (= old 2x density * 2x supersample)

        /**
         * Subtitle anchor: the text block sits this fraction of the remaining vertical slack
         * above the bitmap's bottom edge (0.8 ≈ media3's backgroundFrameAnchor -0.8 in
         * TimedTextOverlay, and matches PreviewTextOverlay's BottomCenter + padding).
         */
        const val SUBTITLE_ANCHOR_FROM_BOTTOM = 0.8f
        private const val RTL_MARK = '‏'   // U+200F RIGHT-TO-LEFT MARK (zero-width)
    }
}
