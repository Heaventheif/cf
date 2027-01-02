package app.clipforge.core.model.audio

import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.Keyframe
import app.clipforge.core.model.timeline.TimelineRenderPlan
import kotlin.math.min
import kotlin.math.pow

/** "Auto-duck music under voice" — PURE generator, no Android imports. */
object AutoDuck {

    /** Ducking shape. */
    data class Params(
        val attackUs: Long = 300_000L,
        val releaseUs: Long = 800_000L,
        val dipDb: Double = -12.0,
    )

    /** Half-open timeline interval [startUs, endUs). */
    data class VoiceSpan(val startUs: Long, val endUs: Long)

    /** dB → linear amplitude multiplier (negative dB attenuates), clamped to 0..1. */
    fun dipMultiplier(dipDb: Double): Double = when {
        dipDb == Double.NEGATIVE_INFINITY -> 0.0
        dipDb.isFinite() -> 10.0.pow(dipDb / 20.0).coerceIn(0.0, 1.0)
        else -> 1.0   // NaN or +Infinity: no finite dip, no change
    }

    /**
     * The audible spans of every OTHER clip: audio-track clips (track or clip muted / volume 0
     * excluded) and video segments whose probed
     * [app.clipforge.core.model.project.VideoSource.hasAudio] is true and whose own volume is not
     * 0. "Voice" cannot be told from data, so the helper ducks under ALL other audible sources —
     * the caller applies it to a selected MUSIC clip.
     */
    fun voiceSpans(
        project: EditorProject,
        plan: TimelineRenderPlan,
        exceptClipId: String,
    ): List<VoiceSpan> {
        val videosById = project.mediaSources.videos.associateBy { it.id }
        val videoClipSourceRef = project.timeline.videoTracks
            .flatMap { it.clips }
            .associate { it.id to it.sourceRef }
        val spans = mutableListOf<VoiceSpan>()
        plan.voices.forEach { v ->
            if (v.clipId == exceptClipId) return@forEach
            if (v.trackMuted || v.clip.muted || v.clip.volume <= 0.0) return@forEach
            spans += VoiceSpan(v.startUs, v.endUs)
        }
        plan.segments.forEach { seg ->
            if ((seg.volume ?: 1.0) <= 0.0) return@forEach
            val hasAudio = videoClipSourceRef[seg.clipId]
                ?.let { videosById[it]?.hasAudio } == true
            if (!hasAudio) return@forEach
            spans += VoiceSpan(seg.startUs, seg.endUs)
        }
        return spans.sortedWith(compareBy({ it.startUs }, { it.endUs }))
    }

    /** One merged dip window, clip-local, with its capped ramp lengths. */
    private class Window(val start: Long, val end: Long, attackUs: Long, releaseUs: Long) {
        /** Ramps never cross: each is capped at half the window length. */
        val attack = min(attackUs.coerceAtLeast(0L), (end - start) / 2)
        val release = min(releaseUs.coerceAtLeast(0L), (end - start) / 2)

        /** Envelope value at [t] (any clip-local time) — piecewise linear. */
        fun envelopeAt(t: Double, dip: Double): Double = when {
            t <= start || t >= end -> 1.0
            t < start + attack -> 1.0 + (dip - 1.0) * ((t - start) / attack)
            t > end - release -> dip + (1.0 - dip) * ((t - (end - release)) / release)
            else -> dip
        }

        /** Corners of the piece (times that carry envelope information). */
        val corners: List<Long>
            get() = buildList {
                add(start)
                // A zero-length ramp is a STEP — sample 1 µs on its far side
                // so the step stays representable by LINEAR keyframes.
                add(if (attack > 0) start + attack else start + 1)
                add(if (release > 0) end - release else end - 1)
                add(end)
            }
    }

    /**
     * VOLUME keyframes ducking a music clip placed at [musicStartUs] on the timeline,
     * [musicDurationUs] long, under [voiceSpansUs] (timeline half-open intervals — from
     * [voiceSpans] or hand-made in tests).
     */
    fun volumeKeyframes(
        musicStartUs: Long,
        musicDurationUs: Long,
        voiceSpansUs: List<VoiceSpan>,
        params: Params = Params(),
    ): List<Keyframe> {
        if (musicDurationUs <= 0L) return emptyList()
        val dip = dipMultiplier(params.dipDb)

        // Voice spans → CLIP-LOCAL windows, UNclamped (a voice that starts before / ends after the
        // music still shapes the envelope inside the clip), overlapping ones MERGED so two voices
        // back-to-back produce one continuous dip instead of a sawtooth.
        val spans = mutableListOf<Pair<Long, Long>>()   // (startLocal, endLocal)
        voiceSpansUs
            .filter { it.endUs > it.startUs }
            .sortedWith(compareBy({ it.startUs }, { it.endUs }))
            .forEach { span ->
                val ls = span.startUs - musicStartUs
                val le = span.endUs - musicStartUs
                val last = spans.lastOrNull()
                if (last != null && ls <= last.second) {
                    spans[spans.size - 1] = last.first to maxOf(last.second, le)
                } else {
                    spans += ls to le
                }
            }
        val windows = spans.map { (s, e) -> Window(s, e, params.attackUs, params.releaseUs) }
        if (windows.isEmpty()) return emptyList()

        fun envelope(t: Double): Double =
            windows.firstOrNull { t >= it.start && t <= it.end }
                ?.envelopeAt(t, dip) ?: 1.0

        // Keyframe times: the clip edges plus every envelope corner, all clamped INTO the clip and
        // evaluated at the clamped time — so a dip already in progress at the clip start (or still
        // held at its end) starts/stops at the exact mid-ramp value.
        val times = mutableSetOf(0L, musicDurationUs)
        windows.forEach { w -> times += w.corners }

        val sampled = times.asSequence()
            .map { it.coerceIn(0L, musicDurationUs) }
            .sorted()
            .map { t -> Keyframe(Keyframe.KeyframeProperty.VOLUME, t, envelope(t.toDouble())) }
            // Corners clamped onto the same clip edge collapse to one
            // deterministic keyframe (same time → same envelope value).
            .distinctBy { it.timeUs }
            .toList()

        return if (sampled.all { it.value == 1.0 }) emptyList() else sampled
    }
}
