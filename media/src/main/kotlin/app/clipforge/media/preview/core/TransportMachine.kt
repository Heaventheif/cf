package app.clipforge.media.preview.core

/**
 * TransportMachine — the legal states of the preview transport as a pure reducer. Here every
 * event yields (newState, effects) and illegal combinations are unrepresentable.
 */
object TransportMachine {

    sealed interface State {
        val posUs: Long
        data class Idle(override val posUs: Long = 0) : State
        data class Paused(override val posUs: Long) : State
        /** Play was requested; waiting until the first frame at [posUs] is decoded (no half-ready start). */
        data class Starting(override val posUs: Long) : State
        data class Playing(override val posUs: Long) : State
        /** A seek is running; [resume] = start playing when it lands. */
        data class Seeking(override val posUs: Long, val resume: Boolean, val exact: Boolean) : State
        data class Ended(override val posUs: Long) : State
        data class Failed(override val posUs: Long, val reason: String) : State
        data class Released(override val posUs: Long = 0) : State
    }

    sealed interface Event {
        data class Loaded(val durationUs: Long) : Event
        data object Play : Event
        data object Pause : Event
        data class Seek(val us: Long, val exact: Boolean) : Event
        data object SeekLanded : Event
        data object FirstFrameReady : Event
        data object StartTimeout : Event
        data object ReachedEnd : Event
        data object SurfaceLost : Event
        data class Fatal(val reason: String) : Event
        data object Release : Event
    }

    sealed interface Effect {
        data class ClockSeek(val us: Long) : Effect
        data object ClockPlay : Effect
        data object ClockPause : Effect
        data class AudioSeek(val us: Long) : Effect
        data object AudioPlay : Effect
        data object AudioPause : Effect
        /** Flush decoders / invalidate in-flight frames (stale-frame gate bump). */
        data class FlushPipelines(val exact: Boolean) : Effect
        /** Make decoders ready at [us] and report FirstFrameReady. */
        data class PrimeFrame(val us: Long) : Effect
        data object RenderOnce : Effect
        data object ReleaseAll : Effect
    }

    data class Out(val state: State, val effects: List<Effect> = emptyList())

    /** [livePosUs] = the MasterClock position (the state's posUs is stale while playing). */
    fun reduce(s: State, e: Event, durationUs: Long, livePosUs: Long = s.posUs): Out {
        val clamped = { us: Long -> us.coerceIn(0L, durationUs.coerceAtLeast(0L)) }
        if (s is State.Released) return Out(s)
        return when (e) {
            is Event.Release -> Out(State.Released(s.posUs), listOf(Effect.ClockPause, Effect.AudioPause, Effect.ReleaseAll))
            is Event.Fatal -> Out(State.Failed(s.posUs, e.reason), listOf(Effect.ClockPause, Effect.AudioPause))
            is Event.Loaded -> when (s) {
                is State.Idle, is State.Failed -> Out(State.Paused(clamped(s.posUs)), listOf(Effect.RenderOnce))
                else -> Out(s)
            }
            is Event.Play -> when (s) {
                is State.Paused -> Out(State.Starting(s.posUs), listOf(Effect.PrimeFrame(s.posUs)))
                // Play at the end restarts from zero (standard editor behaviour).
                is State.Ended -> Out(State.Starting(0), listOf(
                    Effect.ClockSeek(0), Effect.AudioSeek(0), Effect.FlushPipelines(true), Effect.PrimeFrame(0)))
                is State.Seeking -> Out(s.copy(resume = true))
                else -> Out(s) // Idle/Starting/Playing/Failed: ignore
            }
            is Event.FirstFrameReady, is Event.StartTimeout -> when (s) {
                is State.Starting -> Out(State.Playing(s.posUs), listOf(Effect.AudioPlay, Effect.ClockPlay))
                else -> Out(s)
            }
            is Event.Pause -> when (s) {
                is State.Playing, is State.Starting ->
                    Out(State.Paused(if (s is State.Playing) clamped(livePosUs) else s.posUs),
                        listOf(Effect.ClockPause, Effect.AudioPause, Effect.RenderOnce))
                is State.Seeking -> Out(s.copy(resume = false))
                else -> Out(s)
            }
            is Event.Seek -> {
                val us = clamped(e.us)
                val wasPlaying = s is State.Playing || s is State.Starting ||
                    (s is State.Seeking && s.resume)
                val fx = mutableListOf<Effect>()
                if (s is State.Playing) { fx += Effect.ClockPause; fx += Effect.AudioPause }
                fx += Effect.ClockSeek(us); fx += Effect.AudioSeek(us); fx += Effect.FlushPipelines(e.exact)
                if (s is State.Failed) Out(State.Failed(s.posUs, s.reason))
                else Out(State.Seeking(us, resume = wasPlaying, exact = e.exact), fx)
            }
            is Event.SeekLanded -> when (s) {
                is State.Seeking ->
                    if (s.resume) Out(State.Starting(s.posUs), listOf(Effect.PrimeFrame(s.posUs)))
                    else Out(State.Paused(s.posUs), listOf(Effect.RenderOnce))
                else -> Out(s)
            }
            is Event.ReachedEnd -> when (s) {
                is State.Playing -> Out(State.Ended(durationUs), listOf(Effect.ClockPause, Effect.AudioPause, Effect.ClockSeek(durationUs)))
                else -> Out(s)
            }
            is Event.SurfaceLost -> when (s) {
                is State.Playing, is State.Starting ->
                    Out(State.Paused(if (s is State.Playing) clamped(livePosUs) else s.posUs),
                        listOf(Effect.ClockPause, Effect.AudioPause))
                else -> Out(s)
            }
        }
    }
}
