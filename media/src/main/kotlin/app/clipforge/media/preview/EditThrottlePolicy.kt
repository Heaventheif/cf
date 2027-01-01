package app.clipforge.media.preview

import app.clipforge.media.preview.core.TransportMachine

/**
 * ANR fix companion — the edit-time THROTTLE DECISION as a pure, unit-tested function: the
 * cap applies only to plain edit re-renders. PLAYBACK PRIMING (Starting — the first frame
 * after play) and SEEKING (a seek settle) are latency-critical: throttling them delayed the
 * first frame of playback right after an edit by up to one cap period (100 ms at the 10 fps
 * edit cap) and stretched seek settles. Scrubbing was already exempt (finger-driven, bounded
 * by the gesture itself). Live TransientOverride drags are exempt for the same reason: they
 * are finger-driven, cheap GL redraws on already-decoded textures (no setProject rebuild,
 * no decoder seek) — the 12 fps edit cap made them stutter visibly behind the finger.
 */
internal fun editThrottleApplies(
    state: TransportMachine.State,
    scrubbing: Boolean,
    transientOverride: Boolean = false,
): Boolean = when (state) {
    is TransportMachine.State.Starting, is TransportMachine.State.Seeking, is TransportMachine.State.Playing -> false
    else -> !scrubbing && !transientOverride
}
