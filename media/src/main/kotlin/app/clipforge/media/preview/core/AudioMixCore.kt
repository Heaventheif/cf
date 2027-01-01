package app.clipforge.media.preview.core

import app.clipforge.core.model.project.EffectInstance
import app.clipforge.core.model.project.Keyframe
import app.clipforge.media.audio.VolumeGainCurve
import kotlin.math.min

/** Pure audio building blocks of the preview mixer. */

/** One audio source placed on the output timeline (mirrors AudioMixdown.Contribution). */
data class AudioSourceSpec(
    val id: String,
    val startUs: Long,
    val durationUs: Long,
    val sourceInUs: Long,
    val speed: Double,
    val volume: Double,
    val fadeInUs: Long = 0L,
    val fadeOutUs: Long = 0L,
    /** Fade curve name (FadeShape); null = linear. */
    val fadeShape: String? = null,
    /** VOLUME keyframes (3.7a): clip-local, 0..1 multiplier envelope. */
    val volumeKeyframes: List<Keyframe>? = null,
    /** AUDIO effects in clip order (same resolver as the export contribution); empty = dry. */
    val dspEffects: List<EffectInstance> = emptyList(),
) {
    val endUs: Long get() = startUs + durationUs

    /** Source time for a timeline time (same mapping as video). */
    fun sourceUsAt(timelineUs: Long): Long = sourceInUs + ((timelineUs - startUs) * speed).toLong()

    /**
     * Default gain curve — DELEGATES to the shared [VolumeGainCurve] (identical formula to
     * AudioMixdown.gainAt by construction, including the VOLUME keyframe envelope).
     */
    fun gainAt(relUs: Double): Float =
        VolumeGainCurve.gainAt(
            relUs = relUs,
            durationUs = durationUs,
            volume = volume,
            fadeInUs = fadeInUs,
            fadeOutUs = fadeOutUs,
            fadeShape = app.clipforge.core.model.audio.FadeShape.decode(fadeShape),
            volumeKeyframes = volumeKeyframes,
        ).toFloat()
}

object AudioTime {
    fun framesToUs(frames: Long, rate: Int): Long = frames * 1_000_000L / rate
    fun usToFrames(us: Long, rate: Int): Long = us * rate / 1_000_000L
}

/**
 * Timeline-aligned PCM ring. A per-source feeder thread decodes + resamples (+ speed) into it
 * so that ring frame N == output-timeline frame N; the mixer then just reads the block it
 * needs.
 */
class AlignedPcmRing(private val capacityFrames: Int) {
    private val buf = FloatArray(capacityFrames * 2)
    private var baseFrame = 0L      // timeline frame of the oldest stored frame
    private var startIdx = 0        // ring index of baseFrame
    private var count = 0           // stored frames
    @Volatile var underrunFrames: Long = 0L
        private set

    /**
     * Phase 2.2: the producer's wait primitives (the old SourceFeeder Thread.sleep polls).
     * Separate lock from the @Synchronized monitor: consumers only SIGNAL it (state already
     * changed under their own synchronized block), producers WAIT on it.
     */
    private val spaceLock = java.util.concurrent.locks.ReentrantLock()
    private val spaceAvailable = spaceLock.newCondition()

    @Synchronized fun reset(startFrame: Long) {
        baseFrame = startFrame; startIdx = 0; count = 0
        // Phase 2.2: a seek rewinds everything — wake producers parked in awaitWritable.
        spaceLock.lock()
        spaceAvailable.signalAll()
        spaceLock.unlock()
    }

    @Synchronized fun headFrame(): Long = baseFrame + count
    @Synchronized fun writableFrames(): Int = capacityFrames - count

    /** Appends up to [frames] interleaved stereo frames at the head; returns frames accepted. */
    @Synchronized
    fun write(src: FloatArray, srcOffsetFrames: Int, frames: Int): Int {
        val n = min(frames, capacityFrames - count)
        for (i in 0 until n) {
            val dst = ((startIdx + count + i) % capacityFrames) * 2
            val s = (srcOffsetFrames + i) * 2
            buf[dst] = src[s]; buf[dst + 1] = src[s + 1]
        }
        count += n
        return n
    }

    /** Frees everything older than [frame]. */
    @Synchronized
    fun discardBefore(frame: Long) {
        val drop = (frame - baseFrame).coerceIn(0L, count.toLong()).toInt()
        startIdx = (startIdx + drop) % capacityFrames
        baseFrame += drop
        count -= drop
        if (frame > baseFrame && count == 0) baseFrame = frame
        // Phase 2.2: wake producers waiting for space / for the playhead to move.
        if (drop > 0 || count == 0) {
            spaceLock.lock()
            spaceAvailable.signalAll()
            spaceLock.unlock()
        }
    }

    /**
     * Phase 2.2: blocks until at least [minFrames] frames are writable, [timeoutMs] elapses or
     * [aborted] turns true. Returns true when writable now.
     */
    fun awaitWritable(minFrames: Int, timeoutMs: Long, aborted: () -> Boolean): Boolean {
        val deadline = android.os.SystemClock.uptimeMillis() + timeoutMs
        spaceLock.lock()
        try {
            while (count + minFrames > capacityFrames && !aborted()) {
                val remaining = deadline - android.os.SystemClock.uptimeMillis()
                if (remaining <= 0) break
                spaceAvailable.await(remaining, java.util.concurrent.TimeUnit.MILLISECONDS)
            }
            return count + minFrames <= capacityFrames
        } finally {
            spaceLock.unlock()
        }
    }

