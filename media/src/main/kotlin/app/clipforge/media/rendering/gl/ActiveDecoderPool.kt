package app.clipforge.media.rendering.gl

import android.content.Context
import android.view.Surface
import app.clipforge.core.model.timeline.TimelineRenderPlan

/**
 * ActiveDecoderPool (P1/P3 reliability): lazily creates ONE [VideoFrameDecoder] per clip the
 * moment that clip becomes ACTIVE, and releases it once the playhead has moved past the clip.
 * NOT thread-safe by design: owned by the one render thread.
 */
internal class ActiveDecoderPool(
    private val context: Context,
    private val plan: TimelineRenderPlan,
    private val surfaceFor: (clipId: String) -> Surface?,
    /**
     * Invoked when a clip's decoder is released; lets the owner free the matching OES texture
     * source (export: bounded SurfaceTexture/HandlerThread usage on long timelines instead of one
     * per clip for the whole encode).
     */
    private val onDecoderReleased: (clipId: String) -> Unit = {},
) {
    private val decoders = LinkedHashMap<String, VideoFrameDecoder>()
    /** Clips whose decoder could not be created/prepared (named, surfaced). */
    private val failedClips = LinkedHashMap<String, String>()

    val failures: List<String> get() = failedClips.values.toList()

    /** The decoder for [seg], creating and preparing it on first use. */
    fun decoderFor(seg: TimelineRenderPlan.Segment): VideoFrameDecoder? {
        decoders[seg.clipId]?.let { return it }
        if (seg.clipId in failedClips) return null
        val surface = surfaceFor(seg.clipId)
        if (surface == null) {
            failedClips[seg.clipId] = "Could not attach a decode surface for clip ${seg.clipId}."
            return null
        }
        val d = VideoFrameDecoder(
            context = context,
            uri = seg.uri,
            outputSurface = surface,
            startUs = seg.sourceInUs,
            endUs = seg.sourceOutUs,
        )
        if (!d.prepare()) {
            d.release()
            failedClips[seg.clipId] = "Could not open ${seg.uri} for decoding (clip ${seg.clipId})."
            return null
        }
        decoders[seg.clipId] = d
        return d
    }

    /**
     * Releases decoders whose clips ended at least [graceUs] before [positionUs] (forward playback
     * only). Export passes grace 0 (strictly monotonic); preview passes a grace window so tiny
     * oscillations around a boundary do not thrash create/release.
     */
    fun releaseEnded(positionUs: Long, graceUs: Long = 1_000_000L) {
        val ended = plan.segments.filter { it.endUs + graceUs <= positionUs }
        ended.forEach { seg ->
            decoders.remove(seg.clipId)?.let {
                runCatching { it.release() }
                // Also drop the clip's OES texture source: without this a 100-clip timeline kept 100 live
                // SurfaceTextures + notify threads for the entire encode (only decoders were bounded).
                runCatching { onDecoderReleased(seg.clipId) }
            }
            failedClips.remove(seg.clipId)   // a seek back may retry it
        }
    }

    /** Releases every decoder (teardown / context loss). */
    fun releaseAll() {
        decoders.values.forEach { runCatching { it.release() } }
        decoders.clear()
        failedClips.clear()
    }

    val size: Int get() = decoders.size
}
