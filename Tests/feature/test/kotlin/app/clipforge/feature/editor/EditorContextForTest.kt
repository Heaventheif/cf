package app.clipforge.feature.editor

import android.net.Uri
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/**
 * TEST adapter — moved OUT of src/main (review: the single-arg EditorContext.of(context)
 * lived in production code and let production call sites bypass AppDependencies and wire
 * DefaultMediaEngine engine parts directly). Tests may depend on :media; production
 * always goes through EditorContext.of(context, dependencies) with the app's graph.
 */
fun editorContextForTest(context: android.content.Context): EditorContext =
    object : EditorContext {
    private val appContext = context.applicationContext
    override fun string(resId: Int): String = appContext.getString(resId)
    override fun string(resId: Int, arg: Any): String = appContext.getString(resId, arg)
    override fun mimeTypeOf(uri: Uri): String? =
        runCatching { appContext.contentResolver.getType(uri) }.getOrNull()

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

    override fun prober(): app.clipforge.media.api.MediaProbing =
        app.clipforge.media.DefaultMediaEngine.prober(appContext)

    override fun thumbnailProvider(
        cacheDir: File,
    ): app.clipforge.media.api.ThumbnailSource =
        app.clipforge.media.DefaultMediaEngine.thumbnailProvider(appContext, cacheDir)

    override fun cacheDir(name: String): File =
        java.io.File(appContext.cacheDir, name).apply { mkdirs() }

    override fun waveformPeaks(
        uri: String,
        windowUs: Long,
        buckets: Int,
        startUs: Long,
        isActive: () -> Boolean,
    ): FloatArray = app.clipforge.media.DefaultMediaEngine
        .waveformProvider(java.io.File(appContext.cacheDir, "waveforms"))
        .peaks(appContext, uri, windowUs, buckets, startUs, isActive)
}
