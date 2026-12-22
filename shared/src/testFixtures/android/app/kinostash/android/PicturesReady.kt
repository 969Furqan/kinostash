package app.kinostash.android

import android.graphics.Bitmap
import org.junit.rules.ExternalResource
import java.nio.ByteBuffer

/**
 * For tests that open the app with real posters. Robolectric's picture code sets itself up on first
 * use, and two threads doing that at the same moment (two posters) abort the whole test process. This
 * does it beforehand, on one thread. Goes before the rule that opens the app: `@get:Rule(order = 0)`.
 */
class PicturesReady : ExternalResource() {
    override fun before() {
        Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).copyPixelsToBuffer(ByteBuffer.allocate(4))
    }
}
