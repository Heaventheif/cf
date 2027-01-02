package app.clipforge.media.rendering.gl

import android.graphics.Bitmap
import android.opengl.GLES30
import android.os.SystemClock
import app.clipforge.core.model.rendering.BackgroundRemoval
import app.clipforge.core.model.rendering.BackgroundRemoval.Matte
import java.nio.ByteBuffer
import java.util.concurrent.Executors

/**
 * CutoutMaskStage: produces the per-clip subject matte the composition shader samples as
 * uCutoutMask (texture unit 2). Every method runs on the GL thread — GL resources never leave
 * it (ARCH-11); only the segmentation itself runs on [worker].
 *
 * Per clip and frame:
 *  1. the layer's source texture is reduced in steps into a letterboxed RGBA8 FBO of the model
 *     input (Matte.inputSizeFor: longest side 512 / 768 / 1024 by the project's matte-resolution
 *     setting, no side below 512) and read back through a pack buffer (CutoutReadback);
 *  2. segmentation: in preview at most one inference per clip is in flight and at most one per
 *     [PREVIEW_INTERVAL_MS] (the previous matte is shown meanwhile); in export it blocks for
 *     every frame;
 *  3. the letterbox padding of the new matte is cropped away, the rest is blended over the
 *     previous matte (temporal stability, Matte.smooth) and uploaded as an R8 texture.
 *
 * The matte always belongs to a frame: [CutoutFrameGate] ties it to the timeline instant it was
 * computed for. A seek, a scrub or a cut hides the matte of the earlier time at once (the
 * placeholder shows until the new one arrives) and no inference that started before the jump is
 * ever uploaded. A picture is inferred ONCE per readiness generation, so the matte-ready
 * callback (which asks for one more render) cannot start an inference loop on a paused video.
 *
 * Until the first matte arrives the stage hands out a white texture: "everything is subject",
 * so the picture stays untouched instead of going blank.
 *
 * Every inference outcome is reported to [readiness] so the editor shows the model state
 * (preparing / ready / failed).
 */
