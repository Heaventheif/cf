package app.clipforge.data.repository

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Area H regression: [MediaRefPermissions.isPersistable] decides which media references CAN stay
 * readable across restarts. Scheme families that can never retain access are NOT marked
 * persistable — a failed pick-time takePersistableUriPermission must never be reported as a
 * persisted grant (the relink flow re-validates; the row must not claim persistence it doesn't
 * have).
 */
class MediaRefPermissionsPersistabilityTest {

    @Test
    fun `self-persisted schemes survive restarts`() {
        assertTrue(MediaRefPermissions.isPersistable("file:///data/user/0/app/files/imported/x/media/1.mp4"))
        assertTrue(MediaRefPermissions.isPersistable("android.resource://app.clipforge/2131099654"))
    }

    // ─────────── scheme parsing WITHOUT the "://" assumption (task 2) ───────────
    //
    // File.toURI().toString() produces "file:/path" (SINGLE slash) — the old
    // substringBefore("://") returned the WHOLE string for those, so app-owned files
    // (imported archives, freeze frames) were stored as persistedPermission=false. The
    // truth table covers every family the store can hold, including the legacy single-slash
    // shapes already persisted on real installs.

    @Test
    fun `isPersistable truth table - every scheme family`() {
        val table = listOf(
            // Single-slash file URIs (the File.toURI() form this app itself used to write).
            "file:/data/user/0/app/files/imported/uuid-1/media/src-1.mp4" to true,
            // Triple-slash file URIs (the Uri.fromFile() canonical form).
            "file:///data/user/0/app/files/imported/uuid-1/media/src-1.mp4" to true,
            // Scheme matching is case-insensitive (URI schemes are, by RFC 3986).
            "FILE:/data/user/0/app/x.mp4" to true,
            "File:///data/user/0/app/x.mp4" to true,
            // MediaStore content URIs — optimistic, revalidated by the relink flow.
            "content://media/external/video/1" to true,
            // Other content providers: no persisted grant is ever implied.
            "content://other/thing" to false,
            // Bundled resources.
            "android.resource://app.clipforge/2131099654" to true,
            // Network schemes.
            "https://example.com/v.mp4" to false,
            "http://cdn.example.com/a.mp4" to false,
            "rtsp://server/stream" to false,
            // Garbage: no scheme at all, empty, bare colon.
            "garbage-without-a-scheme" to false,
            "" to false,
            ":leading-colon" to false,
            // A content:// URI whose PATH contains "/imported/" is NOT app-owned: the old
            // uri.contains("/imported/") rule let ANY provider spoof the app-owned family
            // (C5). App-owned extracted media is file:// (Uri.fromFile), which the file
            // scheme rows above already accept; a content:// shape with an "imported"
            // path is by definition a foreign provider's.
            "content:/imported/uuid-1/media/src-1.mp4" to false,
            "content://com.other.provider/imported/uuid-1/media/src-1.mp4" to false,
        )
        for ((uri, expected) in table) {
            assertEquals("isPersistable($uri)", expected, MediaRefPermissions.isPersistable(uri))
        }
    }

    @Test
    fun `legacy file-URI forms are equal citizens - the app-owned file families`() {
        // Both spellings of an app-owned extracted-archive file must be persistable: the
        // legacy single-slash rows (written by the old File.toURI() code) and the canonical
        // Uri.fromFile() triple-slash rows the fixed writers produce.
        listOf(
            "file:/data/user/0/app/files/imported/p1/media/1.mp4",
            "file:///data/user/0/app/files/imported/p1/media/1.mp4",
        ).forEach { uri ->
            assertTrue("app-owned imported file must be persistable: $uri", MediaRefPermissions.isPersistable(uri))
        }
        // Freeze frames land under freeze/<projectId>/ — same app-owned family.
        assertTrue(MediaRefPermissions.isPersistable("file:/data/user/0/app/files/freeze/p1/f1.jpg"))
    }

    @Test
    fun `app-owned extracted archive media is persistable by construction`() {
        // The imported/ family: app-private files this app itself wrote, referenced as
        // file:// URIs (Uri.fromFile in ProjectArchiver.import) — always persistable.
        // A content:// shape with an "imported" path is a FOREIGN provider (see the truth
        // table): app-owned media never takes that form.
        assertTrue(MediaRefPermissions.isPersistable("file:///data/user/0/app/files/imported/uuid-1/media/src-1.mp4"))
        assertFalse(MediaRefPermissions.isPersistable("content://x/imported/uuid-1/media/src-1.mp4"))
    }

    @Test
    fun `MediaStore content uris can retain grants - optimistic with revalidation`() {
        // The picker family: persistable ONLY when the pick-time take succeeded; the row is
        // optimistic and the relink flow re-validates (documented contract).
        assertTrue(MediaRefPermissions.isPersistable("content://media/external/video/1"))
        assertTrue(MediaRefPermissions.isPersistable("content://media/external/images/9"))
    }

    @Test
    fun `foreign content providers can not be marked persistable`() {
        // A content:// URI from an arbitrary provider (OpenDocument from a third-party file
        // manager, a cloud drive): no persisted grant is ever implied.
        assertFalse(MediaRefPermissions.isPersistable("content://other.provider/thing"))
        assertFalse(MediaRefPermissions.isPersistable("content://com.someapp.fileprovider/root/clip.mp4"))
    }

    @Test
    fun `non-content schemes are never persistable`() {
        assertFalse(MediaRefPermissions.isPersistable("https://example.com/video.mp4"))
        assertFalse(MediaRefPermissions.isPersistable("http://cdn.example.com/a.mp4"))
        assertFalse(MediaRefPermissions.isPersistable("rtsp://server/stream"))
        assertFalse(MediaRefPermissions.isPersistable("content://"))
    }

    @Test
    fun `decoded-hostile imported lookalike is not persistable`() {
        // A content URI that merely CONTAINS "imported" inside an encoded query (not the real
        // app-owned path family) must not slip through.
        assertFalse(MediaRefPermissions.isPersistable("content://0@content%3A%2F%2Fimported%2Fx"))
    }

    @Test
    fun `content uris count as persisted only with a held grant`() {
        val uri = "content://com.example.docs/document/7"
        assertTrue(MediaRefPermissions.isPersisted(uri, setOf(uri)))
        assertFalse(MediaRefPermissions.isPersisted(uri, emptySet()))
        assertTrue(MediaRefPermissions.isPersisted("file:///data/a.jpg", emptySet()))
    }
}
