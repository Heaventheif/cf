package app.clipforge.core.model.command

import app.clipforge.core.model.project.Canvas
import app.clipforge.core.model.project.Clip
import app.clipforge.core.model.project.EffectInstance
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.Keyframe
import app.clipforge.core.model.project.VideoClip

/**
 * Splits a clip at [splitAtTimelineUs] into two clips.
 *
 * P2.6 — the split is CORRECT per-half, not just addressable:
 *  - **Effects:** the right half references CLONED `EffectInstance`s (fresh deterministic ids,
 *    generated on first execute and reused on redo). Adjusting/deleting an effect on one half
 *    never mutates the other. The left keeps the ORIGINAL instances.
 *  - **Effect keyframes:** partitioned at the cut on BOTH halves — the LEFT half's effect
 *    instances are re-keyed to `timeUs <= localSplitUs` (keyframes past the cut belong to the
 *    right half's window and must not linger in the left half's instance), the right half's
 *    clones keep `timeUs >= localSplitUs` shifted by `-localSplitUs`. When the cut lands
 *    BETWEEN two keyframes of a property, BOTH halves additionally receive a boundary
 *    keyframe holding the interpolated value at the cut (left: at the cut; right: at t=0)
 *    — the shared [KeyframeBoundary] math TrimClipCommand uses — so the animation curve is
 *    CONTINUOUS across the split instead of flattening (left) or jumping (right).
 *  - **Transform keyframes / volume keyframes:** the same partition rule on both halves.
 *  - **Source offsets:** video/audio halves are speed-aware (timeline µs × speed); TextClip
 *    and OverlayClip offsets are PLAIN timeline µs — their `durationOnTimelineUs` IGNORES
 *    speed (`sourceOut − sourceIn`), so scaling their source window by speed desynced the
 *    halves from the timeline.
 *  - **Transitions:** the internal cut has NO transition — left's `transitionOutId` and right's
 *    `transitionInId` are cleared (left keeps `transitionInId`, right keeps `transitionOutId`).
 *  - **Audio fades:** `fadeOutUs` cleared on the left, `fadeInUs` cleared on the right, and the
 *    remaining fades clamped to each half's duration (no unintended dip across the cut).
 *  - **Ids:** the right half's id is collision-safe — `"${clip.id}~$splitAt"`, extended with a
 *    generated stamp while it collides with an EXISTING clip id in the project (a re-split of a
 *    moved/trimmed left half at the same timeline timestamp must never collide). The id THIS
 *    instance generated is exposed via [rightClipId] so callers (selection!) never have to
 *    re-derive it — the naive `"${clip.id}~$pos"` guess breaks the moment a collision suffix
 *    is appended.
 *  - **Undo:** restores the exact pre-split snapshot.
 */
