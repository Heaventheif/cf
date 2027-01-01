package app.clipforge.media.preview.core

import app.clipforge.core.model.timeline.TimelineRenderPlan

/** One decodable video clip placed on the timeline (microseconds). */
data class ClipSpec(
    val id: String,
    val mediaKey: String,
    val trackIndex: Int,
    val startUs: Long,
    val endUs: Long,
    val sourceInUs: Long,
    val sourceOutUs: Long,
    val speed: Double = 1.0,
) {
    val durationUs: Long get() = endUs - startUs

    /** THE timeline→source mapping (identical to TimelineRenderPlan.Segment.sourceUsAt). */
    fun sourceUsAt(timelineUs: Long): Long =
        (sourceInUs + (timelineUs - startUs) * speed).toLong()
            .coerceIn(sourceInUs, (sourceOutUs - 1).coerceAtLeast(sourceInUs))

    /** Inverse mapping (clamped to the clip's timeline span). */
    fun timelineUsAtSource(sourceUs: Long): Long =
        (startUs + (sourceUs - sourceInUs) / speed).toLong().coerceIn(startUs, endUs)

    fun isActiveAt(t: Long): Boolean = t >= startUs && t < endUs
}

/**
 * Query index over the video clips. The old plan did a linear filter per frame; with hundreds
 * of clips and 60 fps that is wasted work on the render thread.
 */
class PreviewTimeline(clips: List<ClipSpec>, durationUs: Long? = null) {
    private val sorted: List<ClipSpec> =
        clips.filter { it.endUs > it.startUs && it.sourceOutUs > it.sourceInUs }
            .sortedWith(compareBy({ it.startUs }, { it.trackIndex }, { it.id }))
    private val prefixMaxEnd = LongArray(sorted.size)
    val clips: List<ClipSpec> get() = sorted
    val durationUs: Long = durationUs ?: (sorted.maxOfOrNull { it.endUs } ?: 0L)

    init {
        var m = Long.MIN_VALUE
        for (i in sorted.indices) {
            m = maxOf(m, sorted[i].endUs)
            prefixMaxEnd[i] = m
        }
    }

    /** Index of the last clip whose startUs <= t, or -1. */
    private fun lastStartingAtOrBefore(t: Long): Int {
        var lo = 0
        var hi = sorted.size - 1
        var ans = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (sorted[mid].startUs <= t) { ans = mid; lo = mid + 1 } else hi = mid - 1
        }
        return ans
    }

    /** Clips active at [t], bottom layer first (track asc, then start, then id). */
    fun activeAt(t: Long): List<ClipSpec> {
        var i = lastStartingAtOrBefore(t)
        if (i < 0) return emptyList()
        val out = ArrayList<ClipSpec>(4)
        while (i >= 0 && prefixMaxEnd[i] > t) {
            val c = sorted[i]
            if (c.endUs > t) out += c
            i--
        }
        out.sortWith(compareBy({ it.trackIndex }, { it.startUs }, { it.id }))
        return out
    }

    /** True while no video clip is active but the timeline still has content ahead. */
    fun isGap(t: Long): Boolean = sorted.isNotEmpty() && t < durationUs && activeAt(t).isEmpty()

    /** The smallest clip start strictly after [t], or null. */
    fun nextStartAfter(t: Long): Long? {
        val i = lastStartingAtOrBefore(t)
        return sorted.getOrNull(i + 1)?.startUs
    }

    /** Clips that START in (t, t + horizonUs], in start order (pre-roll candidates). */
    fun startingWithin(t: Long, horizonUs: Long): List<ClipSpec> {
        val out = ArrayList<ClipSpec>(4)
        var i = lastStartingAtOrBefore(t) + 1
        while (i < sorted.size && sorted[i].startUs <= t + horizonUs) {
            out += sorted[i]
            i++
        }
        return out
    }

    fun byId(id: String): ClipSpec? = sorted.firstOrNull { it.id == id }
}
