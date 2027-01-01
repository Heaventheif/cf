package app.clipforge.feature.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** Draws [tileCount] tiles of width [tileW] that intersect [from]..[to] (clip-local px). */
private inline fun DrawScope.forVisibleTiles(
    tileW: Float,
    tileCount: Int,
    from: Float,
    to: Float,
    block: (index: Int, left: Float) -> Unit,
) {
    if (tileW <= 0f || tileCount <= 0) return
    val first = floor(from / tileW).toInt().coerceAtLeast(0)
    val last = ceil(to / tileW).toInt().coerceAtMost(tileCount - 1)
    for (i in first..last) block(i, i * tileW)
}

private fun DrawScope.drawTile(img: ImageBitmap, left: Float, tileW: Float, alphaValue: Float) {
    // Crop to the tile's aspect so frames of a different shape never stretch.
    val tileAspect = tileW / size.height
    val imgAspect = img.width.toFloat() / img.height
    val srcW: Int
    val srcH: Int
    if (imgAspect > tileAspect) { srcH = img.height; srcW = (img.height * tileAspect).roundToInt() }
    else { srcW = img.width; srcH = (img.width / tileAspect).roundToInt() }
    drawImage(
        image = img,
        srcOffset = IntOffset((img.width - srcW) / 2, (img.height - srcH) / 2),
        srcSize = IntSize(srcW.coerceAtLeast(1), srcH.coerceAtLeast(1)),
        dstOffset = IntOffset(left.roundToInt(), 0),
        dstSize = IntSize(ceil(tileW).toInt() + 1, size.height.roundToInt()),
        alpha = alphaValue,
    )
}

/**
 * Only tiles near the visible region are decoded; frames arrive progressively and are cached
 * (memory + disk) by the provider.
 */
