package app.clipforge.media.preview

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.view.Surface
import app.clipforge.media.preview.core.ClipSpec
import app.clipforge.media.preview.core.FrameSelector
import app.clipforge.media.preview.core.SeekCoalescer
import app.clipforge.media.preview.core.SeekPolicy
import app.clipforge.media.probe.frameRateDoubleOr
import java.util.ArrayDeque

/**
 * PreviewVideoDecoder — one hardware decoder feeding ONE OES surface. ASYNC MediaCodec on its
 * own thread. Opening (extractor + codec configure) never runs on the render thread, so a clip
 * becoming visible no longer freezes playback.
 */
internal class PreviewVideoDecoder(
    private val context: Context,
    private var clip: ClipSpec,
    private val outputSurface: Surface,
    private val onFailure: (String) -> Unit,
) {
    sealed interface FrameResult {
        /** A new frame was released to the surface; latch it, then use [ptsUs]. */
        data class Shown(val ptsUs: Long, val lagUs: Long) : FrameResult
        /** What is on screen is already right. */
        data object Hold : FrameResult
        /** Nothing suitable decoded yet. */
        data object Waiting : FrameResult
    }

    private class Held(val index: Int, val ptsUs: Long, val epoch: Int)

    private val thread = HandlerThread("cf-vdec-${clip.id}", Process.THREAD_PRIORITY_URGENT_DISPLAY).also { it.start() }
    private val handler = Handler(thread.looper)
    private val lock = Any()

    // decoder-thread state
    private var extractor: MediaExtractor? = null
    private var codec: MediaCodec? = null
    private val freeInputs = ArrayDeque<Int>()
    // Written under [lock] from the codec callbacks and the handler thread; read unlocked, so volatile.
    @Volatile private var inputEos = false
    /** >0 while a flush is in progress: every callback processed meanwhile belongs to the pre-flush era (Media3 pattern). */
    private var flushPending = 0
    private var feedLimitUs = clip.sourceOutUs + FEED_MARGIN_US
    @Volatile private var discardBeforeUs = Long.MIN_VALUE

    // shared state (lock)
    private val held = ArrayDeque<Held>()
    private var epoch = 0
    @Volatile var frameDurUs: Long = 33_333L
        private set
    @Volatile var isOpen = false
        private set
    /** True from flushSeek() until the flush marker ran: no frame may be shown meanwhile. */
    @Volatile private var flushInFlight = false
    @Volatile var failed = false
        private set
    @Volatile private var released = false

    // render-thread state
    private var renderedPtsUs = -1L
    @Volatile private var frontierPtsUs = -1L
    @Volatile private var seeking = false
    private val seekCoalescer = SeekCoalescer()
    @Volatile private var pendingMode = SeekPolicy.Mode.EXACT

    val clipId: String get() = clip.id

    init {
        handler.post { open() }
    }

    // open

    private fun open() {
        if (released) return
        try {
            val ex = MediaExtractor()
            extractor = ex
            ex.setDataSource(context, Uri.parse(clip.mediaKey), null)
            val track = (0 until ex.trackCount).firstOrNull {
                ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            } ?: return fail("no video track in ${clip.mediaKey}")
            ex.selectTrack(track)
            val fmt = ex.getTrackFormat(track)
            // Guarded frame-rate read: the extractor may expose KEY_FRAME_RATE as Int OR Float
            // (getInteger on a Float entry throws ClassCastException and killed the open) —
            // MediaProber's shared reader accepts both, missing → 30.
            val fps = fmt.frameRateDoubleOr().coerceIn(1.0, 240.0)
            frameDurUs = (1_000_000L / fps).toLong()
            // Low-latency + realtime priority: we want frames as soon as they are decodable.
            fmt.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
            fmt.setInteger(MediaFormat.KEY_PRIORITY, 0)
            val name = MediaCodecList(MediaCodecList.REGULAR_CODECS).findDecoderForFormat(fmt)
            val c = if (name != null) MediaCodec.createByCodecName(name)
            else MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
            c.setCallback(callback, handler)
            c.configure(fmt, outputSurface, null, 0)
            codec = c
            positionExtractor(clip.sourceInUs)
            // Decoding starts at the sync sample BEFORE the in-point: frames earlier than the clip must never be shown.
            discardBeforeUs = clip.sourceInUs - frameDurUs / 2
            c.start()
            isOpen = true
        } catch (t: Throwable) {
            fail("decoder open failed: ${t.message}")
        }
    }

    private fun positionExtractor(sourceUs: Long) {
        extractor?.seekTo(sourceUs.coerceAtLeast(0L), MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
    }

    // callbacks

    private val callback = object : MediaCodec.Callback() {
        override fun onInputBufferAvailable(mc: MediaCodec, index: Int) {
            if (mc !== codec || flushPending > 0) return      // stale: index died with the flush
            freeInputs.addLast(index)
            pumpInput()
        }

        override fun onOutputBufferAvailable(mc: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
            if (mc !== codec || flushPending > 0) return      // stale (indices are REUSED after a flush — never touch them)
            val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
            if (info.size <= 0 || info.presentationTimeUs < discardBeforeUs) {
                // Pre-roll before an EXACT seek target (or a flag-only EOS buffer): never shown.
                runCatching { mc.releaseOutputBuffer(index, false) }
                if (eos) synchronized(lock) { inputEos = true }
                pumpInput()
                return
            }
            synchronized(lock) {
                held.addLast(Held(index, info.presentationTimeUs, epoch))
                if (info.presentationTimeUs > frontierPtsUs) frontierPtsUs = info.presentationTimeUs
            }
            seeking = false
        }

        override fun onOutputFormatChanged(mc: MediaCodec, format: MediaFormat) = Unit

        override fun onError(mc: MediaCodec, e: MediaCodec.CodecException) {
            if (mc !== codec) return       // a codec this decoder already replaced or released
            fail("codec error ${e.errorCode} transient=${e.isTransient} recoverable=${e.isRecoverable}: ${e.message}")
        }
    }

    /** Feeds queued input buffers while the held-frame budget allows it (backpressure). */
    private fun pumpInput() {
        val c = codec ?: return
        val ex = extractor ?: return
        while (freeInputs.isNotEmpty() && !inputEos) {
            if (synchronized(lock) { held.size } >= MAX_HELD) return          // backpressure
            val sampleTime = ex.sampleTime
            // Past the clip (plus reorder margin): stop feeding but do NOT send EOS, so a
            // handoff can keep using the same decoder. The held frames cover the clip's tail.
            if (sampleTime >= 0 && sampleTime > feedLimitUs) return
            val idx = freeInputs.removeFirst()
            try {
                // M13: a null buffer (a transient codec state right after flush/start) must NOT
                // drop the index forever — give it back and retry on the next pump.
                val buf = c.getInputBuffer(idx)
                if (buf == null) {
                    freeInputs.addFirst(idx)
                    return
                }
                val n = ex.readSampleData(buf, 0)
                if (n < 0) {
                    c.queueInputBuffer(idx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    synchronized(lock) { inputEos = true }
                } else {
                    c.queueInputBuffer(idx, 0, n, ex.sampleTime, 0)
                    ex.advance()
                }
            } catch (e: IllegalStateException) {
                return   // stale index after a flush; fresh input callbacks follow the restart
            }
        }
    }

    // render thread

    /**
     * Called once per rendered frame for the clip's wanted source time. Never blocks: it only
     * inspects the held queue and releases buffers.
     */
    fun frameFor(sourceUs: Long, mode: SeekPolicy.Mode): FrameResult {
        if (!isOpen || failed || released) return FrameResult.Waiting
        when (val a = SeekPolicy.decide(sourceUs, renderedPtsUs, frontierPtsUs, frameDurUs, mode)) {
            is SeekPolicy.Action.FlushSeek -> { flushSeek(sourceUs, a.mode); return FrameResult.Waiting }
            is SeekPolicy.Action.ContinueForward -> {
                if (flushInFlight) {
                    // A seek is ALREADY running (renderedPtsUs/frontier are -1 during the
                    // flush, so decide() cannot classify this target): NEVER drop it — a
                    // backward scrub issued mid-flush would otherwise be lost and the
                    // picture would land at the OLD target when the flush settles. Feed it
                    // to the coalescer (latest wins) and remember its mode.
                    pendingMode = mode
                    seekCoalescer.request(sourceUs)
                    return FrameResult.Waiting
                }
                // Target far ahead of the decode frontier (e.g. after a hiccup): let the decoder thread
                // discard the frames in between at decode speed instead of queuing them one by one.
                if (sourceUs - maxOf(renderedPtsUs, frontierPtsUs) > 3 * frameDurUs) discardBeforeUs = sourceUs - frameDurUs
            }
            else -> Unit
        }
        if (flushInFlight) return FrameResult.Waiting          // old frames are about to be invalidated
        if (seeking && synchronized(lock) { held.isEmpty() }) return FrameResult.Waiting

        val pts: List<Long>
        synchronized(lock) { pts = held.map { it.ptsUs } }
        return when (val r = FrameSelector.select(pts, sourceUs, frameDurUs, renderedPtsUs)) {
            is FrameSelector.Result.Hold -> {
                // Free frames that are older than what is shown, so the decoder keeps moving.
                dropOlderThan(renderedPtsUs)
                FrameResult.Hold
            }
            is FrameSelector.Result.Wait -> FrameResult.Waiting
            is FrameSelector.Result.Show -> {
                val mc = codec ?: return FrameResult.Waiting
                var shownPts = -1L
                synchronized(lock) {
                    repeat(r.dropBefore) { held.pollFirst()?.let { h -> release(mc, h, render = false) } }
                    val h = held.pollFirst()
                    if (h != null && h.epoch == epoch) { release(mc, h, render = true); shownPts = h.ptsUs }
                }
                handler.post { pumpInput() }
                if (shownPts < 0) FrameResult.Waiting
                else { renderedPtsUs = shownPts; FrameResult.Shown(shownPts, r.lagUs) }
            }
        }
    }

    /** True when a frame close to [sourceUs] is decoded and ready (start gating / pre-roll). */
    fun hasFrameNear(sourceUs: Long): Boolean {
        if (!isOpen || failed) return false
        if (renderedPtsUs >= 0 && kotlin.math.abs(sourceUs - renderedPtsUs) <= frameDurUs) return true
        return synchronized(lock) { held.any { kotlin.math.abs(it.ptsUs - sourceUs) <= frameDurUs * 2 || it.ptsUs <= sourceUs } }
    }

    private fun dropOlderThan(ptsUs: Long) {
        val mc = codec ?: return
        var droppedAny = false
        synchronized(lock) {
            while (held.isNotEmpty() && held.peekFirst()!!.ptsUs <= ptsUs) {
                release(mc, held.pollFirst()!!, render = false)
                droppedAny = true
            }
        }
        // Only wake the input pump when the release actually freed capacity — the old
        // unconditional post spammed the handler on EVERY Hold frame even when nothing
        // changed (busy-loop churn during steady playback).
        if (droppedAny) handler.post { pumpInput() }
    }

    private fun release(mc: MediaCodec, h: Held, render: Boolean) {
        if (h.epoch != epoch) return
        try { mc.releaseOutputBuffer(h.index, render) } catch (_: IllegalStateException) { /* flushed meanwhile */ }
    }

    // seek

    /**
     * Flush protocol (mirrors Media3's AsynchronousMediaCodecAdapter.flush) epoch++ and drop held
     * frames        — render thread can no longer release a dead index post a MARKER to the
     * callback thread — callbacks processed before it are pre-flush leftovers
     */
    private fun flushSeek(sourceUs: Long, mode: SeekPolicy.Mode) {
        seeking = true
        flushInFlight = true
        renderedPtsUs = -1L
        frontierPtsUs = -1L
        pendingMode = mode
        // At most ONE flush runs and ONE is remembered (latest target wins): fast backward scrubbing
        // asks for a new seek every frame; queueing them all would keep the picture moving long after
        // the finger stopped.
        seekCoalescer.request(sourceUs)?.let { runFlush(it, mode) }
    }

    private fun runFlush(targetUs: Long, mode: SeekPolicy.Mode) {
        // M13: capture the mode at request time — reading pendingMode later inside the posted
        // runnable let a second seek overwrite the first flush's mode.
        handler.post { doFlush(targetUs, mode) }
    }

    private fun doFlush(sourceUs: Long, mode: SeekPolicy.Mode) {
        val c = codec ?: run { flushInFlight = false; return }
        try {
            flushPending++
            synchronized(lock) { inputEos = false }
            // Indices died with THIS flush too: clear them at the start so nothing stale
            // survives into the new era (the marker-side clear stays for the settle).
            freeInputs.clear()
            discardBeforeUs = if (mode == SeekPolicy.Mode.EXACT) sourceUs - frameDurUs / 2 else Long.MIN_VALUE
            positionExtractor(sourceUs)
            c.flush()
            synchronized(lock) { epoch++; held.clear() }
            handler.post {
                flushPending--
                // The coalesced hand-off happens HERE, in the marker — not when doFlush
                // returns: a target requested while this flush ran is still in `pending`,
                // so hasPending() genuinely means "another seek is coming". flushInFlight
                // clears ONLY when this was the last flush AND nothing is waiting — with
                // two coalesced flushes the FIRST marker must not clear the flag while the
                // second seek is still pending (its pre-flush frames would flash on screen
                // for a frame before its own marker ran).
                val moreWaiting = seekCoalescer.hasPending()
                val next = seekCoalescer.complete()
                if (flushPending == 0 && !moreWaiting) {
                    freeInputs.clear(); flushInFlight = false; pumpInput()
                }
                next?.let { runFlush(it, pendingMode) }
            }
            c.start()
        } catch (t: Throwable) {
            fail("seek failed: ${t.message}")
        }
    }

    /** Handoff: continue on the same decoder for the next clip of the same file (no seek). */
    fun retarget(next: ClipSpec) {
        clip = next
        feedLimitUs = next.sourceOutUs + FEED_MARGIN_US
        handler.post { pumpInput() }
    }

    /** Last source time position of the decode frontier (allocator bookkeeping). */
    fun lastSourceUs(): Long = maxOf(renderedPtsUs, 0L)

    // teardown

    private fun fail(msg: String) {
        if (failed) return
        failed = true
        onFailure(msg)
    }

    /** [onReleased] runs on the decoder thread AFTER the codec is gone — only then may its Surface die. */
    fun release(onReleased: () -> Unit = {}) {
        if (released) { onReleased(); return }
        released = true
        isOpen = false
        val c = codec; val ex = extractor
        codec = null; extractor = null
        synchronized(lock) { held.clear() }
        handler.post {
            runCatching { c?.stop() }
            runCatching { c?.release() }
            runCatching { ex?.release() }
            runCatching { onReleased() }
            thread.quitSafely()
        }
    }

    private companion object {
        /** Decoded frames kept waiting for the render thread (small: backpressure + low latency). */
        const val MAX_HELD = 3
        /** Frames past sourceOut still fed so B-frame reordering flushes the clip's last frames. */
        const val FEED_MARGIN_US = 250_000L
    }
}
