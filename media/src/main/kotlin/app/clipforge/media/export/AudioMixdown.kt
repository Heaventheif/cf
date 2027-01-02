package app.clipforge.media.export

import android.content.Context
import app.clipforge.core.model.media.AudioSampleRate
import app.clipforge.core.model.project.EffectInstance
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.Keyframe
import app.clipforge.core.model.timeline.TimelineRenderPlan
import app.clipforge.media.api.AudioSourceException
import app.clipforge.media.audio.dsp.AudioDspChain
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile

/**
 * Renders ALL audio of the timeline (video clips' own audio, detached audio, music tracks)
 * into one [AudioSampleRate.HZ] (48 kHz) stereo 16-bit WAV, honouring placement, speed,
 * volume, fades and mute.
 *
 * This object keeps the public audio-mixdown entry points. The pipeline is split into
 * [AudioMixPlanner] (contributions), [AudioContributionDecoder] (platform decode),
 * [AudioMixResampler] / [AntiAliasFilter] (rate conversion and gain) and
 * [AudioMixAccumulator] (float sum and WAV finalization).
 */
object AudioMixdown {

    /**
     * P2.10: fallback sample rate when a malformed track format omits KEY_SAMPLE_RATE (the
     * guarded read never crashes on such files — the format-change callback usually replaces
     * it with the decoder's real value immediately after configure).
     */
    internal const val DEFAULT_SRC_RATE = 48_000

    /** One audio source placed on the OUTPUT timeline (gaps already removed). */
    data class Contribution(
        val uri: String,
        val sourceInUs: Long,
        val sourceOutUs: Long,
        val startUs: Long,
        val durationUs: Long,
        val speed: Double,
        val volume: Double,
        val fadeInUs: Long = 0L,
        val fadeOutUs: Long = 0L,
        /**
         * True when the project REQUIRES this source to produce audio — an explicit audio-track clip,
         * or a video whose probe metadata said it has audio.
         */
        /** Fade curve name (FadeShape); null = linear. */
        val fadeShape: String? = null,
        val required: Boolean = false,
        /** Human-readable name for error messages (failures are named). */
        val label: String = "",
        /** VOLUME keyframes (3.7a): clip-local, 0..1 multiplier envelope. */
        val volumeKeyframes: List<Keyframe>? = null,
        /**
         * AUDIO effects of the clip in its own order (resolved through AudioEffectBinding, the
         * same resolver the preview uses). Empty = the no-effects path, which stays bit-identical.
         */
        val dspEffects: List<EffectInstance> = emptyList(),
    )

    /**
     * Phase 2.3: the box-filter window for the anti-alias pre-filter — the number of source
     * samples one output sample skips (source samples per output sample), bounded so extreme
     * speeds cost at most 64 adds per sample. 1 = bypass (no downsampling, old behavior).
     */
    internal fun antiAliasWindow(srcStepPerOut: Double): Int =
        AudioMixResampler.antiAliasWindow(srcStepPerOut)

    /**
     * Linear gain at [relUs] microseconds into the clip — DELEGATES to the shared
     * VolumeGainCurve (the SAME curve the preview mixer uses, gain = volume × fadeIn × fadeOut ×
     * VOLUME-keyframe envelope).
     */
    fun gainAt(relUs: Double, c: Contribution): Float =
        AudioMixResampler.gainAt(relUs, c)

    /**
     * ONE resampling span of the contribution decoder, extracted verbatim so the source-rate
     * conversion is pure and JVM-testable. [dsp] (null / empty = bypass) is the contribution's
     * audio effect chain, shared by every span of the same contribution.
     */
    internal fun resampleSpan(
        c: Contribution,
        outIndex: Long,
        endOutIndex: Long,
        speed: Double,
        input: AudioMixResampler.SpanInput,
        dsp: AudioDspChain? = null,
        emit: (index: Long, l: Float, r: Float) -> Unit,
    ): Long = AudioMixResampler.resampleSpan(c, outIndex, endOutIndex, speed, input, dsp, emit)

    /**
     * Final-stage limiter applied ONCE to the finished mix. Samples at or below the soft knee
     * pass bit-exact; above it the overshoot is squeezed smoothly (tanh) so |result| never
     * exceeds 1.0.
     */
    fun softLimit(sample: Float): Float = AudioMixAccumulator.softLimit(sample)

    /** Builds the timeline's audio mix plan; see [AudioMixPlanner.contributionsFor]. */
    fun contributionsFor(project: EditorProject, plan: TimelineRenderPlan): List<Contribution> =
        AudioMixPlanner.contributionsFor(project, plan)

    /** True when the timeline is expected to produce an audio track; see [AudioMixPlanner.expectsAudio]. */
    fun expectsAudio(project: EditorProject, plan: TimelineRenderPlan): Boolean =
        AudioMixPlanner.expectsAudio(project, plan)

    /** @return true when at least one clip produced audio (the WAV exists), false otherwise. */
    suspend fun render(
        context: Context,
        items: List<Contribution>,
        totalDurationUs: Long,
        output: File,
    ): Boolean = withContext(Dispatchers.IO) {
        if (items.isEmpty() || totalDurationUs <= 0L) return@withContext false
        // totalFrames used truncating division (us × HZ / 1e6) — a timeline of e.g. 2_999_999 µs
        // produced 143_999 frames instead of 144_000, and the WAV was one frame SHORTER than the
        // timeline (the muxer then truncated the file's duration to the audio track's length).
        val totalFrames = ExportFrameGrid.audioSamplesFor(totalDurationUs, AudioSampleRate.HZ)
        if (totalFrames <= 0L) return@withContext false

        // Mix in 32-bit FLOAT, not 16-bit: overlapping loud clips can sum far past full scale and a
        // 16-bit carrier forced per-sample halving or clipping (audible zipper distortion).
        val accFile = File(output.path + ".acc")
        var wrote = false
        val acc = RandomAccessFile(accFile, "rw")
        try {
            AudioMixAccumulator.prepare(acc, totalFrames)
            for (c in items) {
                currentCoroutineContext().ensureActive()
                if (c.durationUs <= 0L || c.sourceOutUs <= c.sourceInUs) continue
                // Decode failures are LOUD. A source that FAILS to decode (or a
                // REQUIRED source without an audio track) throws and fails the
                // export with the source named, rather than shipping a silent
                // video.
                val name = c.label.ifBlank { c.uri }
                val ok = try {
                    AudioContributionDecoder.decode(context, c, acc, totalFrames)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: AudioSourceException) {
                    throw e
                } catch (e: Exception) {
                    throw AudioSourceException(
                        "Audio source '$name' failed to decode: ${e.message}", e,
                    )
                }
                if (ok) wrote = true
            }
            if (wrote) finalizeWav(acc, output, totalFrames)
        } finally {
            runCatching { acc.close() }
            accFile.delete()
        }
        if (!wrote) output.delete()
        wrote
    }

    /**
     * Adds [count] stereo frames of [src] into the 32-bit float accumulator at [startFrame]. A
     * pure float sum: nothing is clamped, limited or rescaled here.
     */
    internal fun accumulate(acc: RandomAccessFile, startFrame: Long, src: FloatArray, count: Int) =
        AudioMixAccumulator.accumulate(acc, startFrame, src, count)

    /**
     * Converts the float accumulator to the 16-bit WAV in ONE streaming pass, applying [softLimit]
     * to every sample (identity below the knee).
     */
    internal fun finalizeWav(acc: RandomAccessFile, output: File, totalFrames: Long) =
        AudioMixAccumulator.finalizeWav(acc, output, totalFrames)
}
