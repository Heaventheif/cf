package app.clipforge.feature.export

import app.clipforge.core.model.export.BackendResult
import app.clipforge.core.model.export.ExportSettings
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.serialization.TestProjects
import app.clipforge.media.api.ExportBackendKind
import app.clipforge.media.api.ExportRoute
import app.clipforge.media.api.ExportRun
import app.clipforge.media.api.ExportServicePort
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Phase 3: execution owns engine invocation, progress throttling and fallback reset. */
class ExportExecutionTest {

    private class FakeEngine(
        private val emit: (onProgress: (Float) -> Unit, onFallback: (String) -> Unit) -> Unit,
        private val result: BackendResult = BackendResult.Success,
    ) : ExportServicePort {
        var fallbackSeen = 0

        override suspend fun run(
            routing: ExportRoute,
            project: EditorProject,
            settings: ExportSettings,
            output: File,
            onProgress: (Float) -> Unit,
            isCancelled: () -> Boolean,
            onFallback: (ExportBackendKind, ExportBackendKind, String) -> Unit,
        ): ExportRun {
            emit(onProgress) { reason ->
                fallbackSeen++
                onFallback(ExportBackendKind.TRANSFORMER, ExportBackendKind.GL_COMPOSITION, reason)
            }
            return ExportRun(
                result = result,
                backendUsed = ExportBackendKind.GL_COMPOSITION,
                attempts = emptyList(),
            )
        }
    }

    private val routing = ExportRoute(ExportBackendKind.TRANSFORMER, "route")
    private val project = TestProjects.sampleProject()

    @Test
    fun `progress is throttled by first frame, whole percent and elapsed time`() = runBlocking {
        val engine = FakeEngine(emit = { onProgress, _ ->
            onProgress(0.0f)    // first frame -> emit
            onProgress(0.001f)  // same percent, no time -> skip
            onProgress(0.02f)   // new whole percent -> emit
            onProgress(0.025f)  // same percent, no time -> skip
            onProgress(0.03f)   // new whole percent -> emit
        })
        val emitted = mutableListOf<Float>()
        val execution = ExportExecution(engine, clock = { 0L })

        execution.run(
            routing, project, ExportSettings(), File("out.mp4"),
            isCancelled = { false },
            onProgress = { emitted += it },
            onFallback = {},
        )

        assertEquals(listOf(0.0f, 0.02f, 0.03f), emitted)
    }

    @Test
    fun `fallback resets the throttle so the first frame after retry is reported`() = runBlocking {
        val engine = FakeEngine(emit = { onProgress, onFallback ->
            onProgress(0.5f)
            onFallback("gl failed")
            onProgress(0.5f)    // must emit again after the fallback reset
        })
        val emitted = mutableListOf<Float>()
        val fallbacks = mutableListOf<String>()
        val execution = ExportExecution(engine, clock = { 0L })

        execution.run(
            routing, project, ExportSettings(), File("out.mp4"),
            isCancelled = { false },
            onProgress = { emitted += it },
            onFallback = { fallbacks += it },
        )

        assertEquals(listOf(0.5f, 0.5f), emitted)
        assertEquals(listOf("gl failed"), fallbacks)
    }

    @Test
    fun `audio warning reason is carried out of the result`() = runBlocking {
        val engine = FakeEngine(
            emit = { _, _ -> },
            result = BackendResult.AudioWarning("audio mux degraded"),
        )
        val execution = ExportExecution(engine, clock = { 0L })

        val result = execution.run(
            routing, project, ExportSettings(), File("out.mp4"),
            isCancelled = { false },
            onProgress = {},
            onFallback = {},
        )

        assertEquals("audio mux degraded", result.audioWarning)
        assertEquals(ExportBackendKind.GL_COMPOSITION, result.backendUsed)
        assertTrue(result.outcome is BackendResult.AudioWarning)
    }

    @Test
    fun `cancellation hook is forwarded to the engine`() = runBlocking {
        var seenCancelled: Boolean? = null
        val engine = FakeEngine(emit = { _, _ -> })
        val probeEngine = object : ExportServicePort {
            override suspend fun run(
                routing: ExportRoute,
                project: EditorProject,
                settings: ExportSettings,
                output: File,
                onProgress: (Float) -> Unit,
                isCancelled: () -> Boolean,
                onFallback: (ExportBackendKind, ExportBackendKind, String) -> Unit,
            ): ExportRun {
                seenCancelled = isCancelled()
                return ExportRun(BackendResult.Success, ExportBackendKind.TRANSFORMER, emptyList())
            }
        }

        ExportExecution(probeEngine, clock = { 0L }).run(
            routing, project, ExportSettings(), File("out.mp4"),
            isCancelled = { true },
            onProgress = {},
            onFallback = {},
        )

        assertEquals(true, seenCancelled)
        assertTrue(engine.fallbackSeen == 0)
    }
}
