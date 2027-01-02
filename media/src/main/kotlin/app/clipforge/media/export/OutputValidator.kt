package app.clipforge.media.export

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import app.clipforge.core.model.export.ExportExpectations
import app.clipforge.media.api.ExportValidationPort
import app.clipforge.media.api.ExportValidationResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.abs

/** Extracted facts used by the pure output-validation policy. */
data class ExportTrackInfo(
    val hasVideoTrack: Boolean = false,
    val hasAudioTrack: Boolean = false,
    val videoDurationUs: Long = 0L,
    val audioDurationUs: Long = 0L,
    val videoHasSamples: Boolean = false,
    val audioHasSamples: Boolean = false,
)

class OutputValidator(private val context: Context) : ExportValidationPort {

    /** Validates a video export using an explicit required-stream contract. */
    override suspend fun validate(
        outputUri: String,
        expectations: ExportExpectations,
    ): ExportValidationResult = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val parsedUri = Uri.parse(outputUri)
        val pathFile = when (parsedUri.scheme) {
            null -> File(outputUri)
            "file" -> parsedUri.path?.let(::File)
            else -> null
        }
        val fileExists = if (pathFile != null) {
            pathFile.isFile
        } else {
            runCatching {
                resolver.openFileDescriptor(parsedUri, "r")?.use { true } ?: false
            }.getOrDefault(false)
        }

        val problems = mutableListOf<String>()
        if (!fileExists) problems += "Output file does not exist or cannot be opened."
        if (pathFile?.isFile == true && pathFile.length() <= 0L) problems += "Output file is empty."

        val trackInfo = if (fileExists && pathFile?.length()?.let { it > 0L } != false) {
            inspectTracks(parsedUri, pathFile, problems)
        } else {
            ExportTrackInfo()
        }
        val readable = problems.none { it == "Output cannot be read." }
        OutputValidationPolicy.evaluate(
            fileExists = fileExists,
            readable = readable,
            tracks = trackInfo,
            expectations = expectations,
            initialProblems = problems,
        )
    }

    /** Backward-compatible entry point for callers that provide a tolerance directly. */
    suspend fun validate(
        outputUri: String,
        expectedDurationUs: Long,
        toleranceUs: Long = DEFAULT_TOLERANCE_US,
        expectAudio: Boolean = false,
        requireVideo: Boolean = true,
    ): ExportValidationResult = validate(
        outputUri,
        ExportExpectations(
            expectedDurationUs = expectedDurationUs,
            requireVideo = requireVideo,
            requireAudio = expectAudio,
            durationToleranceUs = toleranceUs,
        ),
    )

    private fun inspectTracks(
        uri: Uri,
        file: File?,
        problems: MutableList<String>,
    ): ExportTrackInfo {
        val extractor = MediaExtractor()
        try {
            if (file != null) extractor.setDataSource(file.absolutePath)
            else extractor.setDataSource(context, uri, null)

            var hasVideo = false
            var hasAudio = false
            var videoDurationUs = 0L
            var audioDurationUs = 0L
            var videoHasSamples = false
            var audioHasSamples = false
            for (index in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(index)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                val duration = if (format.containsKey(MediaFormat.KEY_DURATION)) {
                    format.getLong(MediaFormat.KEY_DURATION).coerceAtLeast(0L)
                } else {
                    0L
                }
                when {
                    mime.startsWith("video/") -> {
                        hasVideo = true
                        videoDurationUs = maxOf(videoDurationUs, duration)
                        if (!videoHasSamples) videoHasSamples = hasReadableSample(extractor, index)
                    }
                    mime.startsWith("audio/") -> {
                        hasAudio = true
                        audioDurationUs = maxOf(audioDurationUs, duration)
                        if (!audioHasSamples) audioHasSamples = hasReadableSample(extractor, index)
                    }
                }
            }
            return ExportTrackInfo(
                hasVideoTrack = hasVideo,
                hasAudioTrack = hasAudio,
                videoDurationUs = videoDurationUs,
                audioDurationUs = audioDurationUs,
                videoHasSamples = videoHasSamples,
                audioHasSamples = audioHasSamples,
            )
        } catch (e: Exception) {
            problems += "Output cannot be read."
            return ExportTrackInfo()
        } finally {
            runCatching { extractor.release() }
        }
    }

    /** Selects a track and actually reads its first encoded sample, not only metadata. */
    private fun hasReadableSample(extractor: MediaExtractor, trackIndex: Int): Boolean {
        return runCatching {
            extractor.selectTrack(trackIndex)
            try {
                extractor.seekTo(0L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                val sampleTrack = extractor.sampleTrackIndex
                val sampleTimeUs = extractor.sampleTime
                val sampleSize = extractor.sampleSize
                if (sampleTrack != trackIndex || sampleTimeUs < 0L ||
                    sampleSize <= 0L || sampleSize > MAX_VALIDATION_SAMPLE_BYTES
                ) {
                    return@runCatching false
                }
                val buffer = ByteBuffer.allocateDirect(sampleSize.toInt())
                extractor.readSampleData(buffer, 0) > 0
            } finally {
                runCatching { extractor.unselectTrack(trackIndex) }
            }
        }.getOrDefault(false)
    }

    companion object {
        const val DEFAULT_TOLERANCE_US = 100_000L
        private const val MAX_VALIDATION_SAMPLE_BYTES = 64L * 1024L * 1024L

        /** Delegates to the pure [ExportExpectations] math (moved to :core-model). */
        fun toleranceForFps(fps: Int): Long = ExportExpectations.toleranceForFps(fps)

        /** Delegates to the pure [ExportExpectations] math (moved to :core-model). */
        fun hardLimitForFps(frameToleranceUs: Long): Long =
            ExportExpectations.hardLimitForFps(frameToleranceUs)
    }
}

