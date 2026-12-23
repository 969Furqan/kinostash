package app.kinostash.android.downloads

import app.kinostash.android.data.StreamKind
import java.io.File

/**
 * Checks a finished download before it's kept: a source that answers with an error page, a login
 * page or a few kilobytes of nothing shouldn't end up in your Downloads as if it were the film.
 * Anything that looks like a video container, or isn't plainly text, passes.
 */
object DownloadCheck {
    /** Smaller than this can't be an episode or a film. */
    const val MIN_BYTES = 64L * 1024
    /** The link leads to a list of many small pieces (HLS). */
    const val PIECES = "This copy comes in pieces and can only be streamed. Pick another one to download."

    fun problem(file: File, expected: Long = 0): String? {
        val size = file.length()
        val head = ByteArray(512).let { b -> b.copyOf(runCatching { file.inputStream().use { it.read(b) } }.getOrDefault(-1).coerceAtLeast(0)) }
        if (StreamKind.read(head).let { it == StreamKind.HLS || it == StreamKind.DASH }) return PIECES
        if (size < MIN_BYTES) return "The file was too small to be a video (${formatBytes(size)})"
        if (expected > 0 && size < expected) return "The file was cut short (${formatBytes(size)} of ${formatBytes(expected)})"
        if (head.isEmpty()) return "The file couldn't be read"
        return problem(head)
    }

    /** Judges the first bytes of a file. */
    fun problem(head: ByteArray): String? {
        if (isVideo(head)) return null
        // (Reserved, but never written: up to 1.22.0 that could be left of one that was cut off in its first seconds.)
        if (head.size >= 64 && head.all { it == 0.toByte() }) return "The file is empty"
        val text = head.count { b -> val c = b.toInt() and 0xFF; c == 9 || c == 10 || c == 13 || c in 32..126 }
        return if (head.isNotEmpty() && text * 100 / head.size >= 95) "The source sent a web page instead of the video" else null
    }

    fun isVideo(h: ByteArray): Boolean {
        fun at(i: Int, vararg b: Int) = h.size >= i + b.size && b.indices.all { (h[i + it].toInt() and 0xFF) == b[it] }
        fun ascii(i: Int, s: String) = at(i, *s.map { it.code }.toIntArray())
        return at(0, 0x1A, 0x45, 0xDF, 0xA3) || // Matroska / WebM
            listOf("ftyp", "moov", "mdat", "free", "wide", "skip").any { ascii(4, it) } || // MP4 / MOV
            (ascii(0, "RIFF") && ascii(8, "AVI ")) ||
            (at(0, 0x47) && (h.size <= 188 || at(188, 0x47))) || // MPEG-TS
            at(0, 0x00, 0x00, 0x01, 0xBA) || // MPEG-PS
            ascii(0, "FLV") || ascii(0, "OggS") ||
            at(0, 0x30, 0x26, 0xB2, 0x75) // WMV / ASF
    }

    /** HTTP answers that won't change on a retry: a dead link. */
    fun isPermanent(message: String?): Boolean {
        val m = message.orEmpty()
        return m == PIECES || Regex("""HTTP (401|403|404|410|451)\b""").containsMatchIn(m) || m.startsWith("The source sent") || m.startsWith("The file was too small")
    }
}
