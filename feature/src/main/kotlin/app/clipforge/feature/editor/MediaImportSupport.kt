package app.clipforge.feature.editor

import android.net.Uri
import java.io.InputStream

/** Far above any real SRT/VTT file; stops a wrongly picked large file exhausting memory. */
internal const val MAX_SUBTITLE_BYTES = 5 * 1024 * 1024

/**
 * Collision-resistant source identifier: `<prefix>-<uuid>`. The old `<prefix>-<pid>8-
 * <millis%100000>` scheme collided whenever two imports landed in the same 100k-millis window
 * (back-to-back imports, concurrent video+audio pickers) — a duplicate VideoSource id makes the
 * second import silently REPLACE the first (AddVideoClipCommand dedupes by id) and breaks
 * undo's per-clip identity. UUIDs cannot collide across imports, projects or devices; the
 * prefix keeps ids human-readable in serialized projects and archives.
 */
internal fun newSourceId(prefix: String): String = "$prefix-${java.util.UUID.randomUUID()}"

internal fun newPipTrackId(): String = "pip-${System.nanoTime()}"

/** The standard PiP placement of a freshly imported overlay clip (top-right, 45% size). */
internal val STANDARD_PIP_PLACEMENT: app.clipforge.core.model.project.Transform =
    app.clipforge.core.model.project.Transform(positionX = 0.74f, positionY = 0.26f, scale = 0.45f)

    /** Displayed (EXIF-rotated) image size without decoding pixels. */
internal fun readImageSize(env: EditorContext, uri: Uri): Pair<Int, Int> {
        val opts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        env.openRead(uri)?.use {
            android.graphics.BitmapFactory.decodeStream(it, null, opts)
        }
        var w = opts.outWidth
        var h = opts.outHeight
        val orientation = runCatching {
            env.openRead(uri)?.use {
                android.media.ExifInterface(it).getAttributeInt(
                    android.media.ExifInterface.TAG_ORIENTATION,
                    android.media.ExifInterface.ORIENTATION_NORMAL,
                )
            }
        }.getOrNull()
        if (isQuarterTurn(orientation)) { val t = w; w = h; h = t }
        return w to h
    }

/** EXIF orientations that swap the displayed width and height. */
private fun isQuarterTurn(orientation: Int?): Boolean = orientation == android.media.ExifInterface.ORIENTATION_ROTATE_90 ||
    orientation == android.media.ExifInterface.ORIENTATION_ROTATE_270 ||
    orientation == android.media.ExifInterface.ORIENTATION_TRANSPOSE ||
    orientation == android.media.ExifInterface.ORIENTATION_TRANSVERSE

    /** Reads the whole stream, or returns null when it is larger than [maxBytes]. */
internal fun readCapped(stream: InputStream, maxBytes: Int): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8 * 1024)
        while (true) {
            val read = stream.read(buffer)
            if (read < 0) return out.toByteArray()
            if (out.size() + read > maxBytes) return null
            out.write(buffer, 0, read)
        }
    }
