package app.clipforge.feature.editor

import app.clipforge.media.api.BackgroundRemovalSupport
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import android.net.Uri
import androidx.annotation.StringRes
import app.clipforge.feature.navigation.AppDependencies
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/**
 * EditorContext: the narrow environment port EditorViewModel (and its extracted controllers)
 * need instead of a raw android.content.Context — string lookup, content-resolver streams/MIME,
 * an app-owned directory for extracted media and the :media engine parts handed in by the
 * composition root through [AppDependencies] (Phase 1.2: the adapter no longer builds engine
 * parts itself). Tests implement the interface with fakes instead of leaking a Robolectric
 * Context into the ViewModel.
 */
interface EditorContext {
        /** Parses a picked `.cube` file, stores it under a fresh id and returns the id; null when the file is not a 3D LUT. */
        fun importLut(uri: String): String? = null

    /** Localized string by resource id (the raw `Context.getString` replacement). */
    fun string(@StringRes resId: Int): String

    /** Localized string with one format argument. */
    fun string(@StringRes resId: Int, arg: Any): String

    /** MIME type of [uri], or null when the provider cannot answer (must not throw). */
    fun mimeTypeOf(uri: Uri): String?

    /** The provider's human-readable file name, or null when unknown (must not throw). */
    fun displayNameOf(uri: Uri): String? = null

    /** Opens [uri] for reading; null when the provider refuses (must not throw). */
    fun openRead(uri: Uri): InputStream?

    /** An MP4 copy of the animated GIF at [uri], or null to keep it as a still image. */
    fun gifAsVideo(uri: Uri): Uri? = null

    /** Opens [uri] for writing; null when the provider refuses (must not throw). */
    fun openWrite(uri: Uri): OutputStream?

    /**
     * App-owned directory for the given project's extracted/imported media (deleted with the
     * project's data by the system on uninstall); callers append their own file names.
     */
    fun importedMediaDir(projectId: String): File

    /**
     * True when the on-device subject segmenter of background removal can run (Google Play
     * services host its model). Tests default to false; the production adapter asks :media.
     */
    fun backgroundRemovalAvailable(): Boolean = false

    /**
     * Live readiness of the background-removal model (null = this host does not report one):
     * PREPARING while Play services download / warm up the model, READY, FAILED with the reason,
     * UNAVAILABLE without Play services. The editor shows it so a silent no-op never happens.
     */
    fun backgroundRemovalStatus(): Flow<BackgroundRemovalSupport.Status?> = flowOf(null)

    /** Starts the model warm-up (download on first use); idempotent, safe from the main thread. */
    fun prepareBackgroundRemoval() {}

    /** After a failure: run the warm-up again. */
    fun retryBackgroundRemoval() {}

    /**
     * True when [uri] can actually be opened for reading — the missing-media probe. Runs on
     * the caller's dispatcher (IO in production); must not throw.
     */
    fun isReadable(uri: Uri): Boolean

    /**
     * The media prober (from AppDependencies) — video/image/audio capability probing for
     * the import pipeline.
     */
    fun prober(): app.clipforge.media.api.MediaProbing

    /**
     * Timeline thumbnail provider (AppDependencies.thumbnailSourceFactory through the
     * adapter) — the timeline visuals cache.
     */
    fun thumbnailProvider(cacheDir: File): app.clipforge.media.api.ThumbnailSource

    /**
     * App cache sub-directory (created on first use) for timeline thumbnails/waveforms.
     */
    fun cacheDir(name: String): File

    /**
     * Waveform peaks for [uri]'s [startUs]..+[windowUs] source window (one per bucket, 0..1;
     * all-zero on failure). The peaks decode opens the source through the ContentResolver —
     * the port keeps that resolver access inside the adapter, out of the editor layer.
     */
    fun waveformPeaks(
        uri: String,
        windowUs: Long,
        buckets: Int,
        startUs: Long,
        isActive: () -> Boolean,
    ): FloatArray

