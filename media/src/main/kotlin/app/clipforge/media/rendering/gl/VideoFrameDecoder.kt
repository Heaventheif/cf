package app.clipforge.media.rendering.gl

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import app.clipforge.media.probe.frameRateDoubleOr
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

/**
 * VideoFrameDecoder: frame-stepped decode of one video source into the orchestrator's OES
 * surface.
 */
internal class VideoFrameDecoder(
    private val context: android.content.Context,
    private val uri: String,
    private val outputSurface: android.view.Surface,
    private val startUs: Long = 0L,
    private val endUs: Long = Long.MAX_VALUE,
) {

    /**
     * PARITY FRAME SELECTION (step 4 of the preview-parity round): render frames through the
     * SAME nearest-frame window rule the preview uses ([FreezeFrameRule.decide] /
     * FrameSelector: pts <= target + half frame) instead of the old pts >= target. The old
     * rule picked a frame up to half a frame LATE, so every GL export contained different
     * frames than the preview showed.
     *
     * The selection logic lives in the pure [ParityFrameSelector] (held-candidate +
     * one-frame-lookahead + PENDING past-window frame; at most 2 output buffers held) and is
     * covered by ParityFrameSelectorTest. The pending-buffer lifecycle bug (the overshoot
     * frame's MediaCodec buffer was released unrendered, then "rendered" again on the next
     * call) is FIXED — pendingBufferIndex is separate from heldBufferIndex and takePending's
     * RENDER path releases its own buffer.
     *
     * Phase 3.2: GRADUATED to ON. Before a STORED RELEASE, run the device-parity checklist
     * (documents/DEVICE_PARITY_CHECKLIST.md — scenes (g) rotated keyframes, (h) NTSC,
     * reordered effects) on TWO devices; see documents/REPORT.md (Unverified items).
     */
    internal companion object {
        const val PARITY_FRAME_SELECTION = true

        private const val MAX_FEEDS_PER_TURN = 4

        /** ~1s of empty 10ms dequeues before declaring the decoder stalled. */
        private const val MAX_STALL_SPINS = 100

        /**
         * The PURE render decision for a decoded frame at [ptsUs] against the wanted
         * [targetUs]: TRUE while the pts stays inside the nearest-frame window
         * ([FreezeFrameRule.halfWindowUs] of the source's frame duration) — the exact rule
         * the preview's FrameSelector applies (Hold ⇒ this frame is the current candidate).
         */
        fun shouldRenderFrame(ptsUs: Long, targetUs: Long, halfWindowUs: Long): Boolean =
            FreezeFrameRule.decide(ptsUs, targetUs, halfWindowUs) == FreezeFrameRule.Action.Hold
    }

    private val extractor = MediaExtractor()

    /**
     * The active codec. @Volatile: [release] nulls it from OTHER threads (the export
     * runner's cancellation path) while the decode loop reads it here — a stale
     * non-volatile read could keep using a released codec.
     */
    @Volatile private var codec: MediaCodec? = null
    /** pts of the frame currently on the surface (-1 = none yet / just flushed). */
    private var lastRenderedPtsUs = -1L
    private var lastRequestedUs = -1L
    private var format: MediaFormat? = null
    private val started = AtomicBoolean(false)
    /** EOS fed flag (reset on seek-back flush). */
    private var fedEos = false

    /**
     * Output EOS reached and drained. Every later FORWARD target (a 24 fps clip inside a 30 fps
     * timeline, an out-point past the last frame) used to re-enter the loop with nothing to
     * decode and spin MAX_STALL_SPINS x 10 ms before returning false — once per remaining frame.
     * Now the last frame on the surface is reused at once; a backward seek clears the latch.
     */
    @Volatile private var outputEos = false
    /** Cached half-frame window for [PARITY_FRAME_SELECTION] (computed lazily from the format). */
    private var cachedHalfWindowUs: Long = -1L
    /** WP4 pure selection state machine for the [PARITY_FRAME_SELECTION] path. */
    private var paritySelector: ParityFrameSelector? = null
    /** Output buffer index of the state machine's held candidate (parity path only). */
    private var heldBufferIndex: Int? = null
    /**
     * Output buffer index of the state machine's PENDING past-window frame (parity path
     * only). SEPARATE from [heldBufferIndex]: the selector stores an overshoot frame in
     * pendingPtsUs and hands it back at the NEXT renderFrameAt via takePending — its codec
     * buffer must stay UNRELEASED until then (the old code released it with render=false
     * and then "rendered" an already-freed buffer, or returned rendered=true with nothing
     * on the surface at all).
     */
    private var pendingBufferIndex: Int? = null

    /**
     * The preview's half-frame tolerance for the current source: [FreezeFrameRule.halfWindowUs]
     * of the track's frame duration (fps via the shared frameRateDoubleOr helper —
     * int-then-float like MediaProber, clamped to the same 1..240 range the preview decoder
     * uses).
     */
    private fun halfWindowUs(): Long {
        if (cachedHalfWindowUs >= 0) return cachedHalfWindowUs
        // frameRateDoubleOr reads the key int-then-float: KEY_FRAME_RATE is stored as a
        // FLOAT by many encoders (23.976, 59.94) — the old inline getInteger threw
        // ClassCastException inside runCatching and silently fell back to 30, never
        // reaching getFloat.
        val fps = (format?.frameRateDoubleOr(default = 30.0) ?: 30.0)
            .roundToInt()
            .coerceIn(1, 240)
        cachedHalfWindowUs = FreezeFrameRule.halfWindowUs(FreezeFrameRule.frameDurationUs(fps))
        return cachedHalfWindowUs
    }

    fun prepare(): Boolean {
        if (started.get()) return true
        return runCatching {
            extractor.setDataSource(context, android.net.Uri.parse(uri), null)
            val track = (0 until extractor.trackCount).firstOrNull { i ->
                extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            } ?: return false
            extractor.selectTrack(track)
            if (startUs > 0) extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val fmt = extractor.getTrackFormat(track)
            format = fmt
            val mime = fmt.getString(MediaFormat.KEY_MIME)!!
            codec = MediaCodec.createDecoderByType(mime).also {
                it.configure(fmt, outputSurface, null, 0)
                it.start()
            }
            started.set(true)
            true
        }.getOrDefault(false)
    }

    /**
     * Renders the source frame for [sourceUs] onto the output surface.
     * @return true ONLY when a NEW frame was sent to the surface. False means "nothing new":
     *   the frame already shown still applies (see [FrameStepPolicy]), the request is outside
     *   the clip, the source ended, the decode budget was exhausted, or the caller cancelled.
     */
    fun renderFrameAt(sourceUs: Long, isCancelled: () -> Boolean = { false }): Boolean {
        val c = codec ?: return false
        if (sourceUs < startUs || sourceUs > endUs) return false
        when (FrameStepPolicy.decide(sourceUs, lastRequestedUs, lastRenderedPtsUs)) {
            FrameStepPolicy.Action.REUSE -> {
                lastRequestedUs = sourceUs
                return false
            }
            FrameStepPolicy.Action.SEEK_BACK -> {
                // A real backward request needs extractor.seekTo + codec FLUSH —
                // without the flush the decoder keeps pre-seek state.
                extractor.seekTo(sourceUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                c.flush()
                fedEos = false
                outputEos = false
                lastRenderedPtsUs = -1L
                paritySelector?.reset()
                heldBufferIndex = null   // flush invalidates all output buffer indices
                pendingBufferIndex = null
            }
            FrameStepPolicy.Action.DECODE_FORWARD -> Unit
        }
        // Past the end of the source: nothing is left to decode, the surface keeps the last frame.
        if (outputEos) return false
        lastRequestedUs = sourceUs

        var rendered = false
        val info = MediaCodec.BufferInfo()
        var stallSpins = 0
        // PARITY_FRAME_SELECTION: decode until the window closes — the newest in-window
        // frame is held (unreleased) until the first PAST-window frame (or EOS) proves it
        // final; that past-window frame is kept PENDING for the NEXT call (never released,
        // never lost — the old loop dropped it, freezing same-rate content one frame ahead).
        // The OLD rule (flag off) exits after the first frame with pts >= target, verbatim.
        var reachedWindowEnd = false
        val selector = if (PARITY_FRAME_SELECTION) {
            paritySelector ?: ParityFrameSelector(halfWindowUs()).also { paritySelector = it }
        } else null
        if (selector != null) {
            // A frame carried over from the previous call is considered FIRST. Its codec
            // buffer is pendingBufferIndex — every decision below must dispose of it.
            val first = selector.takePending(sourceUs)
            when {
                first.windowClosed && first.action == ParityFrameSelector.FrameAction.RENDER -> {
                    // The carried-over frame itself is the nearest one — render ITS buffer
                    // (the old code returned true WITHOUT touching any buffer).
                    val pendingBuf = pendingBufferIndex
                    pendingBufferIndex = null
                    if (pendingBuf != null) {
                        c.releaseOutputBuffer(pendingBuf, true)
                    }
                    lastRenderedPtsUs = first.renderedPtsUs ?: -1L
                    return true
                }
                first.windowClosed -> {
                    // PENDING_NEXT: the carried-over frame stays pending for a LATER call
                    // (the surface frame is still the nearest one) — buffer stays unreleased.
                    return false
                }
                first.action == ParityFrameSelector.FrameAction.HOLD -> {
                    // The carried-over frame is THIS call's held candidate: move its buffer.
                    heldBufferIndex?.let { c.releaseOutputBuffer(it, false) }
                    heldBufferIndex = pendingBufferIndex
                    pendingBufferIndex = null
                }
                else -> {
                    // DROP (pre-window): the carried-over frame is obsolete — release it
                    // and decode forward.
                    pendingBufferIndex?.let { c.releaseOutputBuffer(it, false) }
                    pendingBufferIndex = null
                }
            }
        }
        while (!reachedWindowEnd) {
            if (isCancelled()) return false
            // Feed input until we reach the target.
            var feeds = 0
            while (!fedEos && feeds < MAX_FEEDS_PER_TURN) {
                val inIdx = c.dequeueInputBuffer(if (feeds == 0) 2_000 else 0)
                if (inIdx < 0) break
                val inBuf = c.getInputBuffer(inIdx)!!
                val n = extractor.readSampleData(inBuf, 0)
                if (n < 0) {
                    c.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    fedEos = true
                } else {
                    val pts = extractor.sampleTime
                    c.queueInputBuffer(inIdx, 0, n, pts, 0)
                    extractor.advance()
                }
                feeds++
            }
            when (val out = c.dequeueOutputBuffer(info, 10_000)) {
                MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    stallSpins++
                    // Bounded wait: after MAX_STALL_SPINS consecutive empty dequeues the decoder is stuck (error
                    // state, corrupt stream) — give up on this frame rather than hanging the export forever.
                    // fedEos means the EOS INPUT buffer was queued — NOT that output is finished.
                    if (stallSpins >= MAX_STALL_SPINS) {
                        // Give up on this frame — release the stale held candidate too (it
                        // belonged to THIS call's window; a future call re-evaluates from
                        // the pending buffer, which stays valid for takePending). The
                        // selector's hold must be dropped too: leaving heldPtsUs behind made
                        // the next call return RENDER(oldHeldPts) with no held buffer, then
                        // render an overshoot frame under the wrong pts.
                        heldBufferIndex?.let { c.releaseOutputBuffer(it, false) }
                        heldBufferIndex = null
                        selector?.abandonHeld()
                        return false
                    }
                }
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> Unit
                else -> if (out >= 0) {
                    stallSpins = 0
                    val isEos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    // EMPTY output buffers (info.size <= 0) are not frames — an empty
                    // EOS buffer with an in-window pts fed the selector REPLACED the real
                    // held candidate and later "rendered" an empty buffer (the same
                    // FreezeFrameExtractor defect). Release empties with render=false;
                    // an empty EOS breaks with any held candidate PRESERVED.
                    if (info.size <= 0) {
                        c.releaseOutputBuffer(out, false)
                        if (isEos) {
                            val held = heldBufferIndex
                            if (held != null) {
                                // Empty EOS buffer with a held candidate: the candidate is
                                // the LAST real frame — render it now. The old code returned
                                // false and left it unreleased; every later call then spun
                                // ~1s to the stall timeout and the frame was never shown.
                                heldBufferIndex = null
                                pendingBufferIndex?.let { c.releaseOutputBuffer(it, false) }
                                pendingBufferIndex = null
                                c.releaseOutputBuffer(held, true)
                                lastRenderedPtsUs = selector?.finishHeld() ?: lastRenderedPtsUs
                                rendered = true
                                reachedWindowEnd = true
                                outputEos = true
                            } else if (pendingBufferIndex != null) {
                                // A pending frame survives for the next call's takePending.
                                return false
                            } else {
                                reachedWindowEnd = true
                                outputEos = true
                            }
                        }
                    } else if (PARITY_FRAME_SELECTION) {
                        // The pure state machine decides; the decoder only executes, keeping
                        // at most 2 output buffers (held candidate + pending) unreleased.
                        // Frames before the window (pre-roll) and obsolete candidates are
                        // released with render=false — no GPU work.
                        val isEosFlag =
                            info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        val d = selector!!.onFrame(info.presentationTimeUs, sourceUs, isEosFlag)
                        when (d.action) {
                            ParityFrameSelector.FrameAction.HOLD -> {
                                // The new candidate: replace (release) any previous hold.
                                heldBufferIndex?.let { c.releaseOutputBuffer(it, false) }
                                heldBufferIndex = out
                            }
                            ParityFrameSelector.FrameAction.DROP ->
                                c.releaseOutputBuffer(out, false)
                            ParityFrameSelector.FrameAction.PENDING_NEXT -> {
                                // Past-window frame with nothing held: kept for the NEXT
                                // call — its buffer stays UNRELEASED in pendingBufferIndex.
                                pendingBufferIndex?.let { c.releaseOutputBuffer(it, false) }
                                pendingBufferIndex = out
                            }
                            ParityFrameSelector.FrameAction.RENDER -> {
                                if (d.renderedPtsUs == info.presentationTimeUs) {
                                    heldBufferIndex?.let { c.releaseOutputBuffer(it, false) }
                                    c.releaseOutputBuffer(out, true)
                                } else {
                                    // Render the HELD candidate's buffer; the current
                                    // (overshoot) frame becomes the NEXT call's pending —
                                    // its buffer must stay UNRELEASED (the old code released
                                    // it, then "rendered" the freed buffer on the next call).
                                    val held = heldBufferIndex
                                    if (held != null) {
                                        c.releaseOutputBuffer(held, true)
                                        if (isEosFlag) {
                                            // The selector never stores pendingPtsUs at EOS
                                            // (its window is closed for good) — parking this
                                            // buffer in pendingBufferIndex would leak it
                                            // unreleased forever. Release it now.
                                            c.releaseOutputBuffer(out, false)
                                        } else {
                                            pendingBufferIndex = out
                                        }
                                    } else {
                                        c.releaseOutputBuffer(out, true)
                                    }
                                }
                                heldBufferIndex = null
                                lastRenderedPtsUs = d.renderedPtsUs!!
                                rendered = true
                            }
                        }
                        if (d.windowClosed) reachedWindowEnd = true
                    } else {
                        // The OLD rule (pts >= target) — kept verbatim for the revert path.
                        val doRender = info.presentationTimeUs >= sourceUs ||
                            (isEos && lastRenderedPtsUs < 0)
                        c.releaseOutputBuffer(out, doRender)
                        if (doRender) {
                            lastRenderedPtsUs = info.presentationTimeUs
                            rendered = true
                            reachedWindowEnd = true   // old rule: stop after the first rendered frame
                        } else if (isEos) {
                            return false
                        }
                    }
                }
            }
        }
        return rendered
    }

    fun release() {
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        codec = null
        paritySelector?.reset()
        heldBufferIndex = null
        pendingBufferIndex = null
        runCatching { extractor.release() }
        started.set(false)
    }
}
