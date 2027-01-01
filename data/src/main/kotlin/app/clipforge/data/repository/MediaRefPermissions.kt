package app.clipforge.data.repository

/**
 * URI-scheme truth table for [app.clipforge.data.db.MediaRefEntity.persistedPermission]: which
 * references stay readable across restarts WITHOUT a persisted SAF grant. Pure string logic —
 * unit-testable without Android.
 */
object MediaRefPermissions {
    /**
     * What is actually readable after a restart: a content:// URI only with a held grant.
     * [grants] null (unknown) falls back to the URI-form rule [isPersistable].
     */
    fun isPersisted(uri: String, grants: Set<String>?): Boolean = when {
        grants == null -> isPersistable(uri)
        uri.startsWith("content://", ignoreCase = true) -> uri in grants
        else -> isPersistable(uri)
    }

    /** URI schemes whose readability survives process death with no extra grant bookkeeping. */
    private val SELF_PERSISTED_SCHEMES = setOf("file", "android.resource")

    /**
     * Whether a reference of this URI form CAN stay readable across restarts. Three families:
     * (1) self-persisted schemes (file/, android.resource/) — always readable by path; this is
     * how the archive importer's own extracted media (files under imported/) is referenced
     * (Uri.fromFile), so no content-authority special case is needed for it;
     * (2) content:// MediaStore URIs — readable after a restart ONLY when the pick-time
     * takePersistableUriPermission grant actually SUCCEEDED (EditorScreen attempts it at pick
     * time and reports the failure into the log when it didn't);
     * (3) NOTHING ELSE. A content:// URI from ANY OTHER provider is not persistable: the
     * grant did not outlive the picker session (OpenDocument from arbitrary providers, cloud
     * URIs, etc.) — and a foreign provider embedding "/imported/" in its path must not be
     * able to spoof the app-owned storage family (the old `uri.contains("/imported/")`
     * trusted ANY provider's path).
     *
     * The relink/missing-media flow (MissingMediaDetector) re-validates every row at open,
     * so a wrongly optimistically-marked row is corrected there — never silently trusted.
     */
    fun isPersistable(uri: String): Boolean {
        // Scheme parsing WITHOUT a "://" assumption: File.toURI().toString() produces
        // "file:/path" (SINGLE slash) — `substringBefore("://")` returned the WHOLE string
        // for those, so app-owned files (imported archives, freeze frames) were stored as
        // persistedPermission=false. Everything before the FIRST ':' is the scheme, however
        // many slashes follow. No ':' at all → a bare path (legacy files) → not a URI with a
        // scheme; treat as not persistable (the old code returned the whole string likewise).
        val colon = uri.indexOf(':')
        // M11: Locale.ROOT (a Turkish locale lowercased "FILE" to "fıle") and a case-insensitive
        // media prefix (URI schemes/hosts are case-insensitive by RFC 3986).
        val scheme = if (colon <= 0) "" else uri.substring(0, colon).lowercase(java.util.Locale.ROOT)
        if (scheme in SELF_PERSISTED_SCHEMES) return true
        if (scheme != "content") return false
        // MediaStore ONLY, and ONLY with the trailing '/' — the old prefix matched any
        // provider whose authority merely STARTS with "media" (content://mediaevil/…).
        return uri.startsWith("content://media/", ignoreCase = true)
    }
}
