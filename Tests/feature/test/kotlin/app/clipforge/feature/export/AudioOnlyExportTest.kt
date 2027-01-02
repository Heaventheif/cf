package app.clipforge.feature.export

import androidx.test.core.app.ApplicationProvider
import app.clipforge.core.model.export.ExportErrorCodes
import app.clipforge.core.model.project.EditorProject
import app.clipforge.core.model.serialization.TestProjects
import app.clipforge.core.model.timeline.TimelineRenderPlan
import app.clipforge.feature.R
import app.clipforge.media.api.AudioMixdownPort
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.Date

/** Phase 3: the audio-only WAV workflow is testable on its own through fakes. */
@RunWith(RobolectricTestRunner::class)
class AudioOnlyExportTest {

    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    private class FakeMixdown(
        var hasAudio: Boolean = true,
        var wrote: Boolean = true,
        var writeBytes: Int = 128,
    ) : AudioMixdownPort {
        var rendered = 0
        override fun expectsAudio(project: EditorProject, plan: TimelineRenderPlan) = hasAudio
        override suspend fun renderWav(
            project: EditorProject,
            plan: TimelineRenderPlan,
            output: File,
        ): Boolean {
            rendered++
            if (wrote) output.writeBytes(ByteArray(writeBytes))
            return wrote
        }
    }

    private class FakeOperations(var insertUri: String? = "content://test/out") :
        MediaStorePublisher.Operations {
        var insertedName: String? = null
        var insertedMime: String? = null
        var insertedDir: String? = null
        var deleted = 0

        override suspend fun insert(
            displayName: String,
            mimeType: String,
            relativeDir: String,
        ): String? {
            insertedName = displayName
            insertedMime = mimeType
            insertedDir = relativeDir
            return insertUri
        }

        override suspend fun copy(tempFile: File, destinationUri: String): Long = tempFile.length()

        override suspend fun verify(destinationUri: String, expectedBytes: Long): Boolean = true

        override suspend fun commit(destinationUri: String): Boolean = true

        override suspend fun delete(destinationUri: String): Boolean {
            deleted++
            return true
        }
    }

    private fun publisher(ops: FakeOperations) = ExportPublisher(
        context = context,
        operationsFactory = { ops },
        now = { Date(0L) },
        token = { "abcd1234" },
    )

    private fun stage(
        mixdown: FakeMixdown,
        ops: FakeOperations = FakeOperations(),
        freeBytes: Long = Long.MAX_VALUE,
        temp: File,
    ) = AudioOnlyExport(
        context = context,
        audioMixdown = mixdown,
        publisher = publisher(ops),
        freeBytes = { freeBytes },
        tempFile = { temp },
    )

    @Test
    fun `successful wav export publishes to Music ClipForge and reports completion last`() = runBlocking {
        val temp = File(context.cacheDir, "export_test_audio.wav")
        val ops = FakeOperations()
        val progress = mutableListOf<Pair<Float, String>>()

        val outcome = stage(FakeMixdown(), ops, temp = temp).run(TestProjects.sampleProject()) { f, m ->
            progress += f to m
        }

        assertTrue(outcome is AudioOnlyExport.Outcome.Success)
        val success = outcome as AudioOnlyExport.Outcome.Success
        assertEquals("content://test/out", success.outputUri)
        assertEquals(context.getString(R.string.export_complete), success.message)
        assertEquals("audio/wav", ops.insertedMime)
        assertEquals("Music/ClipForge", ops.insertedDir)
        assertTrue(ops.insertedName!!.startsWith("ClipForge_"))
        assertTrue(ops.insertedName!!.endsWith(".wav"))
        assertFalse("temp wav must be removed after publish", temp.exists())
        assertEquals(1f, progress.last().first, 0f)
        assertEquals(context.getString(R.string.export_complete), progress.last().second)
    }

    @Test
    fun `timeline without audio fails with NO_AUDIO before creating a temp file`() = runBlocking {
        val temp = File(context.cacheDir, "export_test_noaudio.wav")
        temp.delete()
        val mixdown = FakeMixdown(hasAudio = false)

        val outcome = stage(mixdown, temp = temp).run(TestProjects.sampleProject()) { _, _ -> }

        val failed = outcome as AudioOnlyExport.Outcome.Failed
        assertEquals(ExportErrorCodes.NO_AUDIO, failed.code)
        assertEquals(0, mixdown.rendered)
        assertFalse(temp.exists())
    }

    @Test
    fun `low storage fails before mixdown starts`() = runBlocking {
        val temp = File(context.cacheDir, "export_test_storage.wav")
        val mixdown = FakeMixdown()

        val outcome = stage(mixdown, freeBytes = 1L, temp = temp)
            .run(TestProjects.sampleProject()) { _, _ -> }

        val failed = outcome as AudioOnlyExport.Outcome.Failed
        assertEquals(ExportErrorCodes.STORAGE_SPACE, failed.code)
        assertEquals(0, mixdown.rendered)
    }

    @Test
    fun `failed mixdown removes the temp file and reports NO_AUDIO`() = runBlocking {
        val temp = File(context.cacheDir, "export_test_failedmix.wav")

        val outcome = stage(FakeMixdown(wrote = false), temp = temp)
            .run(TestProjects.sampleProject()) { _, _ -> }

        val failed = outcome as AudioOnlyExport.Outcome.Failed
        assertEquals(ExportErrorCodes.NO_AUDIO, failed.code)
        assertFalse(temp.exists())
    }

    @Test
    fun `publish refusal reports the publisher detail and removes the temp file`() = runBlocking {
        val temp = File(context.cacheDir, "export_test_publish.wav")
        val ops = FakeOperations(insertUri = null)

        val outcome = stage(FakeMixdown(), ops, temp = temp)
            .run(TestProjects.sampleProject()) { _, _ -> }

        val failed = outcome as AudioOnlyExport.Outcome.Failed
        assertEquals(ExportErrorCodes.PUBLISH_FAILED, failed.code)
        assertTrue(failed.reason.startsWith("Could not save the exported audio."))
        assertTrue(failed.reason.contains("MediaStore refused"))
        assertFalse("temp wav must be removed after failed publish", temp.exists())
    }
}
