package app.clipforge.feature.export

import android.content.ContentValues
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Bug 7's publish-side contract: the ONE shared publish helper + the failure messages that
 * carry the publisher's real detail for BOTH export paths.
 *
 * Robolectric's FakeMediaProvider accepts video/mp4 inserts but REJECTS audio/wav with
 * "Unsupported MIME type audio/wav" — a real, nameable MediaStore failure the audio-only
 * export path must surface (the old code never recorded the audio publish's failure and
 * reported a stale video detail or a bare "Could not save").
 */
@RunWith(RobolectricTestRunner::class)
class ExportAudioPublishFailureTest {

    private fun ctx() = ApplicationProvider.getApplicationContext<android.content.Context>()

    /**
     * The REAL publish path the repository's helper drives (ContentResolverMediaStoreOperations
     * → MediaStorePublisher): an audio/wav insert against Robolectric's provider fails, and
     * the publisher records the provider's exception as its lastFailure.
     */
    @Test
    fun `audio wav publish fails and the publisher records the provider rejection`() = runTest {
        val tempWav = File.createTempFile("export_audio", ".wav", ctx().cacheDir)
        tempWav.writeBytes(ByteArray(2048))   // non-empty: passes the publisher's file check

        val publisher = MediaStorePublisher(
            ContentResolverMediaStoreOperations(ctx().contentResolver),
            onCleanupFailure = {},
        )
        val uri = publisher.publish(tempWav, "ClipForge_test.wav", "audio/wav", "Music/ClipForge")

        assertNull("Robolectric's provider must refuse the wav insert (the failure case)", uri)
        assertNotNull("the publisher must record the failure detail", publisher.lastFailure)
        val detail = publisher.lastFailure!!.message ?: publisher.lastFailure!!.javaClass.simpleName
        assertTrue(
            "the detail must name the provider's rejection (got: $detail)",
            detail.contains("audio/wav", ignoreCase = true) ||
                detail.contains("Unsupported MIME", ignoreCase = true) ||
                detail.contains("MediaStore", ignoreCase = true),
        )
        tempWav.delete()
    }

    /**
     * The failure MESSAGE both paths build from the recorded failure: the audio variant
     * carries the same detail the video variant does — pinned so the audio path can never
     * silently fall back to a bare "Could not save" (the fixed defect).
     */
    @Test
    fun `audio failure message contains the publisher detail - video message keeps its own lead`() {
        val repo = repositoryForMessageTest()

        // A provider rejection exactly like the one the audio publish hits on device/Robolectric.
        val rejection = IllegalArgumentException("Unsupported MIME type audio/wav")

        val audio = repo.publishFailureMessage("audio", rejection)
        assertTrue(audio.startsWith("Could not save the exported audio."))
        assertTrue(
            "the audio message must carry the publisher's detail (got: $audio)",
            audio.contains("Unsupported MIME type audio/wav"),
        )

        val video = repo.publishFailureMessage("video", rejection)
        assertTrue(video.startsWith("Could not save the exported video to Movies/ClipForge."))
        assertTrue(video.contains("Unsupported MIME type audio/wav"))

        // No recorded failure → the bare lead, no dangling separator.
        assertEquals("Could not save the exported audio.", repo.publishFailureMessage("audio", null))
        assertEquals(
            "Could not save the exported video to Movies/ClipForge.",
            repo.publishFailureMessage("video", null),
        )

        // A failure with a null message falls back to the exception's class name.
        val nameOnly = repo.publishFailureMessage("audio", RuntimeException())
        assertTrue(nameOnly.endsWith("(RuntimeException)"))
    }

    /** A repository instance just for the internal message builder (fresh instance per test). */
    private fun repositoryForMessageTest(): ExportRepository =
        ExportRepository(
            ctx(),
            prober = app.clipforge.media.probe.MediaProber(ctx()),
            projectRepository = fakeProjectRepository(),
            exportEngine = app.clipforge.media.export.ExportEngine(emptyMap()),
            validator = app.clipforge.media.export.OutputValidator(ctx()),
            preflight = app.clipforge.media.export.ExportPreFlight,
            audioMixdown = app.clipforge.media.export.DefaultAudioMixdown(ctx()),
        )

    private fun fakeProjectRepository() = object : app.clipforge.core.model.ProjectRepository {
        override suspend fun create(name: String) = error("not used")
        override suspend fun createInitial(
            project: app.clipforge.core.model.project.EditorProject,
        ) = error("not used")
        override suspend fun open(projectId: String) =
            app.clipforge.core.model.OpenProjectResult.NotFound(projectId)
        override suspend fun save(project: app.clipforge.core.model.project.EditorProject) = Unit
        override suspend fun delete(projectId: String) = Unit
        override suspend fun rename(projectId: String, name: String) = Unit
        override suspend fun loadSnapshot(projectId: String): app.clipforge.core.model.project.EditorProject? = null
        override fun observeSummaries(): kotlinx.coroutines.flow.Flow<List<app.clipforge.core.model.ProjectSummary>> =
            kotlinx.coroutines.flow.MutableStateFlow(emptyList())
        override fun activeSession(): app.clipforge.core.model.command.EditingSession? = null
        override fun activeSessionProjectId(): String? = null
        override fun edit(command: app.clipforge.core.model.command.EditingCommand): app.clipforge.core.model.project.EditorProject? = null
        override fun undo(): app.clipforge.core.model.project.EditorProject? = null
        override fun redo(): app.clipforge.core.model.project.EditorProject? = null
        override suspend fun saveNow() = Unit
        override val autosaveState: kotlinx.coroutines.flow.StateFlow<app.clipforge.core.model.AutoSaveState> =
            kotlinx.coroutines.flow.MutableStateFlow(app.clipforge.core.model.AutoSaveState.IDLE)
        override fun flushPendingEdits() = Unit
    }

    /** Companion sanity: the video insert MIME Robolectric accepts (documents the asymmetry). */
    @Test
    fun `video mp4 insert is accepted by the provider - the asymmetry is real`() {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "t.mp4")
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Movies/ClipForge")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = ctx().contentResolver.insert(
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values,
        )
        assertNotNull("video/mp4 inserts must succeed (the audio path is the failing one)", uri)
    }
}
