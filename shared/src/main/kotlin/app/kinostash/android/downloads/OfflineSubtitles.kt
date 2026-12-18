package app.kinostash.android.downloads

import app.kinostash.android.Core
import app.kinostash.android.data.AddonClient
import app.kinostash.android.data.SubtitleItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.withLock
import okhttp3.Request
import java.io.File

/**
 * Subtitles saved next to a download, so they work offline. Files live in the download's own
 * folder (`subs/<lang>.<n>.srt|vtt`) and are deleted with it.
 */
object OfflineSubtitles {
    /** How many subtitles to keep per download (different releases are often timed differently). */
    private const val PER_DOWNLOAD = 2

    private fun dir(id: String) = File(OfflineDownloads.itemDir(id), "subs")

    /** Saved subtitles for a download, ready for the player (file:// URLs). */
    fun saved(id: String): List<SubtitleItem> =
        dir(id).listFiles { f -> f.extension == "srt" || f.extension == "vtt" }.orEmpty().sortedBy { it.name }
            .map { f -> SubtitleItem("offline:${f.name}", f.toURI().toString(), f.name.substringBefore('.')) }

    fun hasSaved(id: String, lang: String) = saved(id).any { sameLanguage(it.lang, lang) }

    /** "en" == "eng" == "EN": settings use 2-letter codes, subtitle addons mostly 3-letter ones. */
    fun sameLanguage(a: String?, b: String?): Boolean {
        if (a.isNullOrBlank() || b.isNullOrBlank()) return false
        fun norm(x: String) = runCatching { java.util.Locale.forLanguageTag(x).isO3Language }.getOrNull()?.ifBlank { null } ?: x.lowercase()
        return a.equals(b, ignoreCase = true) || norm(a) == norm(b)
    }

    /**
     * Fetch and save the default-language subtitles for [item]. Safe to call repeatedly: does
     * nothing when they're already saved or no default language is set. Returns how many were saved.
     */
    /**
     * Save subtitles in your language for [item]. Once the file is downloaded its hash goes along,
     * so subtitles timed for this exact copy are saved; [replace] swaps ones saved earlier for those.
     */
    /** One fetch per download at a time (its start and its finish can both ask). */
    private val locks = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.sync.Mutex>()

    /** Subtitle bytes as text: UTF-16 when they start with its byte-order mark, else UTF-8. */
    fun decode(b: ByteArray): String = when {
        b.size >= 2 && b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte() -> String(b, 2, b.size - 2, Charsets.UTF_16LE)
        b.size >= 2 && b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte() -> String(b, 2, b.size - 2, Charsets.UTF_16BE)
        else -> String(b, Charsets.UTF_8)
    }.trimStart('\uFEFF')

    suspend fun fetch(item: DownloadItem, replace: Boolean = false): Int =
        locks.getOrPut(item.id) { kotlinx.coroutines.sync.Mutex() }.withLock { fetchLocked(item, replace) }

    private suspend fun fetchLocked(item: DownloadItem, replace: Boolean): Int = withContext(Dispatchers.IO) {
        val lang = Core.settings.subtitleLanguage
        val type = item.metaType ?: return@withContext 0
        val videoId = item.videoId ?: return@withContext 0
        if (lang.isBlank() || (!replace && hasSaved(item.id, lang))) return@withContext 0
        val file = item.filePath?.let(::File)?.takeIf { it.isFile }
        val extra = if (file != null) app.kinostash.android.data.VideoHash.extraFor(file.absolutePath, item.filename ?: file.name)
            else app.kinostash.android.data.VideoHash.extra(null, item.filename)
        val list = withTimeoutOrNull(15_000) { runCatching { Core.addons.subtitles(type, videoId, extra) }.getOrNull() }.orEmpty()
        val picks = list.filter { sameLanguage(it.lang, lang) }.distinctBy { it.url }.take(PER_DOWNLOAD)
        if (picks.isEmpty()) return@withContext 0
        // Written to a fresh folder, then swapped in whole: nothing old is left mixed in.
        val fresh = File(OfflineDownloads.itemDir(item.id), "subs.new").apply { deleteRecursively() }
        // The download was deleted while we were asking: don't bring its folder back.
        if (OfflineDownloads.store.get(item.id) == null) return@withContext 0
        val out = fresh.apply { mkdirs() }
        val saved = coroutineScope {
            picks.mapIndexed { i, sub ->
                async {
                    runCatching {
                        AddonClient.http.newCall(Request.Builder().url(sub.url).header("User-Agent", "Kinostash").build()).execute().use { r ->
                            if (!r.isSuccessful) return@runCatching false
                            val bytes = r.body?.bytes() ?: return@runCatching false
                            val text = decode(bytes)
                            if (!text.contains("-->")) return@runCatching false // not a usable SRT/VTT
                            val ext = if (text.startsWith("WEBVTT")) "vtt" else "srt"
                            // Saved as UTF-8, which every player reads.
                            File(out, "$lang.${i + 1}.$ext").writeText(text)
                            true
                        }
                    }.getOrDefault(false)
                }
            }.awaitAll().count { it }
        }
        val target = dir(item.id)
        when {
            // Deleted meanwhile: take everything back out.
            OfflineDownloads.store.get(item.id) == null -> { fresh.deleteRecursively(); OfflineDownloads.itemDir(item.id).let { if (it.list().isNullOrEmpty()) it.delete() } }
            saved == 0 -> fresh.deleteRecursively() // keep what was saved before
            else -> { target.deleteRecursively(); if (!fresh.renameTo(target)) { fresh.copyRecursively(target, overwrite = true); fresh.deleteRecursively() } }
        }
        if (OfflineDownloads.store.get(item.id) == null) 0 else saved
    }
}
