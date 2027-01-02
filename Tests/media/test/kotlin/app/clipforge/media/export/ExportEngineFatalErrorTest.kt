package app.clipforge.media.export

import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.project.ProjectMetadata
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import app.clipforge.core.model.export.ExportSettings
import app.clipforge.core.model.export.BackendResult

/**
 * Area F regression: fatal JVM errors (Error, not Exception) propagate out of the engine —
 * they are NOT reported as ordinary export failures and never trigger the GL fallback retry.
 * CancellationException also propagates untouched. Ordinary exceptions remain retryable
 * failures (the existing behavior the fallback flow depends on).
 */
class ExportEngineFatalErrorTest {

    private val project = EditorProject(metadata = ProjectMetadata("p", "t", 0L, 0L))
    private val out = File.createTempFile("engine-fatal", ".mp4")

    private class Fake(
        override val id: app.clipforge.media.api.ExportBackendKind,
        private val body: () -> BackendResult,
    ) : ExportBackend {
        var calls = 0
        override suspend fun export(
            project: EditorProject, settings: ExportSettings, output: File,
            onProgress: (Float) -> Unit, isCancelled: () -> Boolean,
        ): BackendResult {
            calls++
            return body()
        }
    }

    private fun routing(b: app.clipforge.media.api.ExportBackendKind) = app.clipforge.media.api.ExportRoute(b, "test")
    private val transformerBackend = app.clipforge.media.api.ExportBackendKind.TRANSFORMER
    private val glBackend = app.clipforge.media.api.ExportBackendKind.GL_COMPOSITION

    @Test
    fun `OutOfMemoryError propagates and never falls back`() = runTest {
        val t = Fake(transformerBackend) { throw OutOfMemoryError("heap exhausted") }
        val g = Fake(glBackend) { BackendResult.Success }
        try {
            ExportEngine(mapOf(transformerBackend to t, glBackend to g)).run(
                routing(transformerBackend), project, ExportSettings(), out, {}, { false },
            )
            fail("Expected the OutOfMemoryError to propagate")
        } catch (e: OutOfMemoryError) {
            assertEquals("heap exhausted", e.message)
        }
        assertEquals("the fatal error must abort before the fallback retry", 0, g.calls)
    }

    @Test
    fun `LinkageError propagates as a fatal error`() = runTest {
        try {
            ExportEngine(mapOf(transformerBackend to Fake(transformerBackend) { throw LinkageError("missing codec class") }))
                .run(routing(transformerBackend), project, ExportSettings(), out, {}, { false })
            fail("Expected the LinkageError to propagate")
        } catch (e: LinkageError) {
            assertEquals("missing codec class", e.message)
        }
    }

    @Test
    fun `CancellationException propagates untouched`() = runTest {
        try {
            ExportEngine(mapOf(transformerBackend to Fake(transformerBackend) { throw CancellationException("user cancelled") }))
                .run(routing(transformerBackend), project, ExportSettings(), out, {}, { false })
            fail("Expected the CancellationException to propagate")
        } catch (e: CancellationException) {
            assertEquals("user cancelled", e.message)
        }
    }

    @Test
    fun `ordinary exception is still a retryable failure with fallback`() = runTest {
        // The pre-existing contract (ExportEngineTest covers it too): Exception → Failure,
        // the Transformer→GL fallback runs.
        val run = ExportEngine(mapOf(
            transformerBackend to Fake(transformerBackend) { throw IllegalStateException("codec bug") },
            glBackend to Fake(glBackend) { BackendResult.Success },
        )).run(routing(transformerBackend), project, ExportSettings(), out, {}, { false })
        assertEquals(BackendResult.Success, run.result)
        assertEquals(glBackend, run.backendUsed)
    }

    @Test
    fun `failed backend result still falls back (regression guard)`() = runTest {
        val run = ExportEngine(mapOf(
            transformerBackend to Fake(transformerBackend) { BackendResult.Failure("backend said no") },
            glBackend to Fake(glBackend) { BackendResult.Success },
        )).run(routing(transformerBackend), project, ExportSettings(), out, {}, { false })
        assertEquals(BackendResult.Success, run.result)
        assertTrue(run.attempts.isNotEmpty())
    }
}
