package app.clipforge.media.rendering.gl

import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.view.Surface

/**
 * VideoTextureSource (P4 §4.1): the bridge that turns Media3/MediaCodec video frames into GL
 * textures. decoder video Surface  →  SurfaceTexture(on the GL thread)  →  OES texture
 */
class VideoTextureSource {

    private var textureId = 0
    private var surfaceTexture: SurfaceTexture? = null
    private var surface: Surface? = null
    /**
     * Frame-arrival counter (review A4): incremented by the producer-side listener; the consumer
     * snapshots it and waits for it to CHANGE.
     */
    private val frameSeq = java.util.concurrent.atomic.AtomicLong(0L)
    /**
     * Phase 2.2: the arrival WAIT uses a real condition (the old Thread.sleep(0, 500µs) loop
     * spin-waited on the GL thread); the listener signals it after every arrival.
     */
    private val frameLock = java.util.concurrent.locks.ReentrantLock()
    private val frameArrived = frameLock.newCondition()
    /**
     * The SHARED notification thread (Phase 2.2): one process-wide looper for every source's
     * frame-available callbacks instead of one HandlerThread PER CLIP (the review counted up to
     * 4 extra threads during multi-track playback). Ref-counted in the companion.
     */
    private var usesSharedNotifyThread = false

    /** SurfaceTexture transform matrix of the LAST latched frame (4x4, column-major). */
    val transformMatrix: FloatArray = floatArrayOf(
        1f, 0f, 0f, 0f,
        0f, 1f, 0f, 0f,
        0f, 0f, 1f, 0f,
        0f, 0f, 0f, 1f,
    )

    val texture: Int get() = textureId

    /** Creates the OES texture + SurfaceTexture. GL thread only. */
    fun setup(): Surface? {
        if (surface != null) return surface
        val t = IntArray(1)
        GLES30.glGenTextures(1, t, 0)
        textureId = t[0]
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
        GLES30.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR,
        )
        GLES30.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR,
        )
        GLES30.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE,
        )
        GLES30.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE,
        )
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)

        val st = SurfaceTexture(textureId)
        st.setDefaultBufferSize(1, 1)
        // Delivery of the decoded buffer to the texture is ASYNCHRONOUS — count arrivals on the
        // SHARED handler thread (Phase 2.2) and SIGNAL the condition so the consumer waits
        // properly (never reading stale/repeated frames) without spin-waiting on the GL thread.
        val thread = acquireNotifyThread()
        usesSharedNotifyThread = true
        st.setOnFrameAvailableListener({
            frameSeq.incrementAndGet()
            frameLock.lock()
            frameArrived.signalAll()
            frameLock.unlock()
        }, android.os.Handler(thread.looper))
        surfaceTexture = st
        val s = Surface(st)
        surface = s
        return s
    }

    /**
     * Waits up to [timeoutMs] for a NEW producer frame, then latches it into the OES texture. GL
     * thread only.
     */
    fun awaitNewFrame(timeoutMs: Long = 100L): Boolean {
        val st = surfaceTexture ?: return false
        val seen = frameSeq.get()
        val deadline = android.os.SystemClock.uptimeMillis() + timeoutMs
        frameLock.lock()
        try {
            while (frameSeq.get() == seen) {
                val remaining = deadline - android.os.SystemClock.uptimeMillis()
                if (remaining <= 0) return false
                frameArrived.await(remaining, java.util.concurrent.TimeUnit.MILLISECONDS)
            }
        } finally {
            frameLock.unlock()
        }
        st.updateTexImage()
        st.getTransformMatrix(transformMatrix)
        return true
    }

    /** Number of frames the producer has delivered so far (snapshot BEFORE releasing a decoder buffer). */
    fun arrivals(): Long = frameSeq.get()

    /**
     * Race-free variant of [awaitNewFrame]: waits until the arrival counter differs from
     * [seenBefore] (taken BEFORE the decoder buffer was released to the surface), so a frame that
     * already arrived is latched immediately instead of waiting a full timeout for the next one.
     */
    fun awaitArrivalAfter(seenBefore: Long, timeoutMs: Long): Boolean {
        val st = surfaceTexture ?: return false
        val deadline = android.os.SystemClock.uptimeMillis() + timeoutMs
        frameLock.lock()
        try {
            while (frameSeq.get() == seenBefore) {
                val remaining = deadline - android.os.SystemClock.uptimeMillis()
                if (remaining <= 0) return false
                frameArrived.await(remaining, java.util.concurrent.TimeUnit.MILLISECONDS)
            }
        } finally {
            frameLock.unlock()
        }
        st.updateTexImage()
        st.getTransformMatrix(transformMatrix)
        return true
    }

    /** Latches the newest decoder frame (synchronous fallback). GL thread only. */
    fun updateFrame() {
        surfaceTexture?.let {
            it.updateTexImage()
            it.getTransformMatrix(transformMatrix)
        }
    }

    fun release() {
        surface?.release()
        surface = null
        surfaceTexture?.release()
        surfaceTexture = null
        // Review A4 + Phase 2.2: drop this source's reference to the SHARED notification
        // thread — it quits only when the LAST source goes away.
        if (usesSharedNotifyThread) {
            releaseNotifyThread()
            usesSharedNotifyThread = false
        }
        if (textureId != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(textureId), 0)
            textureId = 0
        }
    }

    companion object {
        private val notifyLock = Any()
        private var notifyThread: android.os.HandlerThread? = null
        private var notifyUsers = 0

        /** The ONE frame-notify looper shared by every source (Phase 2.2, ref-counted). */
        internal fun acquireNotifyThread(): android.os.HandlerThread =
            synchronized(notifyLock) {
                notifyThread?.let {
                    notifyUsers++
                    return it
                }
                android.os.HandlerThread("ClipForgeFrameNotify")
                    .also { it.start() }
                    .also {
                        notifyThread = it
                        notifyUsers = 1
                    }
            }

        internal fun releaseNotifyThread() {
            synchronized(notifyLock) {
                notifyUsers--
                if (notifyUsers <= 0) {
                    notifyThread?.quitSafely()
                    notifyThread = null
                    notifyUsers = 0
                }
            }
        }
    }
}