class CutoutMaskStage(
    private val segmenter: CutoutSegmenter?,
    private val readiness: CutoutReadiness? = null,
    /**
     * Invoked on the WORKER when an inference finished and its result waits to be shown; the
     * preview renders once more so the new matte is uploaded. Null in export (every frame waits
     * for its own matte anyway).
     */
    private val onMatteReady: (() -> Unit)? = null,
) {

    /**
     * Per-clip matte state (GL thread except [inFlight], [resultReady], [pending] and
     * [pendingSerial], which the worker publishes). One object = one matte session: replaced
     * (never mutated across) a matte-size change.
     */
    private class ClipState {
        var width = 0
        var height = 0
        var texture = 0
        /** Last uploaded (smoothed) matte, top-down; null after a jump or a size change. */
        var previous: FloatArray? = null
        /** Finished worker result waiting for its GL-thread upload (null = the inference failed). */
        @Volatile var pending: FloatArray? = null
        @Volatile var resultReady = false
        /** The jump serial the pending result was computed under (CutoutFrameGate). */
        @Volatile var pendingSerial = 0
        @Volatile var inFlight = false
        var lastSubmitMs = 0L
        /** When the pack-buffer read-back in flight was started (uptime ms). */
        var readbackStartedMs = 0L
        /** True once a real matte of the CURRENT frame time was uploaded (false = placeholder). */
        var hasMatte = false
        /** The placeholder follows the invert setting: 1.0 (everything subject) or 0.0. */
        var placeholderSubject = true
        val gate = CutoutFrameGate()
        val readback = CutoutReadback()
    }

    private val states = HashMap<String, ClipState>()

    /** Set by [release]: late worker results of a released stage are dropped before any GL use. */
    @Volatile private var released = false

    /** Set by the first [release]: makes the GL teardown (and the worker shutdown) idempotent. */
    @Volatile private var glReleased = false

    /**
     * True when the LAST blocking (export) inference produced no matte. The export loop reads it
     * after every frame: a frame that could not be keyed must fail the export by name instead of
     * shipping the untouched background as a successful cutout.
     */
    @Volatile var lastBlockingInferenceFailed: Boolean = false
        private set

    /** Starts a new render round: the per-frame failure is decided by THIS round's inference only. */
    fun resetFrameFailure() {
        lastBlockingInferenceFailed = false
    }

    /** One worker for every clip: inferences never compete with each other or with the UI. */
    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "clipforge-cutout").apply { isDaemon = true }
    }

    /** Last segmentation failure (diagnostics only; the picture simply stays untouched). */
    val lastFailure: String?
        get() = segmenter?.lastFailure

    /**
     * The matte texture of [clipId] for the frame in [sourceTex] (a 2D texture, [srcW] x [srcH]
     * texels; 0 = ask the texture) drawn at timeline instant [frameUs]. [blocking] waits for this
     * frame's inference (export).
     */
    fun maskTextureFor(
        clipId: String,
        sourceTex: Int,
        srcW: Int,
        srcH: Int,
        settings: BackgroundRemoval.Settings,
        blocking: Boolean,
        frameUs: Long,
    ): Int {
        val (w, h) = sourceSize(sourceTex, srcW, srcH)
        val input = Matte.inputSizeFor(w, h, BackgroundRemoval.matteMaxSide(settings.matteResolution))
        val st = stateFor(clipId, input)
        // The matte on screen belongs to another time after a jump: hide it and forget the
        // smoothing history, so nothing of the earlier position is blended into the new frame.
        if (st.gate.onFrame(frameUs)) {
            st.previous = null
            st.hasMatte = false
            showPlaceholder(st, settings)
        }
        // Until a real matte exists the placeholder must mean "everything is subject" under the
        // CURRENT invert setting: the shader complements the matte when invert is on, so a white
        // placeholder (coverage 1) turned into coverage 0 and blanked the whole layer — before
        // the first inference, after a failed one, or without Play services.
        if (!st.hasMatte && st.placeholderSubject == settings.invert) showPlaceholder(st, settings)
        // A result that finished since the last frame goes up first.
        drainPending(st, input, settings)
        val seg = segmenter ?: return st.texture
        if (blocking) {
            blockingMatte(seg, st, sourceTex, w, h, input, settings)
            return st.texture
        }
        previewMatte(seg, st, sourceTex, w, h, input, frameUs)
        return st.texture
    }

    /**
     * Export: every frame gets its own matte before the picture that needs it is drawn. The GL
     * thread waits for the pack buffer (small) and for the model (the price of a per-frame matte).
     */
    private fun blockingMatte(
        seg: CutoutSegmenter,
        st: ClipState,
        sourceTex: Int,
        srcW: Int,
        srcH: Int,
        input: Matte.InputSize,
        settings: BackgroundRemoval.Settings,
    ) {
        st.readback.begin(sourceTex, srcW, srcH, input)
        val bitmap = st.readback.finish(wait = true)
        val mask = try {
            if (bitmap == null) null else seg.segment(bitmap)
        } finally {
            bitmap?.recycle()
        }
        report(mask != null)
        lastBlockingInferenceFailed = mask == null
        if (mask != null) upload(st, mask, input, settings)
    }

    /**
     * Preview: at most one inference per clip in flight, started at most once per
     * [PREVIEW_INTERVAL_MS] and once per picture (CutoutFrameGate). While the video plays, the
     * pixels of frame k are handed to the model when frame k+1 is drawn (the pack buffer is
     * mapped only once the GPU wrote it); on a paused video there is no later frame, so the
     * GL thread waits for the small buffer right away.
     */
    private fun previewMatte(
        seg: CutoutSegmenter,
        st: ClipState,
        sourceTex: Int,
        srcW: Int,
        srcH: Int,
        input: Matte.InputSize,
        frameUs: Long,
    ) {
        val now = SystemClock.elapsedRealtime()
        if (st.readback.inFlight && !st.inFlight) {
            // Playing: the pixels of the previous frame are taken once the GPU wrote them (a
            // read-back that stays unsignaled is forced, so the matte can never stall on it).
            val stale = now - st.readbackStartedMs > READBACK_STALE_MS
            st.readback.finish(wait = stale || !st.gate.advancing)?.let { submit(seg, st, it, st.gate.jumpSerial) }
        }
        val generation = readiness?.attemptGeneration ?: 0
        val due = !st.inFlight && !st.readback.inFlight &&
            now - st.lastSubmitMs >= PREVIEW_INTERVAL_MS &&
            st.gate.attemptDue(frameUs, generation)
        if (!due) return
        st.gate.markAttempt(frameUs, generation)
        st.lastSubmitMs = now
        st.readbackStartedMs = now
        st.readback.begin(sourceTex, srcW, srcH, input)
        // Paused: no later frame will come back for these pixels, so wait for them right away.
        if (!st.gate.advancing) {
            val bitmap = st.readback.finish(wait = true)
            if (bitmap != null) {
                submit(seg, st, bitmap, st.gate.jumpSerial)
            } else {
                report(succeeded = false)
            }
        }
    }

    /** The matte texture shows "everything is subject" (or nothing, when inverted) again. */
    private fun showPlaceholder(st: ClipState, settings: BackgroundRemoval.Settings) {
        fillMaskTexture(st.texture, st.width, st.height, if (settings.invert) 0x00 else 0xFF)
        st.placeholderSubject = !settings.invert
    }

    /**
     * Forgets every clip outside [clipIds] (clip removed, or its background removal switched off
     * or no longer on screen): the matte texture of a clip that stopped drawing is freed.
     */
    fun retainOnly(clipIds: Set<String>) {
        val stale = states.keys.filter { it !in clipIds }
        for (clipId in stale) {
            val st = states.remove(clipId) ?: continue
            deleteTexture(st.texture)
            st.readback.release()
        }
    }

    /** Frees every GL object (context loss / teardown / export cancel). Idempotent. */
    fun release() {
        // Second call: nothing left to free, and the worker no longer accepts tasks.
        if (glReleased) return
        glReleased = true
        // In-flight guard: a worker inference that finishes after this point must not touch the
        // stage (its result is dropped; the segmenter close waits for the inference to end).
        released = true
        states.values.forEach {
            deleteTexture(it.texture)
            it.readback.release()
        }
        states.clear()
        // The segmenter close waits for a running inference (closing the ML Kit client
        // mid-inference crashes inside ML Kit). Done on the WORKER as its last task it never
        // blocks the GL thread that tears the stage down — the first inference can include the
        // one-time model download. Graceful shutdown: the queued close still runs after the
        // in-flight inference; every task queued before it is a plain inference.
        worker.execute { segmenter?.release() }
        worker.shutdown()
    }

    /** Feeds every inference outcome into the shared readiness (the editor's model state). */
    private fun report(succeeded: Boolean) {
        val r = readiness ?: return
        if (succeeded) r.onInferenceSucceeded() else r.onInferenceFailed(segmenter?.lastFailure)
    }

    /** Uploads the worker result of the last inference when it belongs to the current frame time. */
    private fun drainPending(st: ClipState, input: Matte.InputSize, settings: BackgroundRemoval.Settings) {
        if (!st.resultReady) return
        st.resultReady = false
        val mask = st.pending
        st.pending = null
        if (mask == null) return
        if (!st.gate.isCurrent(st.pendingSerial)) return
        upload(st, mask, input, settings)
    }

    /** Hands the frame's pixels to the worker; [serial] is the jump serial they were read under. */
    private fun submit(seg: CutoutSegmenter, st: ClipState, bitmap: Bitmap, serial: Int) {
        st.inFlight = true
        // The result belongs to THIS state object only: after a size change the stage holds
        // a different object, so this one's result is simply never read.
        val session = st
        worker.execute {
            // Throwable at this worker boundary: an Error (OOM, a broken Play services
            // class) that escaped left inFlight true forever and froze this clip's matte
            // with no FAILED state shown. The bitmap is recycled on every path.
            var errorReason: String? = null
            val mask = try {
                seg.segment(bitmap)
            } catch (t: Throwable) {
                errorReason = t.message ?: t.javaClass.simpleName
                null
            } finally {
                bitmap.recycle()
            }
            if (!released) {
                session.pending = mask
                session.pendingSerial = serial
                session.resultReady = true
                session.inFlight = false
                if (mask != null) readiness?.onInferenceSucceeded()
                else readiness?.onInferenceFailed(errorReason ?: seg.lastFailure)
                onMatteReady?.invoke()
            }
        }
    }

    /** Crops the letterbox, smooths [mask] over the previous matte and uploads it bottom-up. */
    private fun upload(st: ClipState, mask: FloatArray, input: Matte.InputSize, settings: BackgroundRemoval.Settings) {
        val content = Matte.cropContent(mask, input)
        val w = st.width
        val h = st.height
        // The model returns the input dimensions; anything else is not this frame's matte.
        if (content.size != w * h) return
        val smoothed = Matte.smooth(st.previous, content, settings.smoothing)
        st.previous = smoothed
        val bytes = Matte.toBytes(smoothed)
        val flipped = ByteArray(bytes.size)
        for (y in 0 until h) {
            val src = (h - 1 - y) * w
            System.arraycopy(bytes, src, flipped, y * w, w)
        }
        GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, st.texture)
        // One byte per texel: with the default 4-byte unpack alignment a width that is not a
        // multiple of 4 would make every row read shifted (or past the buffer).
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glTexSubImage2D(
            GLES30.GL_TEXTURE_2D, 0, 0, 0, w, h,
            GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, ByteBuffer.wrap(flipped),
        )
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        st.hasMatte = true
    }

    /** The matte session of [clipId], replaced when the matte size (source or resolution) changes. */
    private fun stateFor(clipId: String, input: Matte.InputSize): ClipState {
        val mw = input.contentW
        val mh = input.contentH
        val current = states[clipId]
        // A new matte size starts a NEW session: a fresh object, so the previous session's
        // in-flight result can never be uploaded into the new texture.
        if (current == null || current.width != mw || current.height != mh) {
            current?.let {
                deleteTexture(it.texture)
                it.readback.release()
            }
            return ClipState().also { fresh ->
                fresh.texture = createMaskTexture(mw, mh)
                fresh.width = mw
                fresh.height = mh
                states[clipId] = fresh
            }
        }
        return current
    }

    private fun sourceSize(sourceTex: Int, srcW: Int, srcH: Int): Pair<Int, Int> {
        if (srcW > 0 && srcH > 0) return srcW to srcH
        val out = IntArray(1)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, sourceTex)
        // Level-parameter query: an ES 3.0 entry the GLES30 binding omits (GLES31 carries it).
        android.opengl.GLES31.glGetTexLevelParameteriv(
            GLES30.GL_TEXTURE_2D, 0, android.opengl.GLES31.GL_TEXTURE_WIDTH, out, 0,
        )
        val w = out[0]
        android.opengl.GLES31.glGetTexLevelParameteriv(
            GLES30.GL_TEXTURE_2D, 0, android.opengl.GLES31.GL_TEXTURE_HEIGHT, out, 0,
        )
        val h = out[0]
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        return if (w > 0 && h > 0) w to h else 1 to 1
    }

    private fun createMaskTexture(w: Int, h: Int): Int {
        val tex = IntArray(1)
        GLES30.glGenTextures(1, tex, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex[0])
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R8, w, h, 0,
            GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, null,
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        fillMaskTexture(tex[0], w, h, 0xFF)
        return tex[0]
    }

    /** Fills the whole matte of [tex] with one confidence value (0xFF = subject, 0x00 = background). */
    private fun fillMaskTexture(tex: Int, w: Int, h: Int, value: Int) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex)
        GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
        GLES30.glTexSubImage2D(
            GLES30.GL_TEXTURE_2D, 0, 0, 0, w, h,
            GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, ByteBuffer.wrap(ByteArray(w * h) { value.toByte() }),
        )
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
    }

    private fun deleteTexture(tex: Int) {
        if (tex != 0) GLES30.glDeleteTextures(1, intArrayOf(tex), 0)
    }

    companion object {
        /** Preview inference cadence per clip: ~8 mattes per second is plenty for a live cutout. */
        const val PREVIEW_INTERVAL_MS = 120L

        /** A pack-buffer read-back older than this is waited for instead of polled again. */
        private const val READBACK_STALE_MS = 500L
    }
}
