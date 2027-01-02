package app.clipforge.media.export

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import app.clipforge.core.model.export.ExportExpectations

class OutputValidatorPolicyTest {
    private val expectedDurationUs = 5_000_000L
    private val expectations = ExportExpectations(
        expectedDurationUs = expectedDurationUs,
        frameRate = 30,
        requireVideo = true,
        requireAudio = false,
    )

    private fun validate(
        tracks: ExportTrackInfo,
        required: ExportExpectations = expectations,
        fileExists: Boolean = true,
        readable: Boolean = true,
    ) = OutputValidationPolicy.evaluate(fileExists, readable, tracks, required)

    private fun video(
        durationUs: Long = expectedDurationUs,
        hasSamples: Boolean = true,
        audio: Boolean = false,
        audioDurationUs: Long = if (audio) durationUs else 0L,
        audioHasSamples: Boolean = audio,
    ) = ExportTrackInfo(
        hasVideoTrack = true,
        hasAudioTrack = audio,
        videoDurationUs = durationUs,
        audioDurationUs = audioDurationUs,
        videoHasSamples = hasSamples,
        audioHasSamples = audioHasSamples,
    )

    @Test
    fun `valid video and audio output is accepted`() {
        val result = validate(video(audio = true), expectations.copy(requireAudio = true))
        assertTrue(result.isValid)
        assertTrue(result.hasVideoSamples)
        assertTrue(result.hasAudioSamples)
        assertTrue(result.videoDurationUs > 0L)
        assertTrue(result.audioDurationUs > 0L)
    }

    @Test
    fun `valid video without optional audio is accepted`() {
        assertTrue(validate(video()).isValid)
    }

    @Test
    fun `audio only output is rejected when video is required`() {
        val result = validate(
            ExportTrackInfo(
                hasAudioTrack = true,
                audioDurationUs = expectedDurationUs,
                audioHasSamples = true,
            ),
        )
        assertFalse(result.isValid)
        assertTrue(result.problems.any { it.contains("video track") })
    }

    @Test
    fun `missing video track is rejected`() {
        val result = validate(ExportTrackInfo())
        assertFalse(result.isValid)
        assertTrue(result.problems.any { it.contains("video track") })
    }

    @Test
    fun `declared video track without readable samples is rejected`() {
        val result = validate(video(hasSamples = false))
        assertFalse(result.isValid)
        assertTrue(result.problems.any { it.contains("samples") })
    }

    @Test
    fun `zero duration video is rejected`() {
        val result = validate(video(durationUs = 0L))
        assertFalse(result.isValid)
        assertTrue(result.problems.any { it.contains("zero") })
    }

    @Test
    fun `truncated video is rejected by its own track duration`() {
        val result = validate(video(durationUs = 4_500_000L, audio = true, audioDurationUs = expectedDurationUs))
        assertFalse(result.isValid)
        assertTrue(result.audioDurationUs == expectedDurationUs)
        assertTrue(result.problems.any { it.contains("duration") })
    }

    @Test
    fun `duration mismatch beyond the hard limit is rejected`() {
        val result = validate(video(durationUs = 4_500_000L))
        assertFalse(result.isValid)
        assertFalse(result.withinTolerance)
        assertFalse(result.withinHardLimit)
    }

    @Test
    fun `required audio missing is rejected`() {
        val result = validate(video(), expectations.copy(requireAudio = true))
        assertFalse(result.isValid)
        assertTrue(result.problems.any { it.contains("audio track") })
    }

    @Test
    fun `duration within frame aware tolerance is accepted`() {
        val result = validate(video(durationUs = expectedDurationUs - 50_000L))
        assertTrue(result.withinTolerance)
        assertTrue(result.withinHardLimit)
        assertTrue(result.isValid)
    }

    @Test
    fun `small duration drift beyond frame tolerance is accepted with warning`() {
        val result = validate(video(durationUs = expectedDurationUs - 150_000L))
        assertFalse(result.withinTolerance)
        assertTrue(result.withinHardLimit)
        assertTrue(result.isValid)
        assertTrue(result.warnings.single().contains("accepted with a warning"))
    }

    @Test
    fun `hard limit calculation saturates for very large tolerances`() {
        assertTrue(OutputValidator.hardLimitForFps(Long.MAX_VALUE) == 1_000_000L)
    }

    @Test
    fun `unreadable or nonexistent output is rejected`() {
        assertFalse(validate(video(), fileExists = false).isValid)
        assertFalse(validate(video(), readable = false).isValid)
    }
}
