package app.clipforge.feature.export

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException

class MediaStorePublisherTest {
    private val validUri = "content://media/external/video/media/7"

    private class FakeOperations(
        var insertedUri: String? = "content://media/external/video/media/7",
        var copyBytes: Long? = null,
        var verifyResult: Boolean = true,
        var commitResult: Boolean = true,
        var failCopy: Boolean = false,
        var failDelete: Boolean = false,
    ) : MediaStorePublisher.Operations {
        val calls = mutableListOf<String>()

        override suspend fun insert(displayName: String, mimeType: String, relativeDir: String): String? {
            calls += "insert:$displayName"
            return insertedUri
        }

        override suspend fun copy(tempFile: File, destinationUri: String): Long {
            calls += "copy"
            if (failCopy) throw IOException("copy failed")
            return copyBytes ?: tempFile.length()
        }

        override suspend fun verify(destinationUri: String, expectedBytes: Long): Boolean {
            calls += "verify"
            return verifyResult
        }

        override suspend fun commit(destinationUri: String): Boolean {
            calls += "commit"
            return commitResult
        }

        override suspend fun delete(destinationUri: String): Boolean {
            calls += "delete:$destinationUri"
            if (failDelete) throw IOException("cleanup failed")
            return true
        }
    }

    private fun tempOutput(): File = File.createTempFile("clipforge-test-", ".mp4").apply {
        writeBytes(byteArrayOf(1, 2, 3, 4, 5))
        deleteOnExit()
    }

    @Test
    fun `success verifies and commits without deleting the source`() = runBlocking {
        val temp = tempOutput()
        val operations = FakeOperations()
        val result = MediaStorePublisher(operations).publish(temp, "ClipForge_test.mp4")

        assertEquals(validUri, result)
        assertTrue(temp.exists())
        assertTrue(operations.calls.indexOf("verify") < operations.calls.indexOf("commit"))
        assertFalse(operations.calls.any { it.startsWith("delete:") })
    }

    @Test
    fun `copy failure deletes the pending row`() = runBlocking {
        val operations = FakeOperations(failCopy = true)
        val result = MediaStorePublisher(operations).publish(tempOutput(), "copy-failure.mp4")

        assertNull(result)
        assertTrue(operations.calls.any { it == "delete:$validUri" })
        assertFalse(operations.calls.contains("commit"))
    }

    @Test
    fun `failed pending-state update deletes the pending row`() = runBlocking {
        val operations = FakeOperations(commitResult = false)
        val result = MediaStorePublisher(operations).publish(tempOutput(), "update-failure.mp4")

        assertNull(result)
        assertTrue(operations.calls.any { it == "delete:$validUri" })
    }

    @Test
    fun `cancellation during copy cleans up and propagates cancellation`() {
        val operations = object : MediaStorePublisher.Operations by FakeOperations() {
            override suspend fun copy(tempFile: File, destinationUri: String): Long {
                throw CancellationException("cancelled while copying")
            }
        }
        val deletions = mutableListOf<String>()
        val recording = object : MediaStorePublisher.Operations by operations {
            override suspend fun delete(destinationUri: String): Boolean {
                deletions += destinationUri
                return true
            }
        }
        val publishing = runBlocking {
            launch { MediaStorePublisher(recording).publish(tempOutput(), "cancelled.mp4") }
        }

        assertTrue(publishing.isCancelled)
        assertEquals(listOf(validUri), deletions)
    }

    @Test
    fun `external cancellation completes pending row cleanup before returning`() = runBlocking {
        val copyStarted = CompletableDeferred<Unit>()
        val cleanupFinished = CompletableDeferred<Unit>()
        val operations = object : MediaStorePublisher.Operations by FakeOperations() {
            override suspend fun copy(tempFile: File, destinationUri: String): Long {
                copyStarted.complete(Unit)
                awaitCancellation()
            }

            override suspend fun delete(destinationUri: String): Boolean {
                delay(10)
                cleanupFinished.complete(Unit)
                return true
            }
        }
        val publishing = launch {
            MediaStorePublisher(operations).publish(tempOutput(), "external-cancel.mp4")
        }

        copyStarted.await()
        publishing.cancelAndJoin()

        assertTrue(cleanupFinished.isCompleted)
    }

    @Test
    fun `cancellation during insert captures and deletes the new pending row`() = runBlocking {
        val insertStarted = CompletableDeferred<Unit>()
        val cleanupFinished = CompletableDeferred<Unit>()
        val operations = object : MediaStorePublisher.Operations by FakeOperations() {
            override suspend fun insert(displayName: String, mimeType: String, relativeDir: String): String {
                insertStarted.complete(Unit)
                delay(10)
                return validUri
            }

            override suspend fun delete(destinationUri: String): Boolean {
                cleanupFinished.complete(Unit)
                return true
            }
        }
        val publishing = launch {
            MediaStorePublisher(operations).publish(tempOutput(), "insert-cancel.mp4")
        }

        insertStarted.await()
        publishing.cancelAndJoin()

        assertTrue(publishing.isCancelled)
        assertTrue(cleanupFinished.isCompleted)
    }

    @Test
    fun `cancellation racing with commit propagates without deleting published row`() = runBlocking {
        val commitStarted = CompletableDeferred<Unit>()
        var deleted = false
        val operations = object : MediaStorePublisher.Operations by FakeOperations() {
            override suspend fun commit(destinationUri: String): Boolean {
                commitStarted.complete(Unit)
                delay(10)
                return true
            }

            override suspend fun delete(destinationUri: String): Boolean {
                deleted = true
                return true
            }
        }
        val publishing = launch {
            MediaStorePublisher(operations).publish(tempOutput(), "commit-cancel.mp4")
        }

        commitStarted.await()
        publishing.cancelAndJoin()

        assertTrue(publishing.isCancelled)
        assertFalse(deleted)
    }

    @Test
    fun `invalid URI returned by insert is rejected and cleaned`() = runBlocking {
        val operations = FakeOperations(insertedUri = "https://example.invalid/not-media")
        val result = MediaStorePublisher(operations).publish(tempOutput(), "invalid.mp4")

        assertNull(result)
        assertTrue(operations.calls.any { it == "delete:https://example.invalid/not-media" })
        assertFalse(operations.calls.contains("copy"))
    }

    @Test
    fun `cleanup failure is surfaced to the cleanup reporter without claiming success`() = runBlocking {
        val operations = FakeOperations(failCopy = true, failDelete = true)
        val cleanupFailures = mutableListOf<String>()
        val result = MediaStorePublisher(operations, cleanupFailures::add)
            .publish(tempOutput(), "cleanup-failure.mp4")

        assertNull(result)
        assertEquals(listOf(validUri), cleanupFailures)
    }

    @Test
    fun `copy size mismatch is rejected and pending row is deleted`() = runBlocking {
        val operations = FakeOperations(copyBytes = 2L)
        val result = MediaStorePublisher(operations).publish(tempOutput(), "size-mismatch.mp4")

        assertNull(result)
        assertTrue(operations.calls.any { it == "delete:$validUri" })
        assertFalse(operations.calls.contains("commit"))
    }
}
