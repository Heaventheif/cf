package app.clipforge.media.source

import android.graphics.Bitmap
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * The disk cache's CompressFormat selector. With minSdk 36 the whole API 26–29 legacy-WEBP
 * branch is gone: WEBP_LOSSY (API 30+) is used unconditionally. (Historically the selector
 * was API-gated because touching the WEBP_LOSSY constant on API 26–29 threw NoSuchFieldError,
 * which sat inside runCatching and made every frame's disk write fail silently.)
 */
@RunWith(RobolectricTestRunner::class)
class ThumbnailCompressFormatTest {

    private val provider = ThumbnailProvider(
        context = RuntimeEnvironment.application,
        diskCacheDir = File.createTempFile("thumbs-", ""),
    )

    @Test
    @Config(sdk = [36])
    fun `disk cache uses WEBP_LOSSY at the supported API floor and above`() {
        assertEquals(Bitmap.CompressFormat.WEBP_LOSSY, provider.diskCompressFormat())
    }
}