@Composable
internal fun VideoFilmstrip(
    visuals: TimelineVisuals,
    clipUi: ClipUi,
    uri: String,
    clipWidthPx: Float,
    clipHeightPx: Float,
    localStart: Float,
    localEnd: Float,
    modifier: Modifier = Modifier,
    /** True while the timeline is actively scrolling — see the fling guard in the decode effect. */
    scrollBusy: Boolean = false,
) {
    // P4.16: BOUNDED tile cache — remember(uri) with no eviction accumulated every decoded
    // ImageBitmap for the whole scrolling session (hundreds of full bitmaps in heap, bypassing
    // ThumbnailProvider's 32 MiB LruCache). Eviction keeps the tiles nearest the VISIBLE
    // window; dispose clears everything.
    val frames = remember(uri) { mutableStateMapOf<Long, ImageBitmap>() }
    DisposableEffect(uri) {
        onDispose { frames.clear() }
    }
    var aspect by remember(uri) { mutableFloatStateOf(16f / 9f) }
    val tileW = (clipHeightPx * aspect).coerceAtLeast(24f)
    val tileCount = ceil(clipWidthPx / tileW).toInt().coerceAtLeast(1)
    val windowUs = clipUi.sourceDurationUs.coerceAtLeast(1L)

    fun timeOfTile(i: Int): Long {
        val frac = ((i + 0.5f) * tileW / clipWidthPx).coerceIn(0f, 1f)
        val raw = clipUi.sourceInUs + (frac * windowUs).toLong()
        // Quantize so zoom changes reuse cached frames instead of re-decoding.
        return (raw / FRAME_QUANT_US) * FRAME_QUANT_US
    }

    val firstTile = floor(localStart / tileW).toInt().coerceAtLeast(0)
    val lastTile = ceil(localEnd / tileW).toInt().coerceAtMost(tileCount - 1)
    LaunchedEffect(uri, firstTile, lastTile, clipUi.sourceInUs, windowUs, tileCount, scrollBusy) {
        if (lastTile < firstTile) return@LaunchedEffect
        // FLING GUARD: during a fast timeline fling, tile windows churn faster than a
        // MediaMetadataRetriever seek can serve them — every chunk crossing would spawn a
        // wasted decode for tiles that leave the screen in ~16 ms. Waiting out one short
        // quiet window means slow scrolls (which outlive the delay) still fill in
        // progressively, while fling chunks cancel the pending effect before it decodes.
        if (scrollBusy) {
            kotlinx.coroutines.delay(STRIP_SCROLL_QUIET_MS)
        }
        val wanted = (firstTile..lastTile).map { timeOfTile(it) }.distinct()
            .filter { !frames.containsKey(it) }
        if (wanted.isEmpty()) return@LaunchedEffect
        visuals.videoFrames(uri, wanted) { t, bmp ->
            if (bmp.height > 0) aspect = bmp.width.toFloat() / bmp.height
            frames[t] = bmp.asImageBitmap()
        }
        // Evict entries OUTSIDE [firstTile..lastTile]'s window (times before the first tile
        // or after the last), then the farthest-from-window ones while over the cap.
        if (frames.size > MAX_STRIP_FRAMES) {
            val lo = timeOfTile(firstTile)
            val hi = timeOfTile(lastTile)
            val keys = frames.keys.sorted()
            // 1) everything outside the visible window goes first (oldest-distance ordering).
            keys.filter { it < lo || it > hi }.forEach { frames.remove(it) }
            // 2) still over the cap: drop the entries FARTHEST from the window center.
            val center = (lo + hi) / 2
            while (frames.size > MAX_STRIP_FRAMES) {
                val farthest = frames.keys.maxByOrNull { abs(it - center) } ?: break
                frames.remove(farthest)
            }
        }
    }

    Canvas(modifier.clipToBounds()) {
        // Frame keys sorted ONCE per draw pass; the nearest-frame search walks the sorted
        // list with a cursor instead of re-scanning every entry per tile (O(frames) per tile →
        // O(frames + tiles) per strip — one pass).
        val sortedTimes = frames.keys.sorted()
        var cursor = 0
        forVisibleTiles(tileW, tileCount, localStart, localEnd) { i, left ->
            val t = timeOfTile(i)
            val exact = frames[t]
            val img = exact ?: run {
                // Advance the cursor to the first key ≥ t; the nearest is it or the one before.
                while (cursor < sortedTimes.size && sortedTimes[cursor] < t) cursor++
                val next = sortedTimes.getOrNull(cursor)
                val prev = sortedTimes.getOrNull(cursor - 1)
                val imgNext = next?.let(frames::get)
                val imgPrev = prev?.let(frames::get)
                when {
                    imgNext != null && imgPrev != null ->
                        if (abs(t - prev) <= abs(next - t)) imgPrev else imgNext
                    imgNext != null -> imgNext
                    imgPrev != null -> imgPrev
                    else -> null
                }
            }
            if (img != null) drawTile(img, left, tileW, 0.9f)
        }
    }
}

/** Still image / logo clips: the picture tiled across the clip (like a filmstrip of one frame). */
@Composable
internal fun ImageStrip(
    visuals: TimelineVisuals,
    uri: String,
    clipWidthPx: Float,
    clipHeightPx: Float,
    localStart: Float,
    localEnd: Float,
    modifier: Modifier = Modifier,
) {
    var bitmap by remember(uri) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(uri) { bitmap = visuals.imageThumbnail(uri)?.asImageBitmap() }
    val img = bitmap ?: return Box(modifier)
    val tileW = (clipHeightPx * img.width / img.height).coerceAtLeast(24f)
    val tileCount = ceil(clipWidthPx / tileW).toInt().coerceAtLeast(1)
    Canvas(modifier.clipToBounds()) {
        forVisibleTiles(tileW, tileCount, localStart, localEnd) { _, left ->
            drawTile(img, left, tileW, 0.9f)
        }
    }
}

private const val FRAME_QUANT_US = 250_000L

/** P4.16: the per-strip bound on cached decoded tiles (visible window + margin). */
private const val MAX_STRIP_FRAMES = 64

/** Fling guard: decode only tiles that survive this much scroll quiet. */
private const val STRIP_SCROLL_QUIET_MS = 50L
