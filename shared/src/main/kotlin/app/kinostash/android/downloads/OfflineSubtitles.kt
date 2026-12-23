package app.kinostash.android.downloads

import app.kinostash.android.Core
import app.kinostash.android.data.SubtitleItem
import app.kinostash.android.player.SubtitleFiles
import app.kinostash.android.player.SubtitleParser
import app.kinostash.android.player.SubtitleText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.withLock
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
        return a.equals(b, ignoreCase = true) || app.kinostash.android.player.iso3(a) == app.kinostash.android.player.iso3(b)
    }

    /** One fetch per download at a time (its start and its finish can both ask). */
    private val locks = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.sync.Mutex>()

    /**
     * Save subtitles in your language for [item]; returns how many. Safe to call repeatedly: does
     * nothing when they're already saved or no language is set. Once the file is downloaded its hash
     * goes along, so subtitles timed for this exact copy are saved; [replace] swaps ones saved
     * earlier for those.
     */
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
        // Those that came with the copy fit it best.
        val picks = (app.kinostash.android.server.ownSubtitles(item.sourceUrl, item.headers, item.subs) + list).filter { sameLanguage(it.lang, lang) }.distinctBy { it.url }.take(PER_DOWNLOAD)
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
                        val text = SubtitleText.decode(SubtitleFiles.download(sub.url) ?: return@runCatching false, sub.lang)
                        val cues = SubtitleParser.parse(text)
                        if (cues.isEmpty()) return@runCatching false // nothing in it we can read
                        // Saved as UTF-8, which every player reads (and formats other than SRT and WebVTT as SRT).
                        val ext = if (text.startsWith("WEBVTT")) "vtt" else "srt"
                        File(out, "$lang.${i + 1}.$ext").writeText(if ("-->" in text) text else SubtitleParser.toSrt(cues))
                        true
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
