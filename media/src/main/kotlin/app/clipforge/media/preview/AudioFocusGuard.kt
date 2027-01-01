package app.clipforge.media.preview

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager

/**
 * Keeps preview playback polite towards other apps: focus is requested when playback starts and
 * abandoned when it stops. A loss pauses playback through [onInterrupted]; after a transient loss
 * (a notification, a phone call) focus returning resumes it through [onResumed]. A permanent loss
 * or a "can duck" request counts as an interruption without resume — the mixer has no ducking input
 * yet, so playback pauses instead of getting quieter.
 *
 * The listener runs on the main thread; both callbacks must hop to the caller's thread.
 */
internal class AudioFocusGuard(
    context: Context,
    private val onInterrupted: () -> Unit,
    private val onResumed: () -> Unit,
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private var request: AudioFocusRequest? = null
    private var resumeWhenFocusReturns = false

    private val listener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                resumeWhenFocusReturns = false
                onInterrupted()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                resumeWhenFocusReturns = true
                onInterrupted()
            }
            AudioManager.AUDIOFOCUS_GAIN ->
                if (resumeWhenFocusReturns) {
                    resumeWhenFocusReturns = false
                    onResumed()
                }
        }
    }

    /**
     * Asks for focus for movie playback. False when another app keeps it (a call): playback must
     * not start then. True when there is no audio service to ask.
     */
    fun request(): Boolean {
        val manager = audioManager ?: return true
        val built =
            request
                ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                            .build()
                    )
                    .setOnAudioFocusChangeListener(listener)
                    .build()
                    .also { request = it }
        return manager.requestAudioFocus(built) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    /**
     * Gives focus back; a later [request] starts fresh (no resume from an earlier interruption).
     */
    fun abandon() {
        resumeWhenFocusReturns = false
        val built = request ?: return
        request = null
        audioManager?.abandonAudioFocusRequest(built)
    }
}
