package app.clipforge.core.model.command

import app.clipforge.core.model.project.AudioClip
import app.clipforge.core.model.project.Clip
import app.clipforge.core.model.project.EffectInstance
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.Keyframe
import app.clipforge.core.model.project.OverlayClip
import app.clipforge.core.model.project.TextClip
import app.clipforge.core.model.project.VideoClip

/**
 * Real trim command on the Project Model (P0-4): adjusts a clip's sourceIn/sourceOut.
 *
 * P2.8 — STANDARD NLE trim semantics: a START-trim advances `timelineStartUs` by the
 * in-point delta (converted to timeline µs through speed) so the clip's RIGHT edge stays
 * anchored on the timeline — exactly what the drag preview in `TimelineClipView` shows
 * (left edge moves, right edge fixed). The old behavior kept `timelineStartUs` fixed, so
 * after a start-trim the committed clip shrank from the RIGHT — visual and model disagreed.
 * An END-trim keeps the start (and `timelineStartUs`) untouched, as both visual and model
 * agree on already. Undo restores the exact previous (source + placement) state.
 *
 * TASK 2 — the start delta itself is CLAMPED (not the placement after the fact): the old
 * code clamped `timelineStartUs` at 0 while still advancing the in-point, so a leftward
 * drag on a clip at the origin lengthened the clip and MOVED the right edge. With the delta
 * clamped to `max(-timelineStartUs, -sourceIn/speed)` the placement never goes negative, the
 * in-point never precedes the source, and the right edge cannot move.
 *
 * TASK 2 — clip-local KEYFRAMES follow the in-point. Time basis (verified against the
 * consumers): transform keyframes are sampled at `timeUs - timelineStartUs`
 * (RenderScene.buildAt), effect-intensity keyframes at the same clip-local instant, audio
 * volume keyframes at clip-relative `relUs` (VolumeGainCurve) — all CLIP-LOCAL TIMELINE µs;
 * speed does NOT enter the keyframe basis. A start trim by `delta` therefore shifts every
 * keyframe by `-delta`; on a forward trim the keyframes that fall before the new start are
 * replaced by ONE boundary keyframe at t=0 per property holding the interpolated value at
 * the cut (dropping them outright would make the animation jump to the first survivor's
 * value). Applies to [VideoClip.keyframes], [AudioClip.volumeKeyframes] and the keyframes
 * of the clip's effects (a SHARED effect — referenced by another clip too — is cloned with
 * a fresh id so only this clip's animation moves). Undo restores everything exactly.
 */
