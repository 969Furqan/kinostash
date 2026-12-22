package app.kinostash.android.data

import app.kinostash.android.downloads.DownloadCheck
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** What's behind the link of a copy: a file, or a list of the pieces it comes in (HLS, DASH). Its address doesn't always say. */
object StreamKind {
    const val HLS = "application/x-mpegURL"
    const val DASH = "application/dash+xml"
    const val FILE = "video/x-unknown"

    private val http by lazy { AddonClient.http.newBuilder().callTimeout(10, TimeUnit.SECONDS).build() }

    /** Whether the address itself says it's a list of pieces. (Not all of them do.) */
    fun inPieces(url: String?): Boolean = url != null && LIST_NAME.containsMatchIn(url.substringBefore('?').substringBefore('#'))

    /** Asks for the start of it. Null: no answer, or nothing that plays (a web page). */
    suspend fun of(url: String): String? = withContext(Dispatchers.IO) {
        runCatching {
            http.newCall(Request.Builder().url(url).header("Range", "bytes=0-1023").build()).execute().use { r ->
                val body = r.body?.takeIf { r.isSuccessful }?.source() ?: return@use null
                body.request(1024)
                read(body.buffer.readByteArray(minOf(1024, body.buffer.size)))
            }
        }.getOrNull()
    }

    /**
     * Whether it's a live channel: its list goes on being written, where a film's says that it's complete.
     * (Links to a file, by their name, aren't asked.)
     */
    suspend fun isLive(url: String): Boolean = withContext(Dispatchers.IO) {
        val at = url.toHttpUrlOrNull() ?: return@withContext false
        if (FILE_NAME.containsMatchIn(at.pathSegments.last())) return@withContext false
        runCatching {
            val list = list(at) ?: return@runCatching false
            // One list for each quality: they're all live, or none is.
            val one = if ("#EXT-X-STREAM-INF" !in list) null else
                list.lineSequence().map { it.trim() }.dropWhile { !it.startsWith("#EXT-X-STREAM-INF") }.firstOrNull { it.isNotEmpty() && !it.startsWith("#") }?.let(at::resolve)
            goesOn(if (one == null) list else list(one) ?: return@runCatching false)
        }.getOrDefault(false)
    }

    /** The whole list; null if there's something else at [url] (only its start is read then). */
    private fun list(url: HttpUrl): String? = http.newCall(Request.Builder().url(url).build()).execute().use { r ->
        val body = r.body?.takeIf { r.isSuccessful }?.source() ?: return null
        body.request(1024)
        val kind = read(body.peek().readByteArray(minOf(1024, body.buffer.size)))
        if (kind != HLS && kind != DASH) return null
        body.request(4L shl 20)
        body.buffer.readUtf8()
    }

    /** Whether this list isn't complete. */
    fun goesOn(list: String): Boolean =
        if ("<MPD" in list) Regex("""<MPD[^>]*\stype\s*=\s*["']dynamic["']""").containsMatchIn(list)
        else "#EXTINF" in list && "#EXT-X-ENDLIST" !in list && !Regex("""#EXT-X-PLAYLIST-TYPE:\s*VOD""").containsMatchIn(list)

    private val LIST_NAME = Regex("""\.(m3u8?|mpd|ism|ism/manifest)$""", RegexOption.IGNORE_CASE)
    private val FILE_NAME = Regex("""\.(mkv|mp4|m4v|mov|avi|webm|wmv|flv|mpe?g|m2ts|ts)$""", RegexOption.IGNORE_CASE)

    /** Judges the first bytes. */
    fun read(head: ByteArray): String? {
        val text = String(head, Charsets.UTF_8).removePrefix("\uFEFF").trimStart()
        return when {
            text.startsWith("#EXTM3U") -> HLS
            "<MPD" in text -> DASH
            DownloadCheck.isVideo(head) -> FILE
            else -> null
        }
    }
}