data class SplitClipCommand(
    val clipId: String,
    val splitAtTimelineUs: Long,
    /** Injected for deterministic ids in tests; default = monotonic nanoTime. */
    val idGen: IdGenerator = IdGenerator.NANO_TIME,
) : EditingCommand {

    override val description = "split clip $clipId at ${(splitAtTimelineUs / 1000)}ms"

    private var snapshot: EditorProject? = null

    // Ids generated on the FIRST execute and reused afterwards (deterministic redo).
    private var rightId: String? = null
    private var effectIdMap: Map<String, String>? = null   // original effect id → cloned id for right
    private var leftEffectIdMap: Map<String, String>? = null   // original effect id → id for left (cached for redo)

    /**
     * The id of the right half THIS instance created (after the first execute; null before,
     * and null when the split was refused — clip missing / too short). Callers that need to
     * address the new half (selection after a playhead split) MUST use this instead of
     * re-deriving `"${clip.id}~$splitAt"`: the command appends a collision suffix when that
     * base id already exists, and the naive guess then points at nothing.
     */
    fun rightClipId(): String? = rightId

    override fun execute(project: EditorProject): EditorProject {
        snapshot = project
        val clip = findClip(project, clipId) ?: return project
        val timelineStart = clip.timelineStartUs
        val duration = clip.durationOnTimelineUs
        // A clip shorter than 2µs cannot be split into two halves — coerceIn
        // with an empty range would throw and crash the editor session.
        if (duration < 2) return project
        val splitAt = splitAtTimelineUs.coerceIn(timelineStart + 1, timelineStart + duration - 1)

        // Timeline offset → source offset. Video/audio: speed-aware. Text/overlay: PLAIN
        // offset — their durationOnTimelineUs is (sourceOut - sourceIn) with NO speed factor,
        // so the source window must shrink by exactly the timeline µs removed.
        val timelineOffset = splitAt - timelineStart
        val sourceOffset = if (clip is VideoClip || clip is app.clipforge.core.model.project.AudioClip) {
            (timelineOffset * clip.speed).toLong()
        } else {
            timelineOffset
        }
        // M1: keep BOTH halves non-empty in source time. At low speed the rounded source
        // offset can be 0 (or reach the out-point); clamp it inside the source window.
        val sourceSpan = clip.sourceOutUs - clip.sourceInUs
        val splitSourceUs = if (sourceSpan >= 2) {
            (clip.sourceInUs + sourceOffset).coerceIn(clip.sourceInUs + 1, clip.sourceOutUs - 1)
        } else {
            clip.sourceInUs + sourceOffset
        }

        // Clip-LOCAL split offset — the partition point for every keyframe list.
        val localSplitUs = splitAt - timelineStart

        // The right half's id: deterministic base, disambiguated ONLY on collision with an
        // id that already exists in the project (same-timestamp re-splits stay stable).
        val baseId = "${clip.id}~$splitAt"
        val existingIds = allClipIds(project)
        val newRightId = rightId ?: run {
            var candidate = baseId
            while (candidate in existingIds) candidate = "$baseId~${idGen.nextStamp()}"
            candidate
        }
        rightId = newRightId

        // Cloned effect instances for the RIGHT half (fresh ids, once, reused on redo); the left
        // keeps the originals (fresh ids, never shared with the right). Partition applies to
        // BOTH: the left's originals are re-keyed to their half's window, the right's clones
        // to theirs (shifted).
        //
        // SHARED effects (B9, TrimClipCommand parity): an effect referenced by ANOTHER clip
        // too must NOT be re-keyed in place — that would move the OTHER clip's animation
        // curve to this clip's left-half window. The shared ones are cloned for BOTH
        // halves (fresh ids); the untouched original stays with its other clip(s).
        val sharedEffectIds = effectIdsOfOtherClips(project, clipId)
        val effectMap = effectIdMap
            ?: clip.effectIds
                .filter { orig -> project.effects.any { it.id == orig } }
                .associate { orig -> orig to "${orig}~$baseId-${idGen.nextStamp()}" }
                .also { effectIdMap = it }
        // Left-half ids: ORIGINAL ids for exclusively-owned effects (external references
        // stay stable), FRESH clone ids for shared ones (the original must survive intact
        // for its other referencing clips).
        val leftIdMap = leftEffectIdMap ?: effectMap.mapValues { (orig, _) ->
            if (orig in sharedEffectIds) "${orig}~left-$baseId-${idGen.nextStamp()}" else orig
        }.also { leftEffectIdMap = it }
        // Split the left-side effects into IN-PLACE replacements (exclusive effects keep
        // their original id) and NEW left clones (shared effects need a fresh id). The old
        // single list keyed both by leftId, so the shared clone never matched the original
        // effect in project.effects and was silently dropped — leaving the left half
        // pointing at a nonexistent effectId.
        val inPlaceLeft = mutableListOf<EffectInstance>()
        val leftClones = mutableListOf<EffectInstance>()
        effectMap.keys.forEach { orig ->
            val inst = project.effects.firstOrNull { it.id == orig } ?: return@forEach
            val leftId = leftIdMap.getValue(orig)
            val partitioned = inst.copy(
                id = leftId,
                keyframes = partitionKeyframes(inst.keyframes, localSplitUs, keepLeft = true),
            )
            if (leftId == orig) inPlaceLeft += partitioned else leftClones += partitioned
        }
        val clonedEffects = effectMap.mapNotNull { (orig, newId) ->
            project.effects.firstOrNull { it.id == orig }?.let { inst ->
                inst.copy(id = newId, keyframes = partitionKeyframes(inst.keyframes, localSplitUs, keepLeft = false))
            }
        }

        val left = clip.half(id = clip.id, sourceInUs = clip.sourceInUs, sourceOutUs = splitSourceUs,
            timelineStartUs = timelineStart, localSplitUs = localSplitUs, keepLeft = true,
            effectMap = leftIdMap)
        val right = clip.half(id = newRightId, sourceInUs = splitSourceUs,
            sourceOutUs = clip.sourceOutUs, timelineStartUs = splitAt, localSplitUs = localSplitUs,
            keepLeft = false, effectMap = effectMap)

        val withHalves = replaceClips(project, clipId, listOf(left, right))
        // Replace the ORIGINAL effect instances the left half references: the exclusively-
        // owned ones swap IN PLACE (same id — external references stay stable), the shared
        // ones are the fresh-id clones appended here. The right half's clones ride along.
        return if (clonedEffects.isEmpty() && inPlaceLeft.isEmpty() && leftClones.isEmpty()) {
            withHalves
        } else {
            withHalves.copy(
                effects = withHalves.effects.map { fx ->
                    inPlaceLeft.firstOrNull { it.id == fx.id } ?: fx
                } + leftClones + clonedEffects,
            )
        }
    }

    override fun undo(project: EditorProject): EditorProject {
        return project.restoreFrom(snapshot ?: return project)
    }

    /**
     * One half of the split: source window, placement, keyframe partition, cleared cut-side
     * transition, clamped fades, and (right only) remapped effect references.
     */
    private fun Clip.half(
        id: String,
        sourceInUs: Long,
        sourceOutUs: Long,
        timelineStartUs: Long,
        localSplitUs: Long,
        keepLeft: Boolean,
        effectMap: Map<String, String> = emptyMap(),
    ): Clip = when (this) {
        // M1: the kept fade on each half is clamped to THAT half's timeline duration
        // (a 2s fade-in on a 1s left half would fade the whole half, the KDoc promise).
        is VideoClip -> copy(
            id = id,
            sourceInUs = sourceInUs,
            sourceOutUs = sourceOutUs,
            timelineStartUs = timelineStartUs,
            keyframes = keyframes?.let { partitionKeyframes(it, localSplitUs, keepLeft) },
            transitionInId = if (keepLeft) transitionInId else null,
            transitionOutId = if (keepLeft) null else transitionOutId,
            effectIds = if (effectMap.isEmpty()) effectIds else effectIds.map { effectMap[it] ?: it },
        )
        is app.clipforge.core.model.project.AudioClip -> copy(
            id = id,
            sourceInUs = sourceInUs,
            sourceOutUs = sourceOutUs,
            timelineStartUs = timelineStartUs,
            volumeKeyframes = volumeKeyframes?.let { partitionKeyframes(it, localSplitUs, keepLeft) },
            transitionInId = if (keepLeft) transitionInId else null,
            transitionOutId = if (keepLeft) null else transitionOutId,
            effectIds = if (effectMap.isEmpty()) effectIds else effectIds.map { effectMap[it] ?: it },
            fadeInUs = if (keepLeft) fadeInUs.coerceAtMost(localSplitUs.coerceAtLeast(0L)) else 0L,
            fadeOutUs = if (keepLeft) 0L else fadeOutUs.coerceAtMost(halfDurationUs(localSplitUs)),
        )
        is app.clipforge.core.model.project.TextClip -> copy(
            id = id,
            sourceInUs = sourceInUs,
            sourceOutUs = sourceOutUs,
            timelineStartUs = timelineStartUs,
            transitionInId = if (keepLeft) transitionInId else null,
            transitionOutId = if (keepLeft) null else transitionOutId,
            effectIds = if (effectMap.isEmpty()) effectIds else effectIds.map { effectMap[it] ?: it },
            fadeInUs = if (keepLeft) fadeInUs.coerceAtMost(localSplitUs.coerceAtLeast(0L)) else 0L,
            fadeOutUs = if (keepLeft) 0L else fadeOutUs.coerceAtMost(halfDurationUs(localSplitUs)),
        )
        is app.clipforge.core.model.project.OverlayClip -> copy(
            id = id,
            sourceInUs = sourceInUs,
            sourceOutUs = sourceOutUs,
            timelineStartUs = timelineStartUs,
            keyframes = keyframes?.let { partitionKeyframes(it, localSplitUs, keepLeft) },
            transitionInId = if (keepLeft) transitionInId else null,
            transitionOutId = if (keepLeft) null else transitionOutId,
            effectIds = if (effectMap.isEmpty()) effectIds else effectIds.map { effectMap[it] ?: it },
        )
        else -> this
    }

    /** Right-half timeline duration after a cut at [localSplitUs] (speed-aware, ≥ 0). */
    private fun Clip.halfDurationUs(localSplitUs: Long): Long {
        return (durationOnTimelineUs - localSplitUs).coerceAtLeast(0L)
    }

    companion object {
        /**
         * Keyframe partition at [localSplitUs] (clip-local): left keeps `timeUs <= localSplitUs`;
         * right keeps `timeUs >= localSplitUs` shifted by `-localSplitUs`. When the cut falls
         * BETWEEN two keyframes of a property, each half that loses curve information gets a
         * BOUNDARY keyframe with the interpolated value at the cut (shared [KeyframeBoundary]
         * math): the LEFT half ends its curve at the cut's value instead of holding the last
         * survivor's value flat; the RIGHT half STARTS at the cut's value instead of jumping
         * to the first survivor's value. A keyframe exactly AT the cut already defines the
         * boundary on both sides — no synthesis. A half whose kept list would be EMPTY keeps
         * one keyframe so its constant (clamped) segment survives as data.
         */
        fun partitionKeyframes(
            keyframes: List<Keyframe>,
            localSplitUs: Long,
            keepLeft: Boolean = true,
        ): List<Keyframe> = keyframes
            .groupBy { it.property }
            .flatMap { (property, ofProperty) ->
                val sorted = ofProperty.sortedBy { it.timeUs }
                val exactAtCut = sorted.any { it.timeUs == localSplitUs }
                if (keepLeft) {
                    val kept = sorted.filter { it.timeUs <= localSplitUs }
                    val hasPastCut = sorted.any { it.timeUs > localSplitUs }
                    when {
                        exactAtCut || !hasPastCut -> kept
                        // Nothing kept (the whole curve starts after the cut): one keyframe at
                        // t=0 holds the CLAMPED value the original showed from its start
                        // (sampled at the curve's first keyframe; placed at t=0).
                        kept.isEmpty() -> listOf(
                            KeyframeBoundary.keyframeAt(
                                property, placeAtUs = 0L,
                                sampleAtUs = sorted.first().timeUs, sorted,
                            ),
                        )
                        // Cut mid-curve: end the left half AT the cut's interpolated value
                        // (the left half keeps the ORIGINAL axis, so place == sample time).
                        else -> kept + KeyframeBoundary.keyframeAt(property, localSplitUs, sorted)
                    }
                } else {
                    val kept = sorted
                        .filter { it.timeUs >= localSplitUs }
                        .map { it.copy(timeUs = it.timeUs - localSplitUs) }
                    val hasBeforeCut = sorted.any { it.timeUs < localSplitUs }
                    if (exactAtCut || !hasBeforeCut) {
                        kept
                    } else {
                        // Start the right half AT the cut's value: sampled at the CUT time on
                        // the ORIGINAL axis, PLACED at the right half's t=0 (its axis is
                        // re-based by -localSplitUs). The old single-arg call sampled at 0
                        // and started the half at the ORIGINAL's start value.
                        listOf(
                            KeyframeBoundary.keyframeAt(
                                property, placeAtUs = 0L, sampleAtUs = localSplitUs, sorted,
                            ),
                        ) + kept
                    }
                }
            }
            .sortedBy { it.timeUs }

        fun findClip(project: EditorProject, clipId: String): Clip? =
            sequenceOf(
                project.timeline.videoTracks.flatMap { it.clips },
                project.timeline.audioTracks.flatMap { it.clips },
                project.timeline.textTracks.flatMap { it.clips },
                project.timeline.subtitleTracks.flatMap { it.clips },
                project.timeline.overlayTracks.flatMap { it.clips },
            ).flatten().firstOrNull { it.id == clipId }

        private fun allClipIds(project: EditorProject): Set<String> =
            sequenceOf(
                project.timeline.videoTracks.flatMap { it.clips },
                project.timeline.audioTracks.flatMap { it.clips },
                project.timeline.textTracks.flatMap { it.clips },
                project.timeline.subtitleTracks.flatMap { it.clips },
                project.timeline.overlayTracks.flatMap { it.clips },
            ).flatten().map { it.id }.toSet()

        /**
         * Every effect id referenced by any clip EXCEPT [exceptClipId] (the shared-effect
         * test — TrimClipCommand's twin): the split must not move another clip's animation.
         */
        private fun effectIdsOfOtherClips(project: EditorProject, exceptClipId: String): Set<String> =
            sequenceOf(
                project.timeline.videoTracks.flatMap { it.clips },
                project.timeline.audioTracks.flatMap { it.clips },
                project.timeline.textTracks.flatMap { it.clips },
                project.timeline.subtitleTracks.flatMap { it.clips },
                project.timeline.overlayTracks.flatMap { it.clips },
            ).flatten()
                .filter { it.id != exceptClipId }
                .flatMap { it.effectIds }
                .toSet()

        fun replaceClips(project: EditorProject, removedId: String, replacements: List<Clip>): EditorProject {
            return project.copy(timeline = project.timeline.copy(
                videoTracks = project.timeline.videoTracks.map { t ->
                    t.copy(clips = t.clips.flatMap { c -> if (c.id == removedId) replacements.filterIsInstance<VideoClip>() else listOf(c) })
                },
                audioTracks = project.timeline.audioTracks.map { t ->
                    t.copy(clips = t.clips.flatMap { c -> if (c.id == removedId) replacements.filterIsInstance<app.clipforge.core.model.project.AudioClip>() else listOf(c) })
                },
                textTracks = project.timeline.textTracks.map { t ->
                    t.copy(clips = t.clips.flatMap { c -> if (c.id == removedId) replacements.filterIsInstance<app.clipforge.core.model.project.TextClip>() else listOf(c) })
                },
                subtitleTracks = project.timeline.subtitleTracks.map { t ->
                    t.copy(clips = t.clips.flatMap { c -> if (c.id == removedId) replacements.filterIsInstance<app.clipforge.core.model.project.TextClip>() else listOf(c) })
                },
                overlayTracks = project.timeline.overlayTracks.map { t ->
                    t.copy(clips = t.clips.flatMap { c -> if (c.id == removedId) replacements.filterIsInstance<app.clipforge.core.model.project.OverlayClip>() else listOf(c) })
                },
            ))
        }
    }
}

