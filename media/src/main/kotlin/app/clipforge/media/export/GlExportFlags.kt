package app.clipforge.media.export

/**
 * Switches of the GL export path.
 *
 * Phase 3.2: [singlePassEnabled] GRADUATED to true — the InterleavedMuxWriter single-pass
 * path is now the default (no `_final.mp4` intermediate); the two-pass path remains as the
 * runtime fallback ([fallbackToTwoPass]) and can be re-disabled for diagnosis.
 * NOTE: before a STORED RELEASE, run the device-parity suite
 * (documents/DEVICE_PARITY_CHECKLIST.md + documents/TESTS_single_pass_export_on_device.md)
 * on two physical devices — see documents/REPORT.md (Unverified items).
 */
object GlExportFlags {
    /** Export video and audio into one MediaMuxer (no `_final.mp4` intermediate). */
    @Volatile
    var singlePassEnabled: Boolean = true

    /** When a single-pass export fails (not cancelled), redo it with the two-pass path. */
    @Volatile
    var fallbackToTwoPass: Boolean = true

    /** Pure decision: does a single-pass failure fall back to the two-pass path? */
    fun fallbackAfterSinglePassFailure(cancelled: Boolean): Boolean =
        !cancelled && fallbackToTwoPass
}
