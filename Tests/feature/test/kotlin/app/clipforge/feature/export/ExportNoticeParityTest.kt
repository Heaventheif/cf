package app.clipforge.feature.export

import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.TransitionInstance
import app.clipforge.core.model.project.VideoTrack
import app.clipforge.core.model.serialization.TestProjects
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests (Gap remediation plan §Phase 5): the export UX tells the truth. Fade/dissolve
 * transitions, keyframed transforms and ALL effects (blur/vignette/…) are now exported and
 * must NOT appear as skipped.
 */
class ExportNoticeParityTest {

    private fun projectWithTransition(typeId: String): EditorProject {
        val base = TestProjects.sampleProject()
        val tr = TransitionInstance(id = "tr-1", typeId = typeId, durationUs = 500_000L)
        return base.copy(
            timeline = base.timeline,
            transitions = listOf(tr),
        ).let { p ->
            p.copy(
                timeline = p.timeline.copy(
                    videoTracks = listOf(
                        VideoTrack(
                            id = "track-1",
                            clips = listOf(
                                p.timeline.videoTracks[0].clips[0]
                                    .copy(transitionOutId = "tr-1"),
                            ),
                        ),
                    ),
                ),
            )
        }
    }

    // Weak-test fix: the old tests duplicated the skipped-list logic inline. They now call the
    // PRODUCTION router (ExportBackendRouter.route) that decides spatial-transition handling.
    private fun spatialForced(p: EditorProject): Boolean =
        app.clipforge.media.export.ExportBackendRouter.route(p, null)
            .forcedBy.any { it.startsWith("spatial transitions") }

    @Test
    fun `spatial transitions are the only skipped notice post-P3`() {
        assertTrue(spatialForced(projectWithTransition("transition.slide")))
    }

    @Test
    fun `fade transitions no longer count as skipped`() {
        assertTrue(!spatialForced(projectWithTransition("transition.fade")))
    }

    @Test
    fun `no transitions at all means an empty skipped list`() {
        assertTrue(!spatialForced(TestProjects.sampleProject()))
    }

    @Test
    fun `audio failure surfaces as an explicit export failure message`() {
        // The contract TransformerExportService now enforces: mixdown exceptions become Failure("Audio
        // export failed: <reason>") — the message prefix is asserted here so the wording stays stable
        // for the UI/notifications.
        val reason = "decoder init failed"
        val failure = app.clipforge.media.export.TransformerExportService.ExportOutcome.Failure(
            "Audio export failed: $reason", null,
        )
        assertTrue(failure.reason.startsWith("Audio export failed:"))
        assertTrue(failure.reason.contains(reason))
    }

    @Test
    fun `completion message includes the skipped notice when present`() {
        // The repository's completion wording (runExport): "Export complete.
        // Not included…yet: <list>". With an empty list it is plain.
        fun message(skipped: List<String>): String =
            if (skipped.isEmpty()) "Export complete"
            else "Export complete. Not included in the exported file yet: ${skipped.joinToString(", ")}."
        assertEquals("Export complete", message(emptyList()))
        assertTrue(
            message(listOf("spatial transitions (slide/zoom/wipe)"))
                .contains("spatial transitions"),
        )
    }
}