/**
 * Deletes a clip and shifts later clips left (ripple) — across ALL tracks (documented
 * cross-track behaviour, mirroring ShiftClipsRightCommand): clips on other tracks keep their
 * sync relative to the ripple.
 *
 * LOCKED/HIDDEN TRACK POLICY (shared with CloseGapCommand and ShiftClipsRightCommand): clips
 * on a locked or hidden track are NEVER shifted — the lane is protected from ripple edits, so
 * its clips keep their absolute timeline positions (the common NLE convention: locking a lane
 * pins its content in time). The DELETED clip itself is still refused upstream by
 * TrackLockGate (its own track gates the command); only the ripple's side effect skips
 * protected lanes. Undo restores the exact pre-delete snapshot on every lane.
 */
data class RippleDeleteClipCommand(val clipId: String) : EditingCommand {

    override val description = "ripple delete clip $clipId"
    private var snapshot: EditorProject? = null

    override fun execute(project: EditorProject): EditorProject {
        snapshot = project
        val clip = SplitClipCommand.findClip(project, clipId) ?: return project
        val removed = clip
        // Ripple semantic (BUG 1/2 of the review): only clips that start at or AFTER the END of the
        // removed clip are shifted, by exactly the removed duration (same convention as
        // ShiftClipsRightCommand).
        val removedEnd = removed.timelineStartUs + removed.durationOnTimelineUs
        // Locked/hidden lanes do not ripple (see KDoc): their clips keep their positions.
        fun <T : app.clipforge.core.model.project.Track> List<T>.rippledTracks(ripple: (T) -> T): List<T> =
            map { t -> if (TrackLockGate.trackBlocksClipEdits(t)) t else ripple(t) }
        fun <T : Clip> List<T>.rippled(keep: (T) -> T): List<T> =
            filter { it.id != clipId }.map { c ->
                if (c.timelineStartUs >= removedEnd) keep(c) else c
            }
        return project.copy(timeline = project.timeline.copy(
            videoTracks = project.timeline.videoTracks.rippledTracks { t ->
                t.copy(clips = t.clips.rippled { c ->
                    c.copy(timelineStartUs = (c.timelineStartUs - removed.durationOnTimelineUs).coerceAtLeast(0))
                })
            },
            audioTracks = project.timeline.audioTracks.rippledTracks { t ->
                t.copy(clips = t.clips.rippled { c ->
                    c.copy(timelineStartUs = (c.timelineStartUs - removed.durationOnTimelineUs).coerceAtLeast(0))
                })
            },
            textTracks = project.timeline.textTracks.rippledTracks { t ->
                t.copy(clips = t.clips.rippled { c ->
                    c.copy(timelineStartUs = (c.timelineStartUs - removed.durationOnTimelineUs).coerceAtLeast(0))
                })
            },
            subtitleTracks = project.timeline.subtitleTracks.rippledTracks { t ->
                t.copy(clips = t.clips.rippled { c ->
                    c.copy(timelineStartUs = (c.timelineStartUs - removed.durationOnTimelineUs).coerceAtLeast(0))
                })
            },
            overlayTracks = project.timeline.overlayTracks.rippledTracks { t ->
                t.copy(clips = t.clips.rippled { c ->
                    c.copy(timelineStartUs = (c.timelineStartUs - removed.durationOnTimelineUs).coerceAtLeast(0))
                })
            },
        )).withoutOrphanEffects().withoutOrphanTransitions()
    }

