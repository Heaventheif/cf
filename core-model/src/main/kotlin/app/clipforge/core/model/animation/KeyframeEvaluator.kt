package app.clipforge.core.model.animation

import app.clipforge.core.model.project.Keyframe
import kotlin.math.PI
import kotlin.math.cos

/** Keyframe evaluation engine. */
object KeyframeEvaluator {

    /**
     * Phase 2.1 hot-path fix: [evaluate] runs 5× per layer per rendered frame (preview AND
     * export). It used to `filter { property }` + `sortedBy { timeUs }` on EVERY call — 10
     * temporary lists per layer per frame on the GL thread. The sorted per-property views are
     * now cached by list IDENTITY: keyframe lists are immutable and shared across frames (an
     * edit replaces the whole list), so the first frame pays the sort and later frames hit the
     * cache and binary-search in O(log K) with ZERO allocations.
     */
    private const val INDEX_CACHE_CAPACITY = 128
    private val indexLock = Any()
    private val indexCache = java.util.IdentityHashMap<List<Keyframe>, Array<List<Keyframe>?>>()
    private val indexOrder = ArrayDeque<List<Keyframe>>()

    /** The time-sorted keyframes of ONE property (cached view of [keyframes]). */
    private fun sortedFor(keyframes: List<Keyframe>, property: Keyframe.KeyframeProperty): List<Keyframe> {
        if (keyframes.isEmpty()) return emptyList()
        val ordinal = property.ordinal
        val cached: Array<List<Keyframe>?>?
        synchronized(indexLock) {
            cached = indexCache[keyframes]
            cached?.get(ordinal)?.let { return it }
        }
        val sorted = keyframes.asSequence()
            .filter { it.property == property }
            .sortedBy { it.timeUs }
            .toList()
        synchronized(indexLock) {
            var slot = indexCache[keyframes]
            if (slot == null) {
                slot = arrayOfNulls(Keyframe.KeyframeProperty.entries.size)
                indexCache[keyframes] = slot
                indexOrder.addLast(keyframes)
                while (indexOrder.size > INDEX_CACHE_CAPACITY) {
                    indexCache.remove(indexOrder.removeFirst())
                }
            }
            slot[ordinal] = sorted
        }
        return sorted
    }

    /**
     * Evaluates [keyframes] for a property at [timeUs]. Outside the range: clamps to the
     * first/last keyframe value. Empty list: returns [fallback].
     */
    fun evaluate(
        keyframes: List<Keyframe>,
        property: Keyframe.KeyframeProperty,
        timeUs: Long,
        fallback: Double,
    ): Double {
        val relevant = sortedFor(keyframes, property)
        if (relevant.isEmpty()) return fallback
        val first = relevant.first()
        if (timeUs <= first.timeUs) return first.value
        val last = relevant.last()
        if (timeUs >= last.timeUs) return last.value

        // Binary search: the index of the FIRST keyframe with timeUs > t (the segment's end).
        var lo = 0
        var hi = relevant.size - 1
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (relevant[mid].timeUs > timeUs) hi = mid else lo = mid + 1
        }
        val next = relevant[lo]
        val prev = relevant[lo - 1]
        val span = (next.timeUs - prev.timeUs).coerceAtLeast(1)
        val t = (timeUs - prev.timeUs).toDouble() / span   // 0..1

        return when (next.interpolation) {
            Keyframe.Interpolation.LINEAR -> lerp(prev.value, next.value, t)
            Keyframe.Interpolation.EASE_IN -> lerp(prev.value, next.value, easeIn(t))
            Keyframe.Interpolation.EASE_OUT -> lerp(prev.value, next.value, easeOut(t))
            Keyframe.Interpolation.EASE_IN_OUT -> lerp(prev.value, next.value, easeInOut(t))
        }
    }

    /**
     * Applies keyframed properties over a base transform at [timeUs], producing the effective
     * transform values (Position/Scale/Rotation/Opacity).
     */
    data class TransformSample(
        val positionX: Double,
        val positionY: Double,
        val scale: Double,
        val rotationDegrees: Double,
        val opacity: Double,
        /**
         * PiP shape: rounded-corner radius copied from the base transform (not keyframe-animated — a
         * SHAPE, not a motion property).
         */
        val cornerRadius: Double = 0.0,
    )

    fun sampleTransform(
        keyframes: List<Keyframe>,
        base: app.clipforge.core.model.project.Transform,
        timeUs: Long,
    ): TransformSample = TransformSample(
        positionX = evaluate(keyframes, Keyframe.KeyframeProperty.POSITION_X, timeUs, base.positionX.toDouble()),
        positionY = evaluate(keyframes, Keyframe.KeyframeProperty.POSITION_Y, timeUs, base.positionY.toDouble()),
        scale = evaluate(keyframes, Keyframe.KeyframeProperty.SCALE, timeUs, base.scale.toDouble()),
        rotationDegrees = evaluate(keyframes, Keyframe.KeyframeProperty.ROTATION, timeUs, base.rotationDegrees.toDouble()),
        opacity = evaluate(keyframes, Keyframe.KeyframeProperty.OPACITY, timeUs, base.opacity.toDouble()),
        cornerRadius = base.cornerRadius.toDouble(),
    )

    private fun lerp(a: Double, b: Double, t: Double): Double = a + (b - a) * t

    /** Quadratic ease-in: t². */
    private fun easeIn(t: Double): Double = t * t

    /** Quadratic ease-out: 1−(1−t)². */
    private fun easeOut(t: Double): Double = 1 - (1 - t) * (1 - t)

    /** Smooth ease-in-out: cosine S-curve (structure ready for Bezier later). */
    private fun easeInOut(t: Double): Double = (1 - cos(t * PI)) / 2

    // Kept for the future Bezier extension: cubic bezier evaluation.
    internal fun bezier(p0: Double, p1: Double, p2: Double, p3: Double, t: Double): Double {
        val u = 1 - t
        return u * u * u * p0 + 3 * u * u * t * p1 + 3 * u * t * t * p2 + t * t * t * p3
    }
}