/** Pure policy so stream/duration requirements can be regression-tested without Android codecs. */
internal object OutputValidationPolicy {
    fun evaluate(
        fileExists: Boolean,
        readable: Boolean,
        tracks: ExportTrackInfo,
        expectations: ExportExpectations,
        initialProblems: List<String> = emptyList(),
    ): ExportValidationResult {
        val problems = initialProblems.toMutableList()
        if (!fileExists && problems.none { it.contains("does not exist") }) {
            problems += "Output file does not exist."
        }
        if (fileExists && !readable && problems.none { it.contains("cannot be read") }) {
            problems += "Output cannot be read."
        }
        if (expectations.requireVideo && !tracks.hasVideoTrack) {
            problems += "Expected a video track but found none."
        }
        if (expectations.requireVideo && tracks.hasVideoTrack && !tracks.videoHasSamples) {
            problems += "Video track contains no readable encoded samples."
        }
        if (expectations.requireVideo && tracks.videoDurationUs <= 0L) {
            problems += "Video track has zero or unavailable duration."
        }
        if (expectations.requireAudio && !tracks.hasAudioTrack) {
            problems += "Expected an audio track but found none."
        }
        if (expectations.requireAudio && tracks.hasAudioTrack && !tracks.audioHasSamples) {
            problems += "Audio track contains no readable encoded samples."
        }
        if (expectations.requireAudio && tracks.audioDurationUs <= 0L) {
            problems += "Audio track has zero or unavailable duration."
        }

        val durationForValidation = if (expectations.requireVideo) {
            tracks.videoDurationUs
        } else {
            tracks.audioDurationUs
        }
        val durationDiffUs = if (durationForValidation > 0L && expectations.expectedDurationUs > 0L) {
            abs(durationForValidation - expectations.expectedDurationUs)
        } else {
            0L
        }
        val withinTolerance = expectations.expectedDurationUs <= 0L ||
            (durationForValidation > 0L && durationDiffUs <= expectations.durationToleranceUs)
        val hardLimitUs = maxOf(
            expectations.durationToleranceUs,
            OutputValidator.hardLimitForFps(expectations.durationToleranceUs),
        )
        val withinHardLimit = expectations.expectedDurationUs <= 0L ||
            (durationForValidation > 0L && durationDiffUs <= hardLimitUs)
        val warnings = if (
            expectations.expectedDurationUs > 0L && durationForValidation > 0L &&
            !withinTolerance && withinHardLimit
        ) {
            listOf(
                "Output duration differs by ${durationDiffUs / 1000}ms, beyond the " +
                    "${expectations.durationToleranceUs / 1000}ms frame tolerance but within the " +
                    "${hardLimitUs / 1000}ms hard limit; the export was accepted with a warning."
            )
        } else {
            emptyList()
        }
        if (expectations.expectedDurationUs > 0L && durationForValidation > 0L && !withinHardLimit) {
            val diffUs = durationDiffUs
            // WHICH track terminated early (item 5 diagnostics): the per-track durations are compared
            // against the expectation so the failure names the short track, not just the aggregate.
            val framePeriodUs = ExportFrameGrid.frameDurationUs(expectations.frameRate)
            val videoShort = tracks.hasVideoTrack &&
                (expectations.expectedDurationUs - tracks.videoDurationUs) > framePeriodUs
            val audioShort = tracks.hasAudioTrack &&
                (expectations.expectedDurationUs - tracks.audioDurationUs) > framePeriodUs
            val trackDiag = when {
                videoShort && audioShort ->
                    "Both tracks terminated early: video ${tracks.videoDurationUs / 1000}ms, " +
                        "audio ${tracks.audioDurationUs / 1000}ms."
                videoShort ->
                    "The VIDEO track terminated early: ${tracks.videoDurationUs / 1000}ms of video " +
                        "was muxed."
                audioShort ->
                    "The AUDIO track terminated early: ${tracks.audioDurationUs / 1000}ms of audio " +
                        "was muxed, truncating the file."
                else -> ""
            }
            problems += "Output duration ${durationForValidation / 1000}ms differs from expected " +
                "${expectations.expectedDurationUs / 1000}ms beyond the " +
                "${hardLimitUs / 1000}ms hard export limit (difference ${diffUs / 1000}ms)." +
                if (trackDiag.isNotBlank()) " $trackDiag" else ""
        }

        return ExportValidationResult(
            fileExists = fileExists,
            readable = readable,
            durationUs = maxOf(tracks.videoDurationUs, tracks.audioDurationUs),
            expectedDurationUs = expectations.expectedDurationUs,
            hasVideo = tracks.hasVideoTrack,
            hasAudio = tracks.hasAudioTrack,
            videoDurationUs = tracks.videoDurationUs,
            audioDurationUs = tracks.audioDurationUs,
            hasVideoSamples = tracks.videoHasSamples,
            hasAudioSamples = tracks.audioHasSamples,
            withinTolerance = withinTolerance,
            withinHardLimit = withinHardLimit,
            requireVideo = expectations.requireVideo,
            requireAudio = expectations.requireAudio,
            problems = problems,
            warnings = warnings,
        )
    }
}
