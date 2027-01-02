package app.clipforge.media.rendering

import app.clipforge.core.model.project.Clip
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.VideoClip

/**
 * CompositionEngine: builds the ordered layer tree consumed by preview AND export (same tree —
 * mandated).
 */
object CompositionEngine {

    /** One renderable layer in back-to-front order. */
    data class Layer(
        val clipId: String,
        val kind: Kind,
        val z: Int,                       // render order, higher = front
        val timelineStartUs: Long,
        val durationUs: Long,
        val transform: app.clipforge.core.model.project.Transform,
        val keyframes: List<app.clipforge.core.model.project.Keyframe> = emptyList(),
        /**
         * The media source this layer samples (source-aware fit — the layer's aspect derives from the
         * SOURCE's real dimensions, not a 16:9 assumption). Null for text/subtitle layers.
         */
        val sourceRef: String? = null,
        /** Clip on top of the canvas frame area (normalized). */
        val cropLeft: Float = 0f, val cropTop: Float = 0f,
        val cropRight: Float = 1f, val cropBottom: Float = 1f,
    ) {
        enum class Kind { VIDEO, IMAGE, TEXT, SUBTITLE, OVERLAY }
    }

    /**
     * Builds the back-to-front layer list at [timeUs]: video track 0 (back) → … → images →
     * overlays (logos/watermarks) → subtitles → text (front). Locked/hidden tracks are skipped.
     */
    fun layersAt(project: EditorProject, timeUs: Long): List<Layer> {
        val layers = mutableListOf<Layer>()

        // Video tracks: lower track index renders behind.
        project.timeline.videoTracks
            .filter { !it.hidden }
            .forEachIndexed { trackIndex, track ->
                track.clips.forEach { clip ->
                    // Clip state: a disabled clip is skipped by preview AND export (same rule as a hidden track,
                    // clip-granular).
                    if (clip.enabled && isActiveAt(clip, timeUs)) {
                        layers += Layer(
                            clipId = clip.id,
                            kind = if (isImage(clip, project)) Layer.Kind.IMAGE else Layer.Kind.VIDEO,
                            z = trackIndex * 10,
                            timelineStartUs = clip.timelineStartUs,
                            durationUs = clip.durationOnTimelineUs,
                            transform = clip.transform,
                            keyframes = clip.keyframes.orEmpty(),
                            sourceRef = clip.sourceRef,
                        )
                    }
                }
            }

        // Overlays (logos/watermarks) above all video.
        project.timeline.overlayTracks
            .filter { !it.hidden }
            .forEachIndexed { i, track ->
                track.clips.forEach { clip ->
                    if (clip.enabled && isActiveAt(clip, timeUs)) {
                        layers += Layer(
                            clipId = clip.id,
                            kind = Layer.Kind.OVERLAY,
                            z = 1000 + i * 10,
                            timelineStartUs = clip.timelineStartUs,
                            durationUs = clip.durationOnTimelineUs,
                            transform = clip.transform,
                            keyframes = clip.keyframes.orEmpty(),
                            sourceRef = clip.sourceRef,
                        )
                    }
                }
            }

        // Subtitles above overlays.
        project.timeline.subtitleTracks
            .filter { !it.hidden }
            .forEachIndexed { i, track ->
                track.clips.forEach { clip ->
                    if (clip.enabled && isActiveAt(clip, timeUs)) {
                        layers += Layer(
                            clipId = clip.id,
                            kind = Layer.Kind.SUBTITLE,
                            z = 2000 + i * 10,
                            timelineStartUs = clip.timelineStartUs,
                            durationUs = clip.durationOnTimelineUs,
                            transform = clip.transform,
                        )
                    }
                }
            }

        // Text on top.
        project.timeline.textTracks
            .filter { !it.hidden }
            .forEachIndexed { i, track ->
                track.clips.forEach { clip ->
                    if (clip.enabled && isActiveAt(clip, timeUs)) {
                        layers += Layer(
                            clipId = clip.id,
                            kind = Layer.Kind.TEXT,
                            z = 3000 + i * 10,
                            timelineStartUs = clip.timelineStartUs,
                            durationUs = clip.durationOnTimelineUs,
                            transform = clip.transform,
                        )
                    }
                }
            }

        return layers.sortedBy { it.z }
    }

    /**
     * Dynamic layer-count limit from device capability (message shown when exceeded is a UI
     * concern; this returns the verdict).
     */
    fun activeLayerLimit(lowRamDevice: Boolean): Int = if (lowRamDevice) 4 else 8

    fun exceedsLimit(layerCount: Int, lowRamDevice: Boolean): Boolean =
        layerCount > activeLayerLimit(lowRamDevice)

    private fun isActiveAt(clip: Clip, timeUs: Long): Boolean {
        val end = clip.timelineStartUs + clip.durationOnTimelineUs
        return timeUs >= clip.timelineStartUs && timeUs < end
    }

    private fun isImage(clip: VideoClip, project: EditorProject): Boolean =
        project.mediaSources.images.any { it.id == clip.sourceRef }
}
