package app.clipforge.media.export

import android.graphics.Color
import android.graphics.Typeface
import android.text.Layout
import android.text.SpannableString
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import androidx.annotation.OptIn
import androidx.media3.common.OverlaySettings
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.StaticOverlaySettings
import androidx.media3.effect.TextOverlay
import app.clipforge.core.model.project.TextStyle

/**
 * Burns one text/subtitle clip into the exported video. The overlay exists for the whole
 * export but is fully transparent outside [startUs, endUs). Boxed text never reaches this
 * class: ExportBackendRouter sends it to the GL backend.
 *
 * Phase 3.1 parity fix: the text wraps by CANVAS PIXEL WIDTH through StaticLayout with the
 * same paint metrics the burn-in [app.clipforge.media.rendering.TextRenderer] uses — the
 * old fixed MAX_LINE_CHARS = 28 wrapped differently than the preview (wide glyphs wrapped
 * too late, narrow ones too early).
 */
@OptIn(UnstableApi::class)
internal class TimedTextOverlay(
    text: String,
    private val startUs: Long,
    private val endUs: Long,
    private val style: TextStyle,
    private val sizePx: Int,
    private val subtitle: Boolean,
    /** Output-canvas pixel width the text must fit into (the TextRenderer wrap rule). */
    private val maxWidthPx: Int,
) : TextOverlay() {

    private fun active(t: Long) = t in startUs until endUs

    /** The pixel-wrapped text (computed ONCE — StaticLayout per frame would thrash the GC). */
    private val wrapped: String =
        wrapByPixelWidth(text, sizePx, maxWidthPx, style.fontFamily, style.bold)

    override fun getText(presentationTimeUs: Long): SpannableString {
        // A blank (not empty) string while inactive: an empty text has width 0.
        val shown = if (active(presentationTimeUs)) wrapped else " "
        val s = SpannableString(shown)
        val flags = Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        s.setSpan(ForegroundColorSpan(parse(style.colorHex, Color.WHITE)), 0, s.length, flags)
        // dip=false: sizePx is already a canvas-pixel size; the 1-arg constructor scales by
        // display density and made exported text render 2-3x too large on high-density devices.
        s.setSpan(AbsoluteSizeSpan(sizePx, false), 0, s.length, flags)
        if (style.bold) s.setSpan(StyleSpan(Typeface.BOLD), 0, s.length, flags)
        family(style.fontFamily)?.let { s.setSpan(TypefaceSpan(it), 0, s.length, flags) }
        return s
    }

    override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings =
        StaticOverlaySettings.Builder()
            .setAlphaScale(if (active(presentationTimeUs)) 1f else 0f)
            .setBackgroundFrameAnchor(0f, if (subtitle) -0.8f else 0f)
            .build()

    private fun parse(hex: String, fallback: Int): Int =
        runCatching { Color.parseColor(hex) }.getOrDefault(fallback)

    private fun family(id: String?): String? = when (id) {
        "serif" -> "serif"
        "monospace" -> "monospace"
        "cursive" -> "cursive"
        "sans" -> "sans-serif"
        else -> null
    }

    companion object {
        /**
         * Pixel-width wrap through StaticLayout — the SAME rule the burn-in TextRenderer
         * applies (its canvas-width StaticLayout), instead of a fixed character count.
         * The paint carries the style's TYPEFACE (bold / serif / monospace / cursive): a
         * mismatched typeface wraps at different pixel widths than what renders.
         */
        fun wrapByPixelWidth(
            text: String,
            sizePx: Int,
            maxWidthPx: Int,
            fontFamily: String? = null,
            bold: Boolean = false,
        ): String {
            if (text.isEmpty() || maxWidthPx <= 0) return text
            val base = when (fontFamily) {
                "serif" -> Typeface.SERIF
                "monospace" -> Typeface.MONOSPACE
                "cursive" -> runCatching { Typeface.create("cursive", Typeface.NORMAL) }.getOrDefault(Typeface.DEFAULT)
                "sans" -> Typeface.SANS_SERIF
                else -> Typeface.DEFAULT
            }
            val paint = TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                textSize = sizePx.toFloat()
                typeface = if (bold) Typeface.create(base, Typeface.BOLD) else base
            }
            val layout = StaticLayout.Builder
                .obtain(text, 0, text.length, paint, maxWidthPx)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setLineSpacing(0f, 1f)
                .build()
            val sb = StringBuilder()
            for (i in 0 until layout.lineCount) {
                val start = layout.getLineStart(i)
                val end = layout.getLineEnd(i)
                if (i > 0) sb.append('\n')
                sb.append(text, start, end)
            }
            return sb.toString().trimEnd('\n')
        }
    }
}
