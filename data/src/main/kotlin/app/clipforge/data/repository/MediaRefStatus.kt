package app.clipforge.data.repository

/** media_refs.status values (documented contract of the column). */
object MediaRefStatus {
    /** Written on persist: present in the project, not yet re-verified this session. */
    const val UNVERIFIED = "UNVERIFIED"
    const val MISSING = "MISSING"
    const val UNSUPPORTED = "UNSUPPORTED"
}
