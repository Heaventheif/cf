package app.clipforge.media.export

import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.ProjectMetadata
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import app.clipforge.core.model.export.ExportSettings
import app.clipforge.core.model.export.BackendResult

class ExportEngineTest {
    private val project = EditorProject(metadata = ProjectMetadata("p", "t", 0L, 0L))
    private val out = File.createTempFile("engine", ".mp4")

    private class Fake(
        override val id: app.clipforge.media.api.ExportBackendKind,
        private val result: () -> BackendResult,
    ) : ExportBackend {
        var calls = 0
        override suspend fun export(
            project: EditorProject, settings: ExportSettings, output: File,
            onProgress: (Float) -> Unit, isCancelled: () -> Boolean,
        ): BackendResult { calls++; return result() }
    }

    private fun routing(b: app.clipforge.media.api.ExportBackendKind) = app.clipforge.media.api.ExportRoute(b, "test")
    private val T = app.clipforge.media.api.ExportBackendKind.TRANSFORMER
    private val G = app.clipforge.media.api.ExportBackendKind.GL_COMPOSITION

    @Test
    fun `transformer failure falls back to GL and succeeds`() = runTest {
        val t = Fake(T) { BackendResult.Failure("codec boom") }
        val g = Fake(G) { BackendResult.Success }
        var notified = false
        val run = ExportEngine(mapOf(T to t, G to g)).run(
            routing(T), project, ExportSettings(), out, {}, { false },
            onFallback = { _, _, _ -> notified = true },
        )
        assertEquals(BackendResult.Success, run.result)
        assertEquals(G, run.backendUsed)
        assertTrue(notified)
        assertEquals(1, g.calls)
    }

    @Test
    fun `both failing reports both reasons`() = runTest {
        val run = ExportEngine(mapOf(
            T to Fake(T) { BackendResult.Failure("a") },
            G to Fake(G) { BackendResult.Failure("b") },
        )).run(routing(T), project, ExportSettings(), out, {}, { false })
        val f = run.result as BackendResult.Failure
        assertTrue(f.reason.contains("a") && f.reason.contains("b"))
    }

    @Test
    fun `GL failure never falls back to transformer`() = runTest {
        val t = Fake(T) { BackendResult.Success }
        val run = ExportEngine(mapOf(T to t, G to Fake(G) { BackendResult.Failure("gl") }))
            .run(routing(G), project, ExportSettings(), out, {}, { false })
        assertTrue(run.result is BackendResult.Failure)
        assertEquals(0, t.calls)
    }

    @Test
    fun `thrown exception becomes a failure and still falls back`() = runTest {
        val run = ExportEngine(mapOf(
            T to Fake(T) { throw IllegalStateException("kaboom") },
            G to Fake(G) { BackendResult.Success },
        )).run(routing(T), project, ExportSettings(), out, {}, { false })
        assertEquals(BackendResult.Success, run.result)
    }
}
