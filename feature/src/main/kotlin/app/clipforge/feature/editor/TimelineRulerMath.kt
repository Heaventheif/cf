package app.clipforge.feature.editor

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.sp

/**
 * Ruler with m:ss labels whose spacing adapts to the zoom level, plus a playhead knob.
 *
 * The tick math is PURE — integer MICROSECOND stepping (no Float second
 * accumulation, so labels cannot drift on long/zoomed timelines) and an O(labels) iteration
 * count computed up front (the old `while (t <= duration)` could iterate ~150k times on a
 * zoomed-out long project, janking one draw pass). The stepping helpers are JVM-testable.
 */
internal object TimelineRulerMath {

    /** Tick steps (seconds) from 0.1 s to 600 s — same ladder as before, now integer-driven. */
    val STEP_SECONDS = doubleArrayOf(0.1, 0.2, 0.5, 1.0, 2.0, 5.0, 10.0, 30.0, 60.0, 120.0, 300.0, 600.0)

    /**
     * The first step whose pixel spacing reaches [minTickSpacingPx] (label legibility floor),
     * or the largest step when none fits (fully zoomed out). The step never exceeds the
     * timeline's own duration: a 9 s project must show second-level ticks at every zoom, not
     * jump straight to 30 s/60 s labels (the reported short-timeline ruler bug).
     */
    fun stepSecondsFor(pxPerSecondPx: Float, minTickSpacingPx: Float, durationUs: Long = Long.MAX_VALUE): Double {
        val durationSeconds = if (durationUs > 0L) durationUs / 1_000_000.0 else Long.MAX_VALUE.toDouble()
        for (s in STEP_SECONDS) {
            if (s > durationSeconds) break
            if (s * pxPerSecondPx >= minTickSpacingPx) return s
        }
        // No step both fits the duration and reaches the legibility floor (very low zoom on a
        // short timeline): use the largest step that still divides the duration, so the ruler
        // labels real positions instead of one lonely "0:00".
        return STEP_SECONDS.lastOrNull { it <= durationSeconds } ?: STEP_SECONDS.first()
    }

    /**
     * [stepSecondsFor] escalated until the tick count fits [tickMicros]'s 10k draw bound.
     * The width cap keeps the effective scale low enough that this never triggers from
     * TimelineView, but a caller bypassing the cap must never end up with an EMPTY ruler.
     */
    fun boundedStepSecondsFor(pxPerSecondPx: Float, minTickSpacingPx: Float, durationUs: Long): Double {
        var step = stepSecondsFor(pxPerSecondPx, minTickSpacingPx, durationUs)
        while (tickMicros(durationUs, step).isEmpty() && step < STEP_SECONDS.last()) {
            step = STEP_SECONDS.firstOrNull { it > step } ?: break
        }
        return step
    }

    /**
     * Tick positions (µs) covering [0, durationUs]: `floor(duration / step) + 1` entries at
     * EXACT multiples of the step — the count is known before iterating (bounded draw work), and
     * integer multiples never accumulate error.
     */
    fun tickMicros(durationUs: Long, stepSeconds: Double): LongArray {
        if (stepSeconds <= 0.0) return LongArray(0)
        val stepUs = (stepSeconds * 1_000_000.0).toLong().coerceAtLeast(1L)
        val count = (durationUs / stepUs + 1L).toInt()
        if (count <= 0 || count > 10_000) return LongArray(0)   // paranoia bound; caller falls back to the last step
        return LongArray(count) { i -> i.toLong() * stepUs }
    }

    /** "0:07" / "12:05" / "0.4s" — the same label grammar, from an integer µs tick. */
    fun labelFor(tickUs: Long, stepSeconds: Double): String {
        if (stepSeconds < 1.0) {
            val tenth = ((tickUs % 1_000_000L) / 100_000L)
            val whole = tickUs / 1_000_000L
            return "$whole.${tenth}s"
        }
        val total = tickUs / 1_000_000L
        // Latin digits in every locale: the timeline is always LTR.
        return String.format(java.util.Locale.ROOT, "%d:%02d", total / 60, total % 60)
    }
}

/** Ruler drawing: one pass over [TimelineRulerMath.tickMicros] ticks + the playhead line. */
internal fun androidx.compose.ui.graphics.drawscope.DrawScope.drawRuler(
    durationUs: Long,
    pxPerSecondPx: Float,
    measurer: TextMeasurer,
    labelColor: Color,
    playheadColor: Color,
    playheadPx: Float,
) {
    // The step is duration-aware and draw-bounded: short timelines keep second-level (or
    // finer) ticks at every zoom, and a scale beyond the width cap still yields ticks
    // instead of an empty ruler (BUG 2).
    val stepSeconds = TimelineRulerMath.boundedStepSecondsFor(pxPerSecondPx, minTickSpacingPx = 80f, durationUs)
    val ticks = TimelineRulerMath.tickMicros(durationUs, stepSeconds)
    val style = TextStyle(
        color = labelColor,
        // Compact ruler: a caption-size monospace that stays legible without towering over the lanes.
        fontSize = 9.sp,
        fontFamily = FontFamily.Monospace,
    )
    for (t in ticks) {
        val x = (t / 1_000_000f) * pxPerSecondPx
        drawLine(
            color = labelColor.copy(alpha = 0.4f),
            start = Offset(x, size.height * 0.7f),
            end = Offset(x, size.height),
            strokeWidth = 1f,
        )
        drawText(
            textMeasurer = measurer,
            text = TimelineRulerMath.labelFor(t, stepSeconds),
            topLeft = Offset(x + 3f, 0f),
            style = style,
        )
    }
    drawLine(color = playheadColor, start = Offset(playheadPx, 0f), end = Offset(playheadPx, size.height), strokeWidth = 2f)
}