    companion object {

        /** A 65^3 `.cube` is about 1.5 MB of text; a picked file above this is not read further. */
        private const val MAX_LUT_FILE_BYTES = 16L * 1024 * 1024

        /** An animated GIF above this is imported as a still image instead of being decoded whole. */
        private const val MAX_GIF_BYTES = 64 * 1024 * 1024

        /**
         * The production adapter: everything the editor needs from the app Context plus the
         * app's dependency graph (engine parts come from [dependencies], never constructed
         * here — Phase 1.2).
         */
        fun of(context: android.content.Context, dependencies: AppDependencies): EditorContext =
            object : EditorContext {
                private val appContext = context.applicationContext
                override fun string(resId: Int): String = appContext.getString(resId)
                override fun string(resId: Int, arg: Any): String = appContext.getString(resId, arg)
                override fun mimeTypeOf(uri: Uri): String? =
                    runCatching { appContext.contentResolver.getType(uri) }.getOrNull()

                override fun displayNameOf(uri: Uri): String? =
                    queryDisplayName(appContext.contentResolver, uri)

                override fun gifAsVideo(uri: Uri): Uri? = runCatching {
                    // Bounded on purpose: a huge pick is kept as a still image, not decoded whole.
                    val bytes = appContext.contentResolver.openInputStream(uri)?.use { readUpTo(it, MAX_GIF_BYTES) }
                        ?: return@runCatching null
                    val dir = java.io.File(appContext.filesDir, "stickers").apply { mkdirs() }
                    val out = java.io.File(dir, "gif-${System.currentTimeMillis()}.mp4")
                    if (gifToMp4(bytes, out)) Uri.fromFile(out) else null.also { out.delete() }
                }.getOrNull()

                override fun openRead(uri: Uri): InputStream? =
                    runCatching { appContext.contentResolver.openInputStream(uri) }.getOrNull()

                override fun openWrite(uri: Uri): OutputStream? =
                    runCatching { appContext.contentResolver.openOutputStream(uri) }.getOrNull()

                override fun importedMediaDir(projectId: String): File =
                    File(appContext.filesDir, "imported/$projectId")

                override fun isReadable(uri: Uri): Boolean = runCatching {
                    appContext.contentResolver
                        .openAssetFileDescriptor(uri, "r")?.use { true } ?: false
                }.getOrDefault(false)

                override fun prober(): app.clipforge.media.api.MediaProbing = dependencies.mediaProber

                override fun backgroundRemovalAvailable(): Boolean =
                    runCatching {
                        app.clipforge.media.api.BackgroundRemovalSupport.isAvailable(appContext)
                    }.getOrDefault(false)

                override fun backgroundRemovalStatus(): Flow<BackgroundRemovalSupport.Status?> =
                    BackgroundRemovalSupport.status

                override fun prepareBackgroundRemoval() {
                    runCatching { app.clipforge.media.api.BackgroundRemovalSupport.prepare(appContext) }
                }

                override fun retryBackgroundRemoval() {
                    runCatching { app.clipforge.media.api.BackgroundRemovalSupport.retry(appContext) }
                }


                override fun thumbnailProvider(
                    cacheDir: File,
                ): app.clipforge.media.api.ThumbnailSource = dependencies.thumbnailSourceFactory(cacheDir)

                override fun cacheDir(name: String): File =
                    java.io.File(appContext.cacheDir, name).apply { mkdirs() }

                override fun waveformPeaks(
                    uri: String,
                    windowUs: Long,
                    buckets: Int,
                    startUs: Long,
                    isActive: () -> Boolean,
                ): FloatArray = waveformSource.peaks(appContext, uri, windowUs, buckets, startUs, isActive)

            /**
             * Parses the picked file as a 3D LUT and stores it under a fresh id; null when it is
             * not a usable `.cube`, when it is too large to be one, or when the folder is full.
             */
            override fun importLut(uri: String): String? {
                // A 65^3 table is about 1.5 MB of text; a larger file is refused before it is held.
                val text = runCatching {
                    appContext.contentResolver.openInputStream(android.net.Uri.parse(uri))
                        ?.use { ResponseBodies.readLimited(it, MAX_LUT_FILE_BYTES) }
                }.getOrNull() ?: return null
                val lut = runCatching { app.clipforge.core.model.rendering.CubeLutParser.parse(text) }.getOrNull() ?: return null
                val id = java.util.UUID.randomUUID().toString()
                val dir = java.io.File(appContext.filesDir, "luts").apply { mkdirs() }
                val file = java.io.File(dir, "$id.cube")
                val written = runCatching { file.writeText(app.clipforge.core.model.rendering.CubeLutParser.write(lut)) }.isSuccess
                if (!written) file.delete()
                return if (written) id else null
            }

            /** One provider for the session: its write counter must persist or the disk cache never prunes. */
            private val waveformSource by lazy {
                dependencies.waveformSourceFactory(java.io.File(appContext.cacheDir, "waveforms"))
            }
            }

    }
}

/** The whole of [input] when it is at most [maxBytes] long, else null; never more than the limit is held. */
private fun readUpTo(input: InputStream, maxBytes: Int): ByteArray? {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(64 * 1024)
    var total = 0L
    while (true) {
        val n = input.read(buffer, 0, minOf(buffer.size.toLong(), maxBytes + 1L - total).toInt())
        if (n < 0) break
        total += n
        if (total > maxBytes) return null
        out.write(buffer, 0, n)
    }
    return out.toByteArray()
}

internal fun queryDisplayName(resolver: android.content.ContentResolver, uri: Uri): String? =
    runCatching {
        resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getString(0)?.takeIf { it.isNotBlank() } else null }
    }.getOrNull()
