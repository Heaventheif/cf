package app.clipforge.feature.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sqrt

/** Waveform of an audio clip: real decoded-PCM peaks of the clip's SOURCE window. */
@Composable
internal fun AudioClipWaveform(
    visuals: TimelineVisuals,
    clipUi: ClipUi,
    uri: String,
    localStart: Float,
    localEnd: Float,
    modifier: Modifier = Modifier,
) {
    val windowUs = clipUi.sourceDurationUs.coerceAtLeast(1L)
    val buckets = ((windowUs / 1_000_000.0) * WAVEFORM_BUCKETS_PER_SECOND).toInt()
        .coerceIn(WAVEFORM_MIN_BUCKETS, WAVEFORM_MAX_BUCKETS)
    val fullDurationUs = clipUi.fullSourceDurationUs
    // FULL-SOURCE ENVELOPE (trim-invariant cache key): decoded once per (uri, full duration)
    // and sliced in memory below — trimming an audio clip re-slices in microseconds with ZERO
    // MediaExtractor/MediaCodec re-decode. Unknown full duration (detached-video edge) falls
    // back to the legacy windowed decode.
    val envelopeBuckets = if (fullDurationUs > 0) {
        ((fullDurationUs / 1_000_000.0) * WAVEFORM_BUCKETS_PER_SECOND).toInt()
            .coerceIn(WAVEFORM_MIN_BUCKETS, WAVEFORM_MAX_BUCKETS)
    } else 0
    var envelope by remember(clipUi.id, uri, envelopeBuckets) {
        mutableStateOf<FloatArray?>(null)
    }
    // Legacy windowed fallback (unknown full duration) — decoded per trim window.
    var windowed by remember(clipUi.id, uri, clipUi.sourceInUs, windowUs) {
        mutableStateOf<FloatArray?>(null)
    }
    LaunchedEffect(clipUi.id, uri, fullDurationUs, envelopeBuckets) {
        envelope = if (fullDurationUs > 0 && envelopeBuckets > 0) {
            visuals.audioSourcePeaks(uri, fullDurationUs, envelopeBuckets)
        } else {
            null
        }
    }
    LaunchedEffect(clipUi.id, uri, clipUi.sourceInUs, windowUs, fullDurationUs, envelopeBuckets) {
        // Only the unknown-duration fallback ever decodes a window (detached-video edge);
        // regular audio clips slice the shared full-file envelope instead.
        if (fullDurationUs <= 0L || envelopeBuckets <= 0) {
            windowed = visuals.audioPeaks(uri, clipUi.sourceInUs, windowUs, buckets)
        }
    }
    // Slice [sourceInUs .. sourceInUs+windowUs] out of the full envelope on every
    // recomposition — cheap, and trims update the waveform instantly.
    val p = envelope?.let { slicePeaks(it, fullDurationUs, clipUi.sourceInUs, windowUs, buckets) }
        ?: windowed
    val barColor = Color.White.copy(alpha = 0.78f)
    Canvas(modifier.clipToBounds().padding(vertical = 2.dp)) {
        val q = p ?: return@Canvas
        if (q.isEmpty()) {
            // Not decoded yet (or silent / unreadable): a thin centre line.
            drawLine(barColor.copy(alpha = 0.3f), Offset(0f, size.height / 2f),
                Offset(size.width, size.height / 2f), 1f)
            return@Canvas
        }
        val step = 3.dp.toPx()
        val barW = (step * 0.7f).coerceAtLeast(1f)
        val totalBars = max(1, (size.width / step).toInt())
        val firstBar = floor(localStart / step).toInt().coerceAtLeast(0)
        val lastBar = ceil(localEnd / step).toInt().coerceAtMost(totalBars - 1)
        val mid = size.height / 2f
        for (k in firstBar..lastBar) {
            val from = (k.toLong() * q.size / totalBars).toInt().coerceIn(0, q.size - 1)
            val to = ((k + 1).toLong() * q.size / totalBars).toInt().coerceIn(from + 1, q.size)
            var peak = 0f
            for (j in from until to) peak = max(peak, q[j])
            // sqrt: quiet passages stay visible instead of vanishing.
            val h = (sqrt(peak.coerceIn(0f, 1f)) * size.height * 0.92f).coerceAtLeast(1.5f)
            drawRect(
                color = barColor,
                topLeft = Offset(k * step, mid - h / 2f),
                size = androidx.compose.ui.geometry.Size(barW, h),
            )
        }
    }
}

/**
 * Pure in-memory slice of a FULL-source peak envelope down to the clip's window, one peak per
 * output bucket. Each output bucket takes the MAX of every full bucket it covers (so a short
 * window never under-reports a loud transient). Degenerate inputs return all-zeros, never throw.
 */
internal fun slicePeaks(
    full: FloatArray,
    fullDurationUs: Long,
    startUs: Long,
    windowUs: Long,
    buckets: Int,
): FloatArray {
    if (full.isEmpty() || fullDurationUs <= 0L || windowUs <= 0L || buckets <= 0) {
        return FloatArray(buckets.coerceAtLeast(0))
    }
    val out = FloatArray(buckets)
    val start = startUs.coerceIn(0L, fullDurationUs - 1)
    val window = (start + windowUs).coerceAtMost(fullDurationUs) - start
    if (window <= 0L) return out
    val perBucket = window.toDouble() / buckets
    for (k in 0 until buckets) {
        val fromUs = start + (k * perBucket).toLong()
        val toUs = start + ((k + 1) * perBucket).toLong()
        // Full-envelope index range covering [fromUs, toUs) — INCLUSIVE of the bucket
        // tail: the range ends at the full bucket CONTAINING the window's last
        // microsecond (toUs − 1), not the bucket STARTING at toUs. The old
        // `fromIdx until toIdx` dropped a partial tail bucket (a window ending at
        // 1.7 s never read envelope bucket 3) and under-reported loud transients;
        // its `coerceIn(fromIdx + 1, …)` hack then over-included the NEXT bucket for
        // interior buckets instead. An inclusive end needs no emptiness hack.
        val fromIdx = (fromUs * full.size / fullDurationUs).toInt().coerceIn(0, full.size - 1)
        val toIdxIncl = ((toUs - 1L).coerceAtLeast(fromUs) * full.size / fullDurationUs)
            .toInt().coerceIn(fromIdx, full.size - 1)
        var peak = 0f
        for (j in fromIdx..toIdxIncl) if (full[j] > peak) peak = full[j]
        out[k] = peak
    }
    return out
}

private const val WAVEFORM_BUCKETS_PER_SECOND = 20
private const val WAVEFORM_MIN_BUCKETS = 48
private const val WAVEFORM_MAX_BUCKETS = 1500
