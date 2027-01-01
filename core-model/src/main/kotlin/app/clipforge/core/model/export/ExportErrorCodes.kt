package app.clipforge.core.model.export

/**
 * Phase 4.3: STABLE, LOCALIZABLE error codes for the export pipeline. :media and :feature
 * attach a code to every user-visible failure; :feature maps the code to strings.xml (en/ar)
 * so the Arabic locale stops showing raw English exception text. The codes are part of the
 * persistence/UI contract — never rename them.
 */
object ExportErrorCodes {

    /** The project points at media this build cannot decode (relink or remove it). */
    const val UNSUPPORTED_MEDIA = "unsupported_media"

    /** The project has no clips at all. */
    const val EMPTY_PROJECT = "empty_project"

    /** The device is out of storage space for the export. */
    const val STORAGE_SPACE = "storage_space"

    /** The chosen output size exceeds the encoder's limits. */
    const val OUTPUT_SIZE = "output_size"

    /** A media source file is missing (relink needed). */
    const val MISSING_MEDIA = "missing_media"

    /** The timeline has nothing renderable on it. */
    const val NOTHING_TO_EXPORT = "nothing_to_export"

    /** The project could not be opened for export. */
    const val PROJECT_OPEN_FAILED = "project_open_failed"

    /** The audio mixdown stage failed. */
    const val AUDIO_MIXDOWN_FAILED = "audio_mixdown_failed"

    /** An audio source failed to decode. */
    const val AUDIO_SOURCE_DECODE = "audio_source_decode"

    /** A required audio source has no audio track. */
    const val AUDIO_SOURCE_NO_TRACK = "audio_source_no_track"

    /** An audio source could not be opened. */
    const val AUDIO_OPEN_FAILED = "audio_open_failed"

    /** An audio-only export was requested but the timeline has no audio. */
    const val NO_AUDIO = "no_audio"

    /** Publishing the finished file to MediaStore failed. */
    const val PUBLISH_FAILED = "publish_failed"

    /** The finished file failed output validation. */
    const val OUTPUT_VALIDATION = "output_validation"

    /** The export ended without a backend result (internal). */
    const val NO_RESULT = "no_result"
}
