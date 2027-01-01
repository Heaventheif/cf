package app.clipforge.media.api

import android.content.Context
import app.clipforge.media.rendering.gl.CutoutReadinessHolder
import app.clipforge.media.rendering.gl.CutoutSegmenter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Editor-facing state of background removal (the one thing :feature needs to know about the
 * cutout engine). The on-device subject segmenter runs only where Google Play services host
 * its model, and the model itself is downloaded on first use — so "Play services present"
 * (isAvailable) is NOT "model ready": [status] carries the real readiness (preparing / ready /
 * failed with the reason) and the editor shows it to the user. Absent Play services the editor
 * reports the feature as unavailable and the picture stays untouched.
 */
object BackgroundRemovalSupport {

    /** Mirror of the engine's readiness; the order and meaning are shared with CutoutReadiness. */
    enum class State { UNAVAILABLE, PREPARING, READY, FAILED }

    /** [state] plus the failure reason (FAILED only). */
    data class Status(val state: State, val reason: String? = null)

    private val mutableStatus = MutableStateFlow(Status(State.PREPARING))

    /** Live readiness of the segmentation model, for the editor's status line. */
    val status: StateFlow<Status> = mutableStatus.asStateFlow()

    init {
        CutoutReadinessHolder.readiness.addListener { s ->
            mutableStatus.value = Status(State.entries[s.state.ordinal], s.reason)
        }
    }

    /** True when Google Play services (which host the segmentation model) are present. */
    fun isAvailable(context: Context): Boolean = CutoutSegmenter.isAvailable(context)

    /**
     * Starts the model warm-up (download on first use + one tiny inference) exactly once;
     * repeated calls are cheap no-ops once the model is ready. Safe from the main thread.
     * Without Play services the status becomes UNAVAILABLE instead.
     */
    fun prepare(context: Context) {
        if (isAvailable(context)) {
            CutoutReadinessHolder.prepare(context)
        } else {
            CutoutReadinessHolder.readiness.onWarmUpUnavailable()
        }
        publish()
    }

    /** After a failure: back to PREPARING and run the warm-up again. */
    fun retry(context: Context) {
        CutoutReadinessHolder.readiness.resetForRetry()
        prepare(context)
    }

    private fun publish() {
        val s = CutoutReadinessHolder.readiness.status
        mutableStatus.value = Status(State.entries[s.state.ordinal], s.reason)
    }
}