    override fun undo(project: EditorProject): EditorProject {
        return project.restoreFrom(snapshot ?: return project)
    }

}

/** Moves a clip on the timeline (drag). Coalesced into one undo entry. */
data class MoveClipCommand(
    val clipId: String,
    val newTimelineStartUs: Long,
    override val coalesceKey: String = "move-$clipId",
) : EditingCommand {

    override val description = "move clip $clipId"

    private var previousStart: Long? = null

    override fun execute(project: EditorProject): EditorProject {
        val clip = SplitClipCommand.findClip(project, clipId) ?: return project
        previousStart = clip.timelineStartUs
        val newStart = newTimelineStartUs.coerceAtLeast(0)
        fun <T : Clip> List<T>.moved(keep: (T) -> T): List<T> = map { c ->
            if (c.id == clipId) keep(c) else c
        }
        return project.copy(timeline = project.timeline.copy(
            videoTracks = project.timeline.videoTracks.map { t ->
                t.copy(clips = t.clips.moved { it.copy(timelineStartUs = newStart) })
            },
            audioTracks = project.timeline.audioTracks.map { t ->
                t.copy(clips = t.clips.moved { it.copy(timelineStartUs = newStart) })
            },
            textTracks = project.timeline.textTracks.map { t ->
                t.copy(clips = t.clips.moved { it.copy(timelineStartUs = newStart) })
            },
            subtitleTracks = project.timeline.subtitleTracks.map { t ->
                t.copy(clips = t.clips.moved { it.copy(timelineStartUs = newStart) })
            },
            overlayTracks = project.timeline.overlayTracks.map { t ->
                t.copy(clips = t.clips.moved { it.copy(timelineStartUs = newStart) })
            },
        ))
    }

    override fun undo(project: EditorProject): EditorProject {
        val old = previousStart ?: return project
        val restore = MoveClipCommand(clipId, old)
        return restore.execute(project)
    }
}