data class TrimClipCommand(
    val clipId: String,
    val newSourceInUs: Long,
    val newSourceOutUs: Long,
    /** Fresh-id source for shared-effect clones (deterministic in tests). */
    val idGen: IdGenerator = IdGenerator.NANO_TIME,
    override val coalesceKey: String = "trim-$clipId",
) : EditingCommand {

    override val description = "trim clip $clipId"

    private var previousIn: Long? = null
    private var previousOut: Long? = null
    private var previousStart: Long? = null

    // TASK 2 undo snapshots (keyframes + effect wiring; scalars above).
    private var previousKeyframes: List<Keyframe>? = null
    private var previousVolumeKeyframes: List<Keyframe>? = null
    private var previousEffectIds: List<String>? = null
    /** Effects shifted IN PLACE by execute: id -> original keyframes. */
    private var previousEffectKeyframes: Map<String, List<Keyframe>> = emptyMap()
    /** Clone ids added by execute (shared effects), removed again on undo. */
    private var addedCloneEffectIds: List<String> = emptyList()

    override fun execute(project: EditorProject): EditorProject {
        val clip = SplitClipCommand.findClip(project, clipId) ?: return project
        // A source whose container reports NO duration (0 µs) has no out-point to trim to:
        // coerceIn(1, 0) is an empty range and threw IllegalArgumentException straight out of
        // the gesture callback. The trim is a no-op instead, exactly like an unknown clip — and
        // no previous state is recorded, so nothing of a no-op can reach the undo stack.
        val maxOut = sourceDurationUs(project, clip.sourceRef) ?: Long.MAX_VALUE
        if (maxOut < 1L) return project
        previousIn = clip.sourceInUs
        previousOut = clip.sourceOutUs
        previousStart = clip.timelineStartUs
        previousKeyframes = app.clipforge.core.model.animation.ClipKeyframes.raw(clip)
        previousVolumeKeyframes = (clip as? AudioClip)?.volumeKeyframes
        previousEffectIds = clip.effectIds
        // Guard the whole range BEFORE coercing: a negative out-point made coerceIn(0, negative) throw
        // (empty range) and crashed the editor; an out-point beyond the source created a clip
        // rendering past the media end.
        val safeOut = newSourceOutUs.coerceIn(1L, maxOut)
        var safeIn = newSourceInUs.coerceIn(0L, safeOut - 1L)
        val speed = clip.effectiveSpeed.coerceAtLeast(0.01)
        // The in-point delta in TIMELINE µs ((newIn - oldIn) / speed), applied to the
        // placement: the right edge (timelineStart + duration) stays anchored.
        //
        // TASK 2: clamp the DELTA (never the placement afterwards) so that
        //   (a) timelineStart + delta >= 0 — the clip never slides left of the origin, and
        //   (b) sourceIn + delta·speed >= 0 — the in-point never precedes the source.
        // Clamping the delta keeps start and in-point CONSISTENT, so the right edge is
        // anchored by construction; the old `newStart.coerceAtLeast(0)` advanced the
        // in-point anyway and lengthened the clip at the origin.
        var startDeltaUs = ((safeIn - clip.sourceInUs) / speed).toLong()
        val minStartDeltaUs = maxOf(
            -clip.timelineStartUs,
            (-clip.sourceInUs.toDouble() / speed).toLong(),
        )
        if (startDeltaUs < minStartDeltaUs) {
            startDeltaUs = minStartDeltaUs
            // Recompute the in-point FROM the clamped delta (rounding aside, placement and
            // in-point stay consistent and the right edge stays put).
            safeIn = (clip.sourceInUs + startDeltaUs * speed).toLong().coerceIn(0L, safeOut - 1L)
        }
        val newStart = clip.timelineStartUs + startDeltaUs

        // ── TASK 2: keyframes follow the in-point (clip-local timeline basis). ──
        var effects = project.effects
        val remap = HashMap<String, String>()
        // Undo snapshot: the ORIGINAL keyframes of effects shifted in place.
        val originals = HashMap<String, List<Keyframe>>()
        // What execute applies: id -> shifted keyframes.
        val shifts = HashMap<String, List<Keyframe>>()
        val clones = ArrayList<EffectInstance>()
        if (startDeltaUs != 0L) {
            val sharedIds = effectIdsOfOtherClips(project, clipId)
            for (fx in project.effects) {
                if (fx.id !in clip.effectIds || fx.keyframes.isEmpty()) continue
                val shifted = shiftKeyframesForStartTrim(fx.keyframes, startDeltaUs)
                if (shifted != fx.keyframes) {
                    recordEffectShift(fx, shifted, sharedIds, remap, originals, shifts, clones)
                }
            }
            if (shifts.isNotEmpty()) {
                effects = effects.map { fx -> shifts[fx.id]?.let { fx.copy(keyframes = it) } ?: fx }
            }
            if (clones.isNotEmpty()) effects = effects + clones
        }
        previousEffectKeyframes = originals
        addedCloneEffectIds = clones.map { it.id }

        val newProject = project.copy(effects = effects)
        return SplitClipCommand.replaceClips(
            newProject,
            clipId,
            listOf(clip.withStartTrim(safeIn, safeOut, newStart, startDeltaUs, remap)),
        )
    }

    /** Records one shifted effect: clone it when shared, otherwise shift it in place. */
    private fun recordEffectShift(
        fx: EffectInstance,
        shifted: List<Keyframe>,
        sharedIds: Set<String>,
        remap: HashMap<String, String>,
        originals: HashMap<String, List<Keyframe>>,
        shifts: HashMap<String, List<Keyframe>>,
        clones: ArrayList<EffectInstance>,
    ) {
        if (fx.id in sharedIds) {
            // Referenced by another clip too: clone (fresh id) so only THIS clip's
            // animation moves — the DuplicateClipCommand precedent.
            val cloneId = "${fx.id}-trim-${idGen.nextStamp()}"
            remap[fx.id] = cloneId
            clones += fx.copy(id = cloneId, keyframes = shifted)
        } else {
            originals[fx.id] = fx.keyframes
            shifts[fx.id] = shifted
        }
    }

    override fun undo(project: EditorProject): EditorProject {
        val prevIn = previousIn ?: return project
        val prevOut = previousOut ?: return project
        val prevStart = previousStart ?: return project
        var p = project
        // Remove the shared-effect clones execute added, then restore the in-place-shifted
        // keyframes — both no-ops when the trim touched no effects.
        if (addedCloneEffectIds.isNotEmpty()) {
            p = p.copy(effects = p.effects.filter { it.id !in addedCloneEffectIds })
        }
        if (previousEffectKeyframes.isNotEmpty()) {
            p = p.copy(effects = p.effects.map { fx ->
                previousEffectKeyframes[fx.id]?.let { fx.copy(keyframes = it) } ?: fx
            })
        }
        val clip = SplitClipCommand.findClip(p, clipId) ?: return p
        return SplitClipCommand.replaceClips(
            p,
            clipId,
            listOf(
                clip.withRestoredTrim(
                    prevIn, prevOut, prevStart,
                    previousKeyframes, previousVolumeKeyframes, previousEffectIds,
                ),
            ),
        )
    }

    /** Applies the trim + the keyframe shift + the effect-id remap to one clip. */
    private fun Clip.withStartTrim(
        sourceInUs: Long,
        sourceOutUs: Long,
        timelineStartUs: Long,
        startDeltaUs: Long,
        effectIdRemap: Map<String, String>,
    ): Clip = when (this) {
        is VideoClip -> copy(
            sourceInUs = sourceInUs, sourceOutUs = sourceOutUs, timelineStartUs = timelineStartUs,
            keyframes = keyframes?.let { shiftKeyframesForStartTrim(it, startDeltaUs) },
            effectIds = effectIds.remapEffects(effectIdRemap),
        )
        is AudioClip -> copy(
            sourceInUs = sourceInUs, sourceOutUs = sourceOutUs, timelineStartUs = timelineStartUs,
            volumeKeyframes = volumeKeyframes?.let { shiftKeyframesForStartTrim(it, startDeltaUs) },
            effectIds = effectIds.remapEffects(effectIdRemap),
        )
        is TextClip -> copy(
            sourceInUs = sourceInUs, sourceOutUs = sourceOutUs, timelineStartUs = timelineStartUs,
            effectIds = effectIds.remapEffects(effectIdRemap),
        )
        is OverlayClip -> copy(
            sourceInUs = sourceInUs, sourceOutUs = sourceOutUs, timelineStartUs = timelineStartUs,
            keyframes = keyframes?.let { shiftKeyframesForStartTrim(it, startDeltaUs) },
            effectIds = effectIds.remapEffects(effectIdRemap),
        )
        else -> this
    }

    /** Undo's counterpart of [withStartTrim]: scalars AND keyframes AND effect ids back. */
    private fun Clip.withRestoredTrim(
        sourceInUs: Long,
        sourceOutUs: Long,
        timelineStartUs: Long,
        keyframes: List<Keyframe>?,
        volumeKeyframes: List<Keyframe>?,
        effectIds: List<String>?,
    ): Clip = when (this) {
        is VideoClip -> copy(
            sourceInUs = sourceInUs, sourceOutUs = sourceOutUs, timelineStartUs = timelineStartUs,
            keyframes = keyframes, effectIds = effectIds ?: this.effectIds,
        )
        is AudioClip -> copy(
            sourceInUs = sourceInUs, sourceOutUs = sourceOutUs, timelineStartUs = timelineStartUs,
            volumeKeyframes = volumeKeyframes, effectIds = effectIds ?: this.effectIds,
        )
        is TextClip -> copy(
            sourceInUs = sourceInUs, sourceOutUs = sourceOutUs, timelineStartUs = timelineStartUs,
            effectIds = effectIds ?: this.effectIds,
        )
        is OverlayClip -> copy(
            sourceInUs = sourceInUs, sourceOutUs = sourceOutUs, timelineStartUs = timelineStartUs,
            keyframes = keyframes, effectIds = effectIds ?: this.effectIds,
        )
        else -> this
    }

    private fun List<String>.remapEffects(remap: Map<String, String>): List<String> =
        if (remap.isEmpty()) this else map { remap[it] ?: it }

    /** Every effect id referenced by any clip EXCEPT [exceptClipId] (shared-effect test). */
    private fun effectIdsOfOtherClips(project: EditorProject, exceptClipId: String): Set<String> =
        buildSet {
            fun addAllClips(clips: List<Clip>) {
                for (c in clips) if (c.id != exceptClipId) addAll(c.effectIds)
            }
            with(project.timeline) {
                (videoTracks + audioTracks + textTracks + subtitleTracks + overlayTracks)
                    .forEach { addAllClips(it.clips) }
            }
        }

    companion object {
        /**
         * Shifts CLIP-LOCAL keyframes for a start trim by [startDeltaUs] (timeline µs — the
         * basis every consumer samples: `timeUs - timelineStartUs`; speed does not apply).
         *
         * Forward trim (`startDeltaUs > 0`): the new t=0 is the old t=startDelta, so every
         * keyframe moves by -startDelta. Keyframes that fall before the new start are
         * REPLACED by one boundary keyframe at t=0 per property holding the INTERPOLATED
         * value at the cut — dropping them outright would hold the first survivor's value
         * from t=0 (the animation would jump at the cut).
         *
         * Backward extend (`startDeltaUs < 0`): every keyframe moves by -startDelta (later);
         * the footage before the old start simply holds the first keyframe's value (the
         * evaluator clamps before the first keyframe) — no resampling needed.
         */
        internal fun shiftKeyframesForStartTrim(
            keyframes: List<Keyframe>,
            startDeltaUs: Long,
        ): List<Keyframe> {
            if (startDeltaUs == 0L || keyframes.isEmpty()) return keyframes
            return keyframes
                .groupBy { it.property }
                .flatMap { (property, ofProperty) ->
                    val sorted = ofProperty.sortedBy { it.timeUs }
                    if (startDeltaUs < 0L) {
                        sorted.map { it.copy(timeUs = it.timeUs - startDeltaUs) }
                    } else {
                        val surviving = sorted
                            .filter { it.timeUs - startDeltaUs >= 0L }
                            .map { it.copy(timeUs = it.timeUs - startDeltaUs) }
                        val hasDropped = sorted.size != surviving.size
                        when {
                            !hasDropped -> surviving
                            // A keyframe exactly AT the cut already defines the value at t=0.
                            surviving.any { it.timeUs == 0L } -> surviving
                            else -> {
                                // ONE boundary keyframe PLACED at t=0 holding the value AT THE
                                // CUT (old-t = startDeltaUs) — sampling at 0 read the curve's
                                // START value instead, flattening the animation at the trim
                                // point (shared KeyframeBoundary math — see SplitClipCommand).
                                listOf(
                                    KeyframeBoundary.keyframeAt(
                                        property, placeAtUs = 0L, sampleAtUs = startDeltaUs, sorted,
                                    ),
                                ) + surviving
                            }
                        }
                    }
                }
                .sortedBy { it.timeUs }
        }

    }
}