    /**
     * Phase 2.2: timed wait for ANY consumer progress (a discard); wakes early on [timeoutMs]
     * or [aborted]. Used by a source that finished its window and idles until the next seek.
     */
    fun awaitConsumption(timeoutMs: Long, aborted: () -> Boolean) {
        val deadline = android.os.SystemClock.uptimeMillis() + timeoutMs
        spaceLock.lock()
        try {
            while (!aborted()) {
                val remaining = deadline - android.os.SystemClock.uptimeMillis()
                if (remaining <= 0) return
                spaceAvailable.await(remaining, java.util.concurrent.TimeUnit.MILLISECONDS)
            }
        } finally {
            spaceLock.unlock()
        }
    }

    /**
     * Wakes every producer parked in awaitWritable/awaitConsumption WITHOUT changing ring
     * state (an external "look again" nudge — e.g. a seek arrived and their abort
     * predicate just flipped). Cheap: one signal, no data touched.
     */
    fun signalProducers() {
        spaceLock.lock()
        try {
            spaceAvailable.signalAll()
        } finally {
            spaceLock.unlock()
        }
    }

    /**
     * Copies [frames] frames starting at timeline frame [startFrame] into [out]; frames not
     * present are written as silence. Returns the number of REAL frames.
     */
    @Synchronized
    fun read(startFrame: Long, frames: Int, out: FloatArray, outOffsetFrames: Int = 0): Int {
        var real = 0
        for (i in 0 until frames) {
            val f = startFrame + i
            val o = (outOffsetFrames + i) * 2
            val rel = f - baseFrame
            if (rel in 0 until count) {
                val src = ((startIdx + rel.toInt()) % capacityFrames) * 2
                out[o] = buf[src]; out[o + 1] = buf[src + 1]; real++
            } else { out[o] = 0f; out[o + 1] = 0f }
        }
        if (real < frames) underrunFrames += (frames - real)
        return real
    }
}

/**
 * Streaming linear resampler (stereo). State carries across blocks: chunking the input never
 * changes the output.
 */
class LinearResampler(var ratio: Double) {
    private var pos = 0.0
    private var prevL = 0f
    private var prevR = 0f
    private var primed = false

    fun reset() { pos = 0.0; primed = false; prevL = 0f; prevR = 0f }

    /** Upper bound of output frames for [srcFrames] input frames. */
    fun maxOutFrames(srcFrames: Int): Int = (srcFrames / ratio).toInt() + 2

    /** Consumes the WHOLE input block, writes interpolated output, returns output frames. */
    fun process(src: FloatArray, srcFrames: Int, out: FloatArray, outOffsetFrames: Int = 0): Int {
        if (srcFrames <= 0) return 0
        if (!primed) { prevL = src[0]; prevR = src[1]; primed = true }
        var o = outOffsetFrames
        while (true) {
            val i = Math.floor(pos).toInt()
            if (i + 1 >= srcFrames) break
            val frac = (pos - i).toFloat()
            val aL: Float; val aR: Float
            if (i < 0) { aL = prevL; aR = prevR } else { aL = src[i * 2]; aR = src[i * 2 + 1] }
            val bL = src[(i + 1) * 2]; val bR = src[(i + 1) * 2 + 1]
            out[o * 2] = aL + (bL - aL) * frac
            out[o * 2 + 1] = aR + (bR - aR) * frac
            o++
            pos += ratio
        }
        pos -= srcFrames
        prevL = src[(srcFrames - 1) * 2]; prevR = src[(srcFrames - 1) * 2 + 1]
        return o - outOffsetFrames
    }
}

object AudioBlockMixer {
    /** One source's already-aligned block (interleaved stereo, same length as the output block). */
    class Active(val spec: AudioSourceSpec, val block: FloatArray)

    private const val GAIN_STEP = 32

    /** Mixes [frames] frames into [out] (interleaved stereo). */
    fun mix(
        out: FloatArray,
        frames: Int,
        blockStartUs: Long,
        rate: Int,
        sources: List<Active>,
        gainAt: (AudioSourceSpec, Double) -> Float = { s, rel -> s.gainAt(rel) },
        limiter: (Float) -> Float = { it },
    ) {
        java.util.Arrays.fill(out, 0, frames * 2, 0f)
        for (a in sources) {
            val spec = a.spec
            var f = 0
            while (f < frames) {
                val n = min(GAIN_STEP, frames - f)
                val relStart = (blockStartUs + AudioTime.framesToUs(f.toLong(), rate) - spec.startUs).toDouble()
                val relEnd = (blockStartUs + AudioTime.framesToUs((f + n).toLong(), rate) - spec.startUs).toDouble()
                val g0 = if (relStart < 0 || relStart > spec.durationUs) 0f else gainAt(spec, relStart)
                val g1 = if (relEnd < 0 || relEnd > spec.durationUs) 0f else gainAt(spec, relEnd)
                for (k in 0 until n) {
                    val g = g0 + (g1 - g0) * (k.toFloat() / n)
                    val idx = (f + k) * 2
                    out[idx] += a.block[idx] * g
                    out[idx + 1] += a.block[idx + 1] * g
                }
                f += n
            }
        }
        for (i in 0 until frames * 2) out[i] = limiter(out[i])
    }
}

object AudioScheduler {
    /** Sources overlapping the timeline interval [startUs, endUs). */
    fun activeIn(specs: List<AudioSourceSpec>, startUs: Long, endUs: Long): List<AudioSourceSpec> =
        specs.filter { it.startUs < endUs && it.endUs > startUs }
}
