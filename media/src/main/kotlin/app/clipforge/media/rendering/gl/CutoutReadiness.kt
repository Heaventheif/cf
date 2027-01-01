package app.clipforge.media.rendering.gl

import android.content.Context
import android.graphics.Bitmap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * Readiness of the subject-segmentation model behind background removal, as ONE pure state
 * machine (JVM-tested; the render stage and the editor only read it).
 *
 * The ML Kit model is not part of the APK: Google Play services downloads it on first use, and
 * `isAvailable()` only proves that Play services exist — not that the model is ready. So the
 * first inference is a PREPARING step (download + warm-up) the user must see, a failure at any
 * point (download refused, Play services too old, interrupted initialization, OOM) is reported
 * as FAILED with the reason, and a later success recovers to READY.
 *
 *   UNAVAILABLE --(no segmenter: no Play services)
 *   PREPARING --(inference ok)--> READY
 *   PREPARING --(inference failed)--> FAILED --retry--> PREPARING
 *   READY --(inference failed)--> FAILED ;  FAILED --(inference ok)--> READY
 *
 * Thread-safe: the warm-up runs on a worker, the render stage reports from its own worker and
 * the export from the export thread, the UI reads on the main thread.
 */
class CutoutReadiness(private val available: Boolean = true) {

    enum class State { UNAVAILABLE, PREPARING, READY, FAILED }

    data class Status(val state: State, val reason: String? = null)

    @Volatile
    var status: Status = Status(if (available) State.PREPARING else State.UNAVAILABLE, null)
        private set

    /** True when a warm-up inference should be scheduled now (PREPARING without one in flight). */
    @Volatile
    private var warmUpInFlight: Boolean = false

    /**
     * Bumped by every user retry: the render stage infers a picture once per generation, so a
     * failed frame is not re-run endlessly on a paused video but IS re-run after a retry.
     */
    @Volatile
    var attemptGeneration: Int = 0
        private set

    private val listeners = CopyOnWriteArrayList<(Status) -> Unit>()

    /** Invoked on the thread that changed the state, after every change; add from any thread. */
    fun addListener(listener: (Status) -> Unit) {
        listeners += listener
    }

    /** The ONE writer: every transition goes through here so listeners never miss one. */
    private fun set(next: Status) {
        status = next
        listeners.forEach { it(next) }
    }

    /** Marks the warm-up as running; false when none is needed (unavailable, ready, or one already running). */
    @Synchronized
    fun beginWarmUp(): Boolean {
        val state = status.state
        if (!available || warmUpInFlight || state == State.READY) return false
        warmUpInFlight = true
        set(Status(State.PREPARING, status.reason))
        return true
    }

    /** Any successful inference (warm-up, preview or export) proves the model ready. */
    @Synchronized
    fun onInferenceSucceeded() {
        warmUpInFlight = false
        set(Status(State.READY, null))
    }

    /** Any failed inference downgrades the state so the user sees why the cutout stopped working. */
    @Synchronized
    fun onInferenceFailed(reason: String?) {
        warmUpInFlight = false
        set(Status(State.FAILED, reason?.takeIf { it.isNotBlank() } ?: "inference failed"))
    }

    /** User retry after a failure: back to PREPARING so the next warm-up inference runs. */
    @Synchronized
    fun resetForRetry() {
        if (!available || status.state == State.UNAVAILABLE) return
        warmUpInFlight = false
        attemptGeneration++
        set(Status(State.PREPARING, null))
    }

    /** A warm-up that could not even start (segmenter missing at the last moment). */
    @Synchronized
    fun onWarmUpUnavailable() {
        warmUpInFlight = false
        set(Status(State.UNAVAILABLE, null))
    }

    val isReady: Boolean get() = status.state == State.READY

    val isUnavailable: Boolean get() = status.state == State.UNAVAILABLE
}

/**
 * Process-wide owner of the readiness state and of the ONE warm-up inference that triggers the
 * model download: the editor asks for it when the background-removal panel opens, the render
 * stages report their own inference outcomes into the same instance. The warm-up uses its own
 * segmenter on its own worker — it never competes with the preview/export workers, and the
 * model itself is shared by ML Kit.
 */
object CutoutReadinessHolder {

    /** The shared readiness (always PREPARING until the first outcome is known). */
    val readiness = CutoutReadiness()

    private val executor by lazy {
        Executors.newSingleThreadExecutor { r -> Thread(r, "clipforge-cutout-warmup").apply { isDaemon = true } }
    }

    /** Lazily re-evaluated: Play services may be installed while the editor is open. */
    @Volatile
    private var segmenter: CutoutSegmenter? = null

    /**
     * Starts the warm-up (model download + first inference on a tiny blank bitmap) exactly once
     * at a time; repeated calls are cheap no-ops once the model is READY. Idempotent and safe
     * from the main thread — the inference itself runs on the warm-up worker.
     */
    fun prepare(context: Context) {
        if (!readiness.beginWarmUp()) return
        val appContext = context.applicationContext
        try {
            executor.execute {
                val s = segmenter ?: CutoutSegmenter.create(appContext)?.also { segmenter = it }
                if (s == null) {
                    readiness.onWarmUpUnavailable()
                    return@execute
                }
                val probe = Bitmap.createBitmap(WARM_UP_SIDE, WARM_UP_SIDE, Bitmap.Config.ARGB_8888)
                var thrown: String? = null
                val mask = try {
                    s.segment(probe)
                } catch (e: Throwable) {
                    thrown = e.message ?: e.javaClass.simpleName
                    null
                } finally {
                    probe.recycle()
                }
                if (mask != null) {
                    readiness.onInferenceSucceeded()
                } else {
                    readiness.onInferenceFailed(s.lastFailure ?: thrown)
                }
            }
        } catch (e: RuntimeException) {
            // Executor rejected (shutting down): reported, never hidden — the UI shows the reason.
            readiness.onInferenceFailed("warm-up could not start: ${e.javaClass.simpleName}")
        }
    }

    /** Frees the warm-up segmenter (process teardown / tests). The readiness state is kept. */
    fun release() {
        segmenter?.release()
        segmenter = null
    }

    /** The model asks for at least 512 x 512: the warm-up picture has that size. */
    private const val WARM_UP_SIDE = 512
}
