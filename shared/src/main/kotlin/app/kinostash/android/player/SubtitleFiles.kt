package app.kinostash.android.player

import app.kinostash.android.Core
import app.kinostash.android.data.AddonClient
import app.kinostash.android.data.AddonHttp
import app.kinostash.android.data.SubtitleItem
import app.kinostash.android.platform.writeAtomic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.security.MessageDigest

/** A subtitle file, read. [script]: the .ass file as it was made, when there's more to it than its words. */
class SubtitleFile(val lines: List<Cue>, val script: String?)

/**
 * Addon subtitles, fetched and read into lines. The players draw these themselves, at the moment
 * plus the delay, so adding, choosing or re-timing one never touches the video.
 */
object SubtitleFiles {
    /** No subtitle is this big: a link that leads to something else (the video, even) isn't downloaded whole. */
    private const val MAX_BYTES = 10L * 1024 * 1024

    /** The lines of [sub]; null if it can't be fetched, or nothing in it can be read. */
    suspend fun cues(sub: SubtitleItem): List<Cue>? = file(sub)?.lines

    /** [sub], read; null if it can't be. Files are kept for next time. */
    suspend fun file(sub: SubtitleItem): SubtitleFile? = withContext(Dispatchers.IO) {
        try {
            // One saved with a download is read where it is: it's replaced there when better-timed ones are found.
            if (sub.url.startsWith("file:")) return@withContext read(File(java.net.URI(sub.url)).readBytes(), sub.lang)
            val kept = File(File(Core.platform.cacheDir, "subs"), "${md5(sub.url)}.orig")
            if (kept.isFile) read(kept.readBytes(), sub.lang)?.let { kept.setLastModified(System.currentTimeMillis()); return@withContext it }
            val bytes = download(sub.url) ?: return@withContext null
            // Only kept once it proves to be a subtitle, not an error page.
            read(bytes, sub.lang)?.also { runCatching { kept.writeAtomic(bytes); kept.parentFile?.let(::tidy) } }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
    }

    /** The last [KEPT] that were used are enough. */
    internal fun tidy(dir: File) {
        val all = dir.listFiles()?.takeIf { it.size > KEPT + KEPT / 5 } ?: return
        all.map { it to it.lastModified() }.sortedBy { it.second }.take(all.size - KEPT).forEach { it.first.delete() }
    }
    private const val KEPT = 400

    private fun read(bytes: ByteArray, lang: String): SubtitleFile? {
        val text = SubtitleText.decode(bytes, lang)
        return SubtitleParser.parse(text).ifEmpty { null }?.let { SubtitleFile(it, text.takeIf(SubtitleParser::hasOwnLook)) }
    }

    /** The file at [url], or null when it isn't there or can't be a subtitle. */
    suspend fun download(url: String): ByteArray? = with(AddonHttp) {
        AddonClient.http.newCall(Request.Builder().url(url).header("User-Agent", "Kinostash").build()).await { r ->
            val body = r.body?.takeIf { r.isSuccessful && it.contentLength() <= MAX_BYTES } ?: return@await null
            val source = body.source()
            if (source.request(MAX_BYTES + 1)) null else source.readByteArray()
        }
    }

    private fun md5(s: String) = MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
}
