package app.clipforge.media.export

/** ExportTelemetry: per-track counters + the final report, pure Kotlin. */
class ExportTelemetry(
    val targetFps: Int,
    val expectedDurationUs: Long,
    val expectedFrames: Long,
) {
    var framesRendered: Long = 0L
    var framesDuplicated: Long = 0L
    var framesDropped: Long = 0L

    /** Video track duration actually muxed (last PTS + frame period). */
    var videoDurationUs: Long = 0L
    /** Audio track duration actually muxed. */
    var audioDurationUs: Long = 0L
    /** Audio samples written (silence padding included). */
    var audioSamplesWritten: Long = 0L
    var silencePcmMs: Long = 0L

    fun onFrameRendered(ptsUs: Long) {
        framesRendered++
        videoDurationUs = maxOf(videoDurationUs, ptsUs + ExportFrameGrid.frameDurationUs(targetFps))
    }

    fun onSourceFrameDuplicated() { framesDuplicated++ }

    fun onSourceFrameDropped() { framesDropped++ }

    fun onAudioWritten(samples: Long, sampleRate: Int) {
        audioSamplesWritten += samples
        audioDurationUs = maxOf(
            audioDurationUs,
            ExportFrameGrid.audioPtsUs(audioSamplesWritten, sampleRate),
        )
    }

    fun onSilencePadded(pcmMs: Long) { silencePcmMs += pcmMs }

    /**
     * The diagnostic line naming the track that terminated early, or null when both tracks match.
     * Diff threshold: one frame period (the only rounding a CFR grid legitimately introduces).
     */
    fun earlyTerminatedTrack(): String? {
        val frame = ExportFrameGrid.frameDurationUs(targetFps)
        val vDiff = expectedDurationUs - videoDurationUs
        val aDiff = expectedDurationUs - audioDurationUs
        val videoShort = vDiff > frame
        val audioShort = audioDurationUs > 0L && aDiff > frame
        return when {
            videoShort && audioShort ->
                "both tracks terminated early " +
                    "(video ${videoDurationUs / 1000}ms, audio ${audioDurationUs / 1000}ms, " +
                    "expected ${expectedDurationUs / 1000}ms)"
            videoShort ->
                "video track terminated early " +
                    "(${videoDurationUs / 1000}ms vs expected ${expectedDurationUs / 1000}ms; " +
                    "${framesRendered}/${expectedFrames} frames rendered, " +
                    "${framesDuplicated} duplicated, ${framesDropped} dropped)"
            audioShort ->
                "audio track terminated early " +
                    "(${audioDurationUs / 1000}ms vs expected ${expectedDurationUs / 1000}ms)"
            else -> null
        }
    }

    /** Human-readable summary logged at the end of every export. */
    fun report(): String =
        "export telemetry: target=${targetFps}fps expected=${expectedFrames} frames " +
            "(${expectedDurationUs / 1000}ms); rendered=$framesRendered " +
            "(dup=$framesDuplicated, drop=$framesDropped); " +
            "videoTrack=${videoDurationUs / 1000}ms; audioTrack=${audioDurationUs / 1000}ms " +
            "(${audioSamplesWritten} samples, ${silencePcmMs}ms silence padded)"
}
