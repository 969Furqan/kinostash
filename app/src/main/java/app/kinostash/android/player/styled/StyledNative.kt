package app.kinostash.android.player.styled

import android.graphics.Bitmap
import java.nio.ByteBuffer

/** libass with our layer over it (styled-subtitles/ in the repository says what each of these does). One film's is used by one thread at a time. */
internal object StyledNative {
    /** It's there for this device's processor. */
    val here: Boolean by lazy {
        runCatching {
            // (Tests on a computer bring their own.)
            val own = System.getProperty("kinostash.styled")
            if (own != null) System.load(own) else { System.loadLibrary("ass"); System.loadLibrary("styled") }
        }.isSuccess
    }

    external fun open(): Long
    external fun close(at: Long)
    external fun systemFonts(at: Long, conf: String?, fallback: String?)
    external fun lookThroughFonts(conf: String)
    external fun font(at: Long, name: String, path: String): Boolean
    external fun begin(at: Long, header: ByteArray): Boolean
    external fun line(at: Long, line: ByteArray, from: Int, size: Int, startMs: Long, lengthMs: Long)
    external fun whole(at: Long, script: ByteArray): Boolean
    external fun place(at: Long, w: Int, h: Int, videoW: Int, videoH: Int, top: Int, bottom: Int, left: Int, right: Int, scale: Double, hd: Boolean)
    external fun look(at: Long, ms: Long, area: IntArray): Boolean
    external fun draw(at: Long, picture: Bitmap, x: Int, y: Int): Boolean
    external fun drawTo(at: Long, dots: ByteBuffer, w: Int, h: Int, x: Int, y: Int): Boolean
}
