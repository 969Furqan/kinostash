package app.kinostash.android.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.RandomAccessFile

/**
 * The OpenSubtitles hash of a video (its size plus the first and last 64 KB read as 64-bit
 * numbers). Subtitle addons use it, with the size and file name, to return subtitles timed for
 * that exact file before ones made for other releases. For a stream only those two 64 KB pieces are
 * fetched (byte ranges), not the video.
 */
object VideoHash {
    const val CHUNK = 65_536

    data class Info(val hash: String, val size: Long)

    fun compute(first: ByteArray, last: ByteArray, size: Long): String {
        var h = size
        fun add(b: ByteArray) {
            var i = 0
            while (i + 8 <= b.size) {
                var v = 0L
                for (k in 7 downTo 0) v = (v shl 8) or (b[i + k].toLong() and 0xFF)
                h += v
                i += 8
            }
        }
        add(first); add(last)
        return "%016x".format(h)
    }

    fun ofFile(f: File): Info? = runCatching {
        val size = f.length()
        if (size < CHUNK) return null
        RandomAccessFile(f, "r").use { r ->
            val first = ByteArray(CHUNK).also { r.readFully(it) }
            r.seek(size - CHUNK)
            val last = ByteArray(CHUNK).also { r.readFully(it) }
            Info(compute(first, last, size), size)
        }
    }.getOrNull()

    /** For a link that serves byte ranges (a direct link, or the streaming server's torrent URL). */
    suspend fun ofUrl(url: String): Info? = try {
        val (first, total) = range(url, "0-${CHUNK - 1}")
        if (total == null || total < CHUNK || first.size != CHUNK) null
        else range(url, "${total - CHUNK}-${total - 1}").first.takeIf { it.size == CHUNK }?.let { Info(compute(first, it, total), total) }
    } catch (e: CancellationException) { throw e } catch (_: Exception) { null }

    /** Those bytes, and how many the whole file has. (Not waited for any longer once the caller gives up.) */
    private suspend fun range(url: String, bytes: String): Pair<ByteArray, Long?> = with(AddonHttp) {
        AddonClient.http.newCall(Request.Builder().url(url).header("Range", "bytes=$bytes").header("User-Agent", "Kinostash").build()).await { r ->
            if (r.code != 206) throw IllegalStateException("no ranges")
            (r.body?.bytes() ?: ByteArray(0)) to r.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull()
        }
    }

    /** Of what's playing: [source] is a file path, a file: URI or an http(s) link. */
    suspend fun of(source: String?): Info? = if (isLink(source)) ofUrl(source!!) else fileOf(source)?.let { withContext(Dispatchers.IO) { ofFile(it) } }

    private fun isLink(s: String?) = s?.startsWith("http://") == true || s?.startsWith("https://") == true
    private fun fileOf(s: String?): File? = when {
        s == null || isLink(s) -> null
        s.startsWith("file:") -> runCatching { File(java.net.URI(s)) }.getOrNull()
        else -> File(s)
    }

    /** The subtitles-request extra for what's playing: its fingerprint, when that's known, and its name ([filename], else the file's own). */
    fun extraFor(info: Info?, source: String?, filename: String?): String =
        extra(info, filename?.takeIf { it.isNotBlank() } ?: fileOf(source)?.path?.substringAfterLast('/')?.substringAfterLast('\\'))

    /** The extra part of a Stremio subtitles request: "videoHash=…&videoSize=…&filename=…". */
    fun extra(info: Info?, filename: String?): String =
        listOfNotNull(
            info?.let { "videoHash=${it.hash}" },
            info?.let { "videoSize=${it.size}" },
            filename?.takeIf { it.isNotBlank() }?.let { "filename=" + java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20") },
        ).joinToString("&")
}
