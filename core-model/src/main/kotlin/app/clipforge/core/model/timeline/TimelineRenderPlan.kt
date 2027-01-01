package app.clipforge.core.model.timeline

import app.clipforge.core.model.project.AudioClip
import app.clipforge.core.model.project.AudioTrack
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.VideoClip

/**
 * TimelineRenderPlan: one shared, pure-Kotlin description of WHAT plays
 * WHEN, derived from [EditorProject]. Gaps: no segment is active; the caller shows background
 * (never the next clip early — the ExoPlayer playlist position must be paused).
 */
data class TimelineRenderPlan(
    val segments: List<Segment>,
    val voices: List<Voice>,
    val missingSourceRefs: List<String>,
    /** Still-image clips on video tracks (no decoder; drawn by the scene builder). */
    val stills: List<Still> = emptyList(),
    /**
     * scene-rendered layers (text/subtitle/image overlays) with their timeline occupancy, so
     * [durationUs] counts them exactly like Timeline.durationUs does — preview and export agree on
     * the length.
     */
    val overlays: List<Overlay> = emptyList(),
) {
    /** One still image clip: it occupies time on the timeline but needs no decoding. */
    data class Still(val clipId: String, val startUs: Long, val endUs: Long)

    /** One playable video clip on the timeline. */
    data class Segment(
        val clipId: String,
        val uri: String,
        val trackIndex: Int,
        val startUs: Long,
        val endUs: Long,
        val sourceInUs: Long,
        val sourceOutUs: Long,
        val speed: Double,
        val volume: Double?,
    ) {
        /**
         * The SOURCE time to decode for a given TIMELINE instant — the ONE mapping shared by preview
         * and export (P2 parity by construction: both engines call this instead of re-deriving the
         * formula). timeline local time × speed, clamped to the clip's source window.
         */
        fun sourceUsAt(timelineUs: Long): Long {
            val localUs = timelineUs - startUs
            return (sourceInUs + localUs * speed).toLong()
                .coerceIn(sourceInUs, (sourceOutUs - 1).coerceAtLeast(sourceInUs))
        }
    }

    /** One audio clip (music / detached audio) on the timeline. */
    data class Voice(
        val clipId: String,
        val uri: String,
        val trackIndex: Int,
        val startUs: Long,
        val endUs: Long,
        val sourceInUs: Long,
        val sourceOutUs: Long,
        val speed: Double,
        val clip: AudioClip,
        val trackMuted: Boolean,
    )

    /** Total timeline duration (end of the last clip of any visible track). */
    val durationUs: Long
        get() {
            val segEnd = segments.maxOfOrNull { it.endUs }
            val stillEnd = stills.maxOfOrNull { it.endUs }
            val voiceEnd = voices.maxOfOrNull { it.endUs }
            val overlayEnd = overlayEndUs
            return listOfNotNull(segEnd, stillEnd, voiceEnd, overlayEnd).maxOrNull() ?: 0L
        }

    /** End of the last clip on a visible text/subtitle/overlay track. */
    val overlayEndUs: Long
        get() = overlays.maxOfOrNull { it.endUs } ?: 0L

    /** One scene-rendered overlay/text/subtitle layer's occupancy on the timeline. */
    data class Overlay(
        val clipId: String,
        val kind: OverlayKind,
        val startUs: Long,
        val endUs: Long,
    )

    enum class OverlayKind { TEXT, SUBTITLE, IMAGE_OVERLAY }

    /**
     * The segment active at [timelineUs] (half-open interval), or null inside a gap. Overlap
     * within a track: the EARLIEST-STARTED clip wins; ties on start break by track order
     * (lower [Segment.trackIndex] first), then by clip id (lexicographic) — the exact order
     * [fromProject] sorts `segments` with, so the pick is deterministic for identical start
     * times and never depends on iteration state. Track-priority/compositing semantics are
     * untouched: [candidatesAt] still exposes every overlapping segment.
     */
    fun segmentAt(timelineUs: Long): Segment? =
        candidatesAt(timelineUs).minByOrNull { it.startUs }

    /** All segments active at [timelineUs] (for layering / composition). */
    fun candidatesAt(timelineUs: Long): List<Segment> =
        segments.filter { timelineUs >= it.startUs && timelineUs < it.endUs }

    /** The voice active at [timelineUs] (any of them, for sync purposes). */
    fun voiceAt(timelineUs: Long): Voice? =
        voices.firstOrNull { timelineUs >= it.startUs && timelineUs < it.endUs }

    /**
     * True while the timeline is inside a GAP: no video segment is active, but segments exist
     * later. Preview must pause the playlist here instead of advancing to the next item early.
     */
    fun inGap(timelineUs: Long): Boolean =
        segments.isNotEmpty() &&
            segmentAt(timelineUs) == null &&
            timelineUs < durationUs

    companion object {
        fun fromProject(project: EditorProject): TimelineRenderPlan {
            val videoSources = project.mediaSources.videos.associateBy { it.id }
            val audioSources = project.mediaSources.audio.associateBy { it.id }
            val imageIds = project.mediaSources.images.map { it.id }.toSet()
            val imagesById = project.mediaSources.images.associateBy { it.id }
            val stills = mutableListOf<Still>()

            val segments = mutableListOf<Segment>()
            val voices = mutableListOf<Voice>()
            val overlays = mutableListOf<Overlay>()
            val missing = mutableListOf<String>()

            project.timeline.videoTracks
                .filterNot { it.hidden }          // hidden excluded; locked still plays
                .forEachIndexed { trackIndex, track ->
                    track.clips
                        .filter { it.sourceOutUs > it.sourceInUs && it.enabled }
                        .sortedWith(compareBy({ it.timelineStartUs }, { it.id }))
                        .forEach { clip ->
                            if (clip.sourceRef in imageIds || imagesById.containsKey(clip.sourceRef)) {
                                stills += Still(clip.id, clip.timelineStartUs,
                                    clip.timelineStartUs + clip.durationOnTimelineUs)
                                return@forEach
                            }
                            val src = videoSources[clip.sourceRef]
                            if (src == null) {
                                missing += clip.sourceRef        // surfaced, never dropped
                                return@forEach
                            }
                            segments += clip.toSegment(src.uri, trackIndex)
                        }
                }

            project.timeline.audioTracks
                .filterNot { it.hidden }
                .forEachIndexed { trackIndex, track: AudioTrack ->
                    track.clips
                        .filter { it.sourceOutUs > it.sourceInUs && it.enabled }
                        .forEach { clip ->
                            val audioSrc = audioSources[clip.sourceRef]
                            val videoSrc = videoSources[clip.sourceRef]
                            when {
                                audioSrc != null -> voices += clip.toVoice(audioSrc.uri, trackIndex, track.muted)
                                videoSrc != null -> voices += clip.toVoice(videoSrc.uri, trackIndex, track.muted)
                                else -> missing += clip.sourceRef
                            }
                        }
                }

            // scene-rendered layers (text / subtitles / image overlays) occupy timeline time too — a tail
            // overlay must extend the export, not be cut at the last video clip's end.
            fun overlayEndOf(startUs: Long, durationUs: Long) = startUs + durationUs
            project.timeline.textTracks
                .filterNot { it.hidden }
                .forEach { track ->
                    track.clips.filter { it.enabled }.forEach { clip ->
                        overlays += Overlay(
                            clipId = clip.id, kind = OverlayKind.TEXT,
                            startUs = clip.timelineStartUs,
                            endUs = overlayEndOf(clip.timelineStartUs, clip.durationOnTimelineUs),
                        )
                    }
                }
            project.timeline.subtitleTracks
                .filterNot { it.hidden }
                .forEach { track ->
                    track.clips.filter { it.enabled }.forEach { clip ->
                        overlays += Overlay(
                            clipId = clip.id, kind = OverlayKind.SUBTITLE,
                            startUs = clip.timelineStartUs,
                            endUs = overlayEndOf(clip.timelineStartUs, clip.durationOnTimelineUs),
                        )
                    }
                }
            project.timeline.overlayTracks
                .filterNot { it.hidden }
                .forEach { track ->
                    track.clips.filter { it.enabled }.forEach { clip ->
                        // An overlay clip whose image source is unknown is a MISSING source, never a silent skip.
                        if (imagesById.containsKey(clip.sourceRef)) {
                            overlays += Overlay(
                                clipId = clip.id, kind = OverlayKind.IMAGE_OVERLAY,
                                startUs = clip.timelineStartUs,
                                endUs = overlayEndOf(clip.timelineStartUs, clip.durationOnTimelineUs),
                            )
                        } else {
                            missing += clip.sourceRef
                        }
                    }
                }

            return TimelineRenderPlan(
                segments = segments.sortedWith(compareBy({ it.startUs }, { it.trackIndex }, { it.clipId })),
                voices = voices,
                missingSourceRefs = missing.distinct(),
                stills = stills,
                overlays = overlays,
            )
        }

        private fun VideoClip.toSegment(uri: String, trackIndex: Int) = Segment(
            clipId = id,
            uri = uri,
            trackIndex = trackIndex,
            startUs = timelineStartUs,
            endUs = timelineStartUs + durationOnTimelineUs,
            sourceInUs = sourceInUs,
            sourceOutUs = sourceOutUs,
            speed = if (speed > 0.0) speed else 1.0,
            volume = volume,
        )

        private fun AudioClip.toVoice(uri: String, trackIndex: Int, trackMuted: Boolean) = Voice(
            clipId = id,
            uri = uri,
            trackIndex = trackIndex,
            startUs = timelineStartUs,
            endUs = timelineStartUs + durationOnTimelineUs,
            sourceInUs = sourceInUs,
            sourceOutUs = sourceOutUs,
            speed = if (speed > 0.0) speed else 1.0,
            clip = this,
            trackMuted = trackMuted,
        )
    }
}
