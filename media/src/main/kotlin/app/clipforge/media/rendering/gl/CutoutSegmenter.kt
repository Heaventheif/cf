package app.clipforge.media.rendering.gl

import android.content.Context
import android.graphics.Bitmap
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.subject.SubjectSegmentation
import com.google.mlkit.vision.segmentation.subject.SubjectSegmenterOptions

/**
 * Subject segmentation back end of background removal. [segment] BLOCKS until the model has
 * produced a matte; the preview runs it on a worker (CutoutMaskStage), the export once per
 * frame on purpose (every exported frame gets its own matte).
 */
interface CutoutSegmenter {

    /**
     * The segmentation engines. Only [ML_KIT_SUBJECT] ships: every other engine is a
     * candidate of the keyer review that needs the maintainer's approval (and a measured
     * comparison on real clips) before its model and licence are added.
     */
    object Engine {
        const val ML_KIT_SUBJECT = "mlkit-subject"
        const val MEDIA_PIPE_SELFIE = "mediapipe-selfie"
        const val LITE_RT_MODNET = "litert-modnet"
        val ALL: List<String> = listOf(ML_KIT_SUBJECT)
    }

    /**
     * Confidence matte of [bitmap]: row-major, TOP-DOWN, [bitmap] width x height entries in 0..1
     * (1 = subject). Null when the model is unavailable for this frame (missing Play services,
     * interrupted initialization); the caller then keeps the previous matte.
     */
    fun segment(bitmap: Bitmap): FloatArray?

    /** Last failure message, for diagnostics. */
    val lastFailure: String?

    /** The engine behind this segmenter (one of [Engine.ALL]); mattes are keyed by it. */
    val engineId: String
        get() = CutoutSegmenter.Engine.ML_KIT_SUBJECT

    fun release()

    companion object {
        /**
         * The segmenter of [engine] when it is available, else null. The app keeps working
         * without one: background removal is then reported unavailable by the editor and the
         * picture stays untouched.
         */
        fun create(context: Context, engine: String = Engine.ML_KIT_SUBJECT): CutoutSegmenter? =
            when (engine) {
                Engine.ML_KIT_SUBJECT -> if (isAvailable(context)) MlKitCutoutSegmenter() else null
                else -> null
            }

        /** True when Google Play services (which host the segmentation model) are present. */
        fun isAvailable(context: Context): Boolean =
            GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) ==
                ConnectionResult.SUCCESS
    }
}

/**
 * ML Kit Subject Segmentation (free, on-device). NOTE: the model is downloaded once through
 * Google Play services on first use and the library ships Google's telemetry transport — the
 * feature is therefore strictly opt-in per clip (see documents/ARCHITECTURE.md).
 */
class MlKitCutoutSegmenter : CutoutSegmenter {

    private companion object {
        const val TAG = "ClipForgeCutout"
    }

    private val clientDelegate = lazy {
        SubjectSegmentation.getClient(
            SubjectSegmenterOptions.Builder()
                .enableForegroundConfidenceMask()
                .build(),
        )
    }
    private val client by clientDelegate

    @Volatile private var failure: String? = null

    override val lastFailure: String?
        get() = failure

    override val engineId: String
        get() = CutoutSegmenter.Engine.ML_KIT_SUBJECT

    @Volatile private var initialized = false

    /**
     * Serialized with [release]: the stage's worker may be inside the model when the GL thread
     * tears the stage down; closing the client mid-inference would crash inside ML Kit.
     */
    @Synchronized
    override fun segment(bitmap: Bitmap): FloatArray? {
        val started = android.os.SystemClock.elapsedRealtime()
        return try {
            val result = Tasks.await(client.process(InputImage.fromBitmap(bitmap, 0)))
            initialized = true
            // Timing of every inference (input size and duration): the resolution choice is a
            // measured trade-off, not a guess.
            val tookMs = android.os.SystemClock.elapsedRealtime() - started
            android.util.Log.i(TAG, "subject segmentation ${bitmap.width}x${bitmap.height}: $tookMs ms")
            val buffer = result.foregroundConfidenceMask ?: run {
                failure = "no foreground confidence mask returned"
                return null
            }
            FloatArray(buffer.remaining()).also { out -> for (i in out.indices) out[i] = buffer.get(i) }
        } catch (e: Exception) {
            failure = e.message ?: e.javaClass.simpleName
            null
        } catch (e: LinkageError) {
            // Play services older than the API (methods missing at runtime): never crash the editor.
            failure = e.message ?: e.javaClass.simpleName
            null
        }
    }

    @Synchronized
    override fun release() {
        // Close whenever the client was CONSTRUCTED, not only after a successful inference:
        // when the first inference failed (model download refused, old Play services) the
        // client existed and was never closed — one leaked ML Kit client per failed export.
        if (clientDelegate.isInitialized()) runCatching { client.close() }
        initialized = false
    }
}