/** Sets clip speed 0.25x–4x (with optional audio mute). */
data class SetClipSpeedCommand(
    val clipId: String,
    val speed: Double,
    val muteAudio: Boolean? = null,
    /** Opt-in per-frame coalescing (e.g. "speed-$clipId"); null = one undo entry per command. */
    override val coalesceKey: String? = null,
) : EditingCommand {

    override val description = "speed $speed on clip $clipId"

    private var previousSpeed: Double? = null
    private var previousMute: Boolean? = null
    private var previousVideoVolume: Double? = null
    private var sawVideoClip = false

    override fun execute(project: EditorProject): EditorProject {
        // A non-finite request (a corrupt slider state, a NaN from a division) is refused, not
        // clamped: coerceIn keeps NaN, and a NaN speed gives the clip a zero timeline duration.
        if (!speed.isFinite()) return project
        val clamped = speed.coerceIn(MIN_SPEED, MAX_SPEED)
        val clip = SplitClipCommand.findClip(project, clipId) ?: return project
        previousSpeed = clip.speed
        // Record the pre-edit audio state so undo is a true inverse: without
        // this, undoing a "2x + mute" left the clip muted forever.
        if (clip is VideoClip) {
            sawVideoClip = true
            previousVideoVolume = clip.volume
            previousMute = clip.volume == 0.0
        } else if (clip is app.clipforge.core.model.project.AudioClip) {
            sawVideoClip = false
            previousMute = clip.muted
        }
        return project.copy(timeline = project.timeline.copy(
            videoTracks = project.timeline.videoTracks.map { t ->
                t.copy(clips = t.clips.map { c ->
                    if (c.id == clipId) c.copy(
                        speed = clamped,
                        volume = when {
                            muteAudio == true -> 0.0
                            muteAudio == false -> 1.0
                            else -> c.volume
                        },
                    ) else c
                })
            },
            audioTracks = project.timeline.audioTracks.map { t ->
                t.copy(clips = t.clips.map { c ->
                    if (c.id == clipId) c
                        .copy(speed = clamped, muted = muteAudio ?: c.muted)
                    else c
                })
            },
        ))
    }

    override fun undo(project: EditorProject): EditorProject {
        val old = previousSpeed ?: return project
        // Restore the recorded pre-edit audio state directly instead of re-executing with it
        // (re-executing would re-apply the mute logic and could not restore a null video volume =
        // "follow video").
        val clamped = old.coerceIn(MIN_SPEED, MAX_SPEED)
        return project.copy(timeline = project.timeline.copy(
            videoTracks = project.timeline.videoTracks.map { t ->
                t.copy(clips = t.clips.map { c ->
                    if (c.id == clipId) c.copy(
                        speed = clamped,
                        volume = if (sawVideoClip) previousVideoVolume else c.volume,
                    ) else c
                })
            },
            audioTracks = project.timeline.audioTracks.map { t ->
                t.copy(clips = t.clips.map { c ->
                    if (c.id == clipId) {
                        c.copy(speed = clamped, muted = previousMute ?: c.muted)
                    } else c
                })
            },
        ))
    }

    companion object {
        const val MIN_SPEED = 0.25
        const val MAX_SPEED = 4.0
    }
}

