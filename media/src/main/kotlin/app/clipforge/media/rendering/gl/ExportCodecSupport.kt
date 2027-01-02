package app.clipforge.media.rendering.gl

import android.media.MediaCodec
import app.clipforge.core.model.export.EncoderConfigPolicy
import app.clipforge.core.model.export.ExportSettings
import app.clipforge.media.export.CodecCapabilityInspector
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

    /**
     * The user-visible reason for a failed encode. Codec exceptions often carry an empty message,
     * so the exception type, failing call, codec diagnostics and output size are included.
     */
    internal fun encodeFailure(e: Exception, mime: String, width: Int, height: Int): String {
        if (e is EncodeSetupException) return e.message.orEmpty()
        if (e is EncoderSetupException) {
            val cause = e.cause as Exception
            val diagnostic = (cause as? MediaCodec.CodecException)?.diagnosticInfo.orEmpty()
            return "The video encoder could not be ${e.stage}: ${cause.javaClass.simpleName} " +
                "${cause.message.orEmpty()} $diagnostic [$mime ${width}x$height]"
        }
        val call = e.stackTrace.firstOrNull()?.methodName.orEmpty()
        val diagnostic = (e as? MediaCodec.CodecException)?.diagnosticInfo.orEmpty()
        return "Encode loop failed: ${e.javaClass.simpleName} in $call ${e.message.orEmpty()} " +
            "$diagnostic [$mime ${width}x$height]"
    }

    /**
     * A video encoder that could not be brought up. [stage] names the failing step for the user
     * ("created", "configured", "started"); [cause] is the codec's own exception.
     */
    internal class EncoderSetupException(val stage: String, codecFailure: Exception) :
        Exception(codecFailure.message, codecFailure)

    /** The encode could not be set up (no EGL context, no window surface); the message is user-facing. */
    internal class EncodeSetupException(message: String) : Exception(message)

    internal sealed class EncodeOutcome {
        object Done : EncodeOutcome()
        object Cancelled : EncodeOutcome()
        data class Failed(val reason: String, val cause: Exception?) : EncodeOutcome()
    }

    /**
     * Bridges a suspend mixdown into the blocking export path while keeping the caller's
     * [isCancelled] hook effective: a watcher coroutine cancels the block as soon as the hook
     * fires (a plain runBlocking would ignore it — exportProject is not a suspend function).
     */
    internal fun runCancellableBlocking(
        isCancelled: () -> Boolean,
        block: suspend kotlinx.coroutines.CoroutineScope.() -> Boolean,
    ): Boolean = runBlocking {
        val watcher = launch {
            while (isActive) {
                if (isCancelled()) {
                    this@runBlocking.cancel()
                    break
                }
                delay(150)
            }
        }
        try {
            block()
        } finally {
            watcher.cancel()
        }
    }

    /**
     * The codec-aligned output size plus the size-gate problem (null = fine), from the
     * SAME encoder constraints encodeVideo uses — shared so the pre-mixdown gate in
     * exportProject and the in-encode gate cannot disagree.
     */
    internal fun alignedSizeOrProblem(
        settings: ExportSettings,
        width: Int,
        height: Int,
        codecCapabilities: CodecCapabilityInspector,
    ): Triple<Int, Int, String?> {
        val videoMime = settings.codec.mimeType
        val constraints = codecCapabilities.encoderConstraintsFor(videoMime)
        // Alignment that also respects the encoder's size bounds (BUG-11): 1080 → 1072 instead
        // of 1080 → 1088 when the encoder is capped at 1080, so a legal export is never refused.
        val (alignedWidth, alignedHeight) = EncoderConfigPolicy.alignWithinLimits(
            width, height, constraints.widthAlignment, constraints.heightAlignment, constraints.limits,
        )
        val problem = settings.sizeProblemForOutputSize(
            alignedWidth, alignedHeight, encoderLimits = constraints.limits,
        )
        return Triple(alignedWidth, alignedHeight, problem)
    }

