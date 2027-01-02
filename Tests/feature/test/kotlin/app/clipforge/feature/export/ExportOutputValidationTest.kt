package app.clipforge.feature.export

import app.clipforge.core.model.export.ExportExpectations
import app.clipforge.media.api.ExportValidationPort
import app.clipforge.media.api.ExportValidationResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 3: validation is a separate stage with clear accept/reject verdicts. */
class ExportOutputValidationTest {

    private class FakeValidator(private val result: ExportValidationResult) : ExportValidationPort {
        var capturedExpectations: ExportExpectations? = null

        override suspend fun validate(
            outputUri: String,
            expectations: ExportExpectations,
        ): ExportValidationResult {
            capturedExpectations = expectations
            return result
        }
    }

    private fun result(
        durationUs: Long = 10_000_000L,
        problems: List<String> = emptyList(),
        warnings: List<String> = emptyList(),
        withinHardLimit: Boolean = true,
        hasAudio: Boolean = true,
        hasAudioSamples: Boolean = true,
        requireAudio: Boolean = false,
    ) = ExportValidationResult(
        fileExists = true,
        readable = true,
        durationUs = durationUs,
        expectedDurationUs = 10_000_000L,
        hasVideo = true,
        hasAudio = hasAudio,
        videoDurationUs = durationUs,
        audioDurationUs = durationUs,
        hasVideoSamples = true,
        hasAudioSamples = hasAudioSamples,
        withinTolerance = withinHardLimit,
        withinHardLimit = withinHardLimit,
        requireVideo = true,
        requireAudio = requireAudio,
        problems = problems,
        warnings = warnings,
    )

    @Test
    fun `valid video passes with the reported warnings and expectations`() = runBlocking {
        val validator = FakeValidator(result(warnings = listOf("soft encoder warning")))
        val verdict = ExportOutputValidation(validator).validate(
            outputPath = "/tmp/out.mp4",
            expectedDurationUs = 10_000_000L,
            frameRate = 30,
            requireAudio = false,
        )

        assertTrue(verdict is ExportOutputValidation.Verdict.Accepted)
        assertEquals(
            listOf("soft encoder warning"),
            (verdict as ExportOutputValidation.Verdict.Accepted).warnings,
        )
        val expectations = validator.capturedExpectations!!
        assertTrue(expectations.requireVideo)
        assertFalse(expectations.requireAudio)
        assertEquals(30, expectations.frameRate)
        assertEquals(10_000_000L, expectations.expectedDurationUs)
    }

    @Test
    fun `small duration drift is accepted with a warning, not a failure`() = runBlocking {
        val validator = FakeValidator(
            result(
                durationUs = 9_600_000L, // 400 ms inside the 1 s hard bound
                problems = listOf("Output duration 9.6 s is shorter than the timeline 10.0 s"),
                withinHardLimit = false,
            ),
        )
        val verdict = ExportOutputValidation(validator).validate(
            "/tmp/out.mp4", 10_000_000L, 30, requireAudio = false,
        )

        assertTrue(verdict is ExportOutputValidation.Verdict.Accepted)
        val warnings = (verdict as ExportOutputValidation.Verdict.Accepted).warnings
        assertEquals(
            listOf("Duration differs from the timeline by 400 ms; the file was kept."),
            warnings,
        )
    }

    @Test
    fun `duration drift beyond the 1 s hard bound is rejected`() = runBlocking {
        val validator = FakeValidator(
            result(
                durationUs = 8_900_000L,
                problems = listOf("Output duration 8.9 s is shorter than the timeline 10.0 s"),
                withinHardLimit = false,
            ),
        )
        val verdict = ExportOutputValidation(validator).validate(
            "/tmp/out.mp4", 10_000_000L, 30, requireAudio = false,
        )

        assertTrue(verdict is ExportOutputValidation.Verdict.Rejected)
        assertTrue(
            (verdict as ExportOutputValidation.Verdict.Rejected).reason
                .startsWith("Exported file failed validation:"),
        )
    }

    @Test
    fun `a non-duration problem is rejected even for small drift`() = runBlocking {
        val validator = FakeValidator(
            result(
                durationUs = 9_900_000L,
                problems = listOf("Video track is missing", "Output duration differs"),
                withinHardLimit = false,
            ),
        )
        val verdict = ExportOutputValidation(validator).validate(
            "/tmp/out.mp4", 10_000_000L, 30, requireAudio = false,
        )

        assertTrue(verdict is ExportOutputValidation.Verdict.Rejected)
        assertTrue(
            (verdict as ExportOutputValidation.Verdict.Rejected).reason.contains("Video track is missing"),
        )
    }

    @Test
    fun `required audio missing rejects the output`() = runBlocking {
        val validator = FakeValidator(
            result(hasAudio = false, hasAudioSamples = false, requireAudio = true),
        )
        val verdict = ExportOutputValidation(validator).validate(
            "/tmp/out.mp4", 10_000_000L, 30, requireAudio = true,
        )

        assertTrue(verdict is ExportOutputValidation.Verdict.Rejected)
    }
}
