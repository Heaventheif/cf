package app.clipforge.feature.export

import app.clipforge.core.model.export.ExportErrorCodes
import app.clipforge.media.api.ExportBackendKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 2: pure export presentation state mapping (no Compose, no Android runtime). */
class ExportUiStateTest {

    private fun repoState(
        state: ExportRepository.State = ExportRepository.State.IDLE,
        projectId: String? = null,
    ) = ExportRepository.ExportState(state = state, projectId = projectId)

    @Test
    fun `own project state is carried to the screen`() {
        val raw = ExportRepository.ExportState(
            state = ExportRepository.State.RUNNING,
            progress = 0.5f,
            message = "Exporting",
            projectId = "project-1",
            backend = ExportBackendKind.GL_COMPOSITION,
            startedAtMs = 42L,
        )
        val ui = raw.toUiState("project-1")
        assertEquals(ExportRepository.State.RUNNING, ui.phase)
        assertEquals(0.5f, ui.progress)
        assertEquals("Exporting", ui.message)
        assertEquals(ExportBackendKind.GL_COMPOSITION, ui.backend)
        assertEquals(42L, ui.startedAtMs)
        assertTrue(ui.running)
        assertFalse(ui.otherProjectRunning)
    }

    @Test
    fun `foreign terminal outcome is masked to idle`() {
        val raw = repoState(ExportRepository.State.COMPLETED, "other-project")
        val ui = raw.toUiState("project-1")
        assertEquals(ExportRepository.State.IDLE, ui.phase)
        assertNull(ui.outputFileUri)
        assertNull(ui.backend)
        assertTrue(ui.warnings.isEmpty())
        assertFalse(ui.running)
        assertFalse(ui.otherProjectRunning)
    }

    @Test
    fun `foreign running export is masked but reported as other running`() {
        val raw = ExportRepository.ExportState(
            state = ExportRepository.State.RUNNING,
            projectId = "other-project",
        )
        val ui = raw.toUiState("project-1")
        assertEquals(ExportRepository.State.IDLE, ui.phase)
        assertFalse(ui.running)
        assertTrue(ui.otherProjectRunning)
    }

    @Test
    fun `stable error codes map to localized resources and unknown codes fall back`() {
        assertEquals(
            app.clipforge.feature.R.string.export_error_storage_space,
            exportErrorRes(ExportErrorCodes.STORAGE_SPACE),
        )
        assertEquals(
            app.clipforge.feature.R.string.export_error_audio_failed,
            exportErrorRes(ExportErrorCodes.AUDIO_SOURCE_DECODE),
        )
        assertNull(exportErrorRes("some.unknown.code"))
        assertNull(exportErrorRes(null))
    }

    @Test
    fun `backend label resource reflects the backend that ran`() {
        assertEquals(
            app.clipforge.feature.R.string.backend_gl,
            exportBackendLabelRes(ExportBackendKind.GL_COMPOSITION),
        )
        assertEquals(
            app.clipforge.feature.R.string.backend_transformer,
            exportBackendLabelRes(ExportBackendKind.TRANSFORMER),
        )
        assertNull(exportBackendLabelRes(null))
    }
}
