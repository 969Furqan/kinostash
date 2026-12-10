package app.kinostash.android.data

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
    suspend fun ofUrl(url: String): Info? = withContext(Dispatchers.IO) {
        runCatching {
            fun range(spec: String): Pair<ByteArray, Long?> =
                AddonClient.http.newCall(Request.Builder().url(url).header("Range", "bytes=$spec").header("User-Agent", "Kinostash").build()).execute().use { r ->
                    if (r.code != 206) throw IllegalStateException("no ranges")
                    val total = r.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull()
                    (r.body?.bytes() ?: ByteArray(0)) to total
                }
            val (first, total) = range("0-${CHUNK - 1}")
            val size = total ?: return@runCatching null
            if (size < CHUNK || first.size != CHUNK) return@runCatching null
            val (last, _) = range("${size - CHUNK}-${size - 1}")
            if (last.size != CHUNK) return@runCatching null
            Info(compute(first, last, size), size)
        }.getOrNull()
    }

    /**
     * The subtitles-request extra for what's playing: [source] is a file path, a file: URI or an
     * http(s) link. Gives up after [timeoutMs] (then only the file name is sent).
     */
    suspend fun extraFor(source: String?, filename: String?, timeoutMs: Long = 6_000): String {
        val info = kotlinx.coroutines.withTimeoutOrNull(timeoutMs) {
            when {
                source == null -> null
                source.startsWith("http://") || source.startsWith("https://") -> ofUrl(source)
                source.startsWith("file:") -> runCatching { File(java.net.URI(source)) }.getOrNull()?.let { withContext(Dispatchers.IO) { ofFile(it) } }
                else -> withContext(Dispatchers.IO) { ofFile(File(source)) }
            }
        }
        val name = filename?.takeIf { it.isNotBlank() } ?: source?.takeIf { !it.startsWith("http") }?.substringAfterLast('/')?.substringAfterLast('\\')
        return extra(info, name)
    }

    /** The extra part of a Stremio subtitles request: "videoHash=…&videoSize=…&filename=…". */
    fun extra(info: Info?, filename: String?): String =
        listOfNotNull(
            info?.let { "videoHash=${it.hash}" },
            info?.let { "videoSize=${it.size}" },
            filename?.takeIf { it.isNotBlank() }?.let { "filename=" + java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20") },
        ).joinToString("&")
}