/** Changes the canvas (aspect/size) without touching source files. */
data class SetCanvasCommand(
    val aspectRatio: Canvas.AspectRatio,
    val base: Int = 1080,
) : EditingCommand {

    override val description = "canvas ${aspectRatio.label}"

    private var previous: Canvas? = null
    private var previousChosen: Boolean = false

    override fun execute(project: EditorProject): EditorProject {
        previous = project.canvas
        previousChosen = project.canvasChosen
        return project.copy(canvas = Canvas.from(aspectRatio, base), canvasChosen = true)
    }

    override fun undo(project: EditorProject): EditorProject =
        previous?.let { project.copy(canvas = it, canvasChosen = previousChosen) } ?: project
}

/** Sets an exact canvas size (e.g. taken from the first image/video of a new project). */
data class SetCanvasSizeCommand(
    val width: Int,
    val height: Int,
) : EditingCommand {

    override val description = "canvas ${width}x${height}"

    private var previous: Canvas? = null
    private var previousChosen: Boolean = false

    override fun execute(project: EditorProject): EditorProject {
        previous = project.canvas
        previousChosen = project.canvasChosen
        val w = width.coerceAtLeast(2) and 1.inv()    // even sizes: encoders need them
        val h = height.coerceAtLeast(2) and 1.inv()
        return project.copy(
            canvas = project.canvas.copy(aspectRatio = Canvas.AspectRatio.CUSTOM, width = w, height = h),
            canvasChosen = true,
        )
    }

    override fun undo(project: EditorProject): EditorProject =
        previous?.let { project.copy(canvas = it, canvasChosen = previousChosen) } ?: project
}

/**
 * Sets the canvas background color (redesign Canvas.backgroundHex was rendered by the engine
 * since P1 but had no UI).
 */
data class SetCanvasBackgroundCommand(
    val backgroundHex: String,
) : EditingCommand {

    override val description = "canvas background $backgroundHex"

    private var previous: Canvas? = null

    override fun execute(project: EditorProject): EditorProject {
        if (!backgroundHex.matches(Regex("^#([0-9a-fA-F]{6}|[0-9a-fA-F]{8})$"))) return project
        previous = project.canvas
        return project.copy(
            canvas = project.canvas.copy(backgroundHex = backgroundHex.uppercase()),
        )
    }

    override fun undo(project: EditorProject): EditorProject =
        previous?.let { project.copy(canvas = it) } ?: project
}
