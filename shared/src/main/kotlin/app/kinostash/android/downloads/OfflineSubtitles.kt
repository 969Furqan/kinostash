package app.kinostash.android.downloads

import app.kinostash.android.Core
import app.kinostash.android.data.SubtitleItem
import app.kinostash.android.data.VideoHash
import app.kinostash.android.player.SubtitleFiles
import app.kinostash.android.player.SubtitleParser
import app.kinostash.android.player.SubtitleText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.File

/**
 * Subtitles saved next to a download, so they work offline. Files live in the download's own
 * folder (`subs/<lang>.<n>.srt|vtt|ass`) and are deleted with it.
 */
object OfflineSubtitles {
    /** How many subtitles to keep per download (different releases are often timed differently). */
    private const val PER_DOWNLOAD = 2

    private val KINDS = setOf("srt", "vtt", "ass")

    private fun dir(id: String) = File(OfflineDownloads.itemDir(id), "subs")

    /** What each saved one was made for. Folders without it are from before 1.17.0, when the first in the list was taken. */
    private const val ABOUT = "about.json"
    private fun about(id: String) = File(dir(id), ABOUT)

    /** Saved subtitles for a download, ready for the player (file:// URLs). */
    fun saved(id: String): List<SubtitleItem> {
        val files = dir(id).listFiles { f -> f.extension in KINDS }.orEmpty().sortedBy { it.name }
        val about = if (files.isEmpty()) null else runCatching { JSONObject(about(id).readText()) }.getOrNull()
        return files.map { f ->
            val a = about?.optJSONObject(f.name)
            fun said(key: String) = a?.optString(key)?.ifEmpty { null }
            SubtitleItem("offline:${f.name}", f.toURI().toString(), f.name.substringBefore('.'), said("release"), said("file"), byFingerprint = a?.optBoolean("exact") == true)
        }
    }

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
     * earlier for those. (Ones saved before 1.17.0 are looked up again: they were often made for another copy.)
     */
    suspend fun fetch(item: DownloadItem, replace: Boolean = false): Int =
        undisturbed(item.id) { fetchLocked(item, replace) }

    /** [work] in the folder of the download [id] while nothing is saved there. */
    internal suspend fun <T> undisturbed(id: String, work: suspend () -> T): T = locks.getOrPut(id) { kotlinx.coroutines.sync.Mutex() }.withLock { work() }

    private suspend fun fetchLocked(item: DownloadItem, replace: Boolean): Int = withContext(Dispatchers.IO) {
        val lang = Core.settings.subtitleLanguage
        val type = item.metaType ?: return@withContext 0
        val videoId = item.videoId ?: return@withContext 0
        if (lang.isBlank() || (!replace && hasSaved(item.id, lang) && about(item.id).isFile)) return@withContext 0
        val file = item.filePath?.let(::File)?.takeIf { it.isFile }
        val extra = VideoHash.extraFor(file?.let(VideoHash::ofFile), file?.absolutePath, item.filename)
        val list = Core.addons.subtitles(type, videoId, extra)
        // Those that came with the copy, or were made for this file, fit it best; then the ones made for such a copy.
        val own = app.kinostash.android.server.ownSubtitles(item.sourceUrl, item.headers, item.subs)
        val facts = app.kinostash.android.player.SubtitleFit.read(item.filename, item.about, file?.name)
            .let { f -> f.copy(exact = (own + list.filter { it.byFingerprint }).mapTo(HashSet()) { it.url }) }
        val sorted = app.kinostash.android.player.SubtitleFit.sort(own + list, facts).distinctBy { it.url }
        val best = app.kinostash.android.player.SubtitleFit.vote(sorted, facts, { sameLanguage(it.lang, lang) }, SubtitleFiles::cues)
        val picks = (listOfNotNull(best) + sorted.filter { sameLanguage(it.lang, lang) }).distinct().take(PER_DOWNLOAD)
        if (picks.isEmpty()) return@withContext 0
        // Written to a fresh folder, then swapped in whole: nothing old is left mixed in.
        val fresh = File(OfflineDownloads.itemDir(item.id), "subs.new").apply { deleteRecursively() }
        // The download was deleted while we were asking: don't bring its folder back.
        if (OfflineDownloads.store.get(item.id) == null) return@withContext 0
        val out = fresh.apply { mkdirs() }
        val about = JSONObject()
        val saved = coroutineScope {
            picks.mapIndexed { i, sub ->
                async {
                    runCatching {
                        val text = SubtitleText.decode(SubtitleFiles.download(sub.url) ?: return@runCatching false, sub.lang)
                        val cues = SubtitleParser.parse(text)
                        if (cues.isEmpty()) return@runCatching false // nothing in it we can read
                        // Saved as UTF-8, which every player reads (and formats other than SRT and WebVTT as SRT, unless there's more to them than words).
                        val ass = SubtitleParser.hasOwnLook(text)
                        val ext = if (text.startsWith("WEBVTT")) "vtt" else if (ass) "ass" else "srt"
                        val name = "$lang.${i + 1}.$ext"
                        File(out, name).writeText(if ("-->" in text || ass) text else SubtitleParser.toSrt(cues))
                        synchronized(about) { about.put(name, JSONObject().put("release", sub.release).put("file", sub.file).put("exact", sub.url in facts.exact)) }
                        true
                    }.getOrDefault(false)
                }
            }.awaitAll().count { it }
        }
        if (saved > 0) runCatching { File(out, ABOUT).writeText(about.toString()) }
        val target = dir(item.id) // (it may have gone to another place meanwhile: too big for the card)
        when {
            // Deleted meanwhile: take everything back out.
            OfflineDownloads.store.get(item.id) == null -> { fresh.deleteRecursively(); OfflineDownloads.itemDir(item.id).let { if (it.list().isNullOrEmpty()) it.delete() } }
            saved == 0 -> fresh.deleteRecursively() // keep what was saved before
            else -> { // (swapped: there's hardly a moment without any)
                val old = File(target.parentFile, "subs.old").apply { deleteRecursively() }
                target.renameTo(old)
                if (!fresh.renameTo(target)) { fresh.copyRecursively(target, overwrite = true); fresh.deleteRecursively() }
                old.deleteRecursively()
            }
        }
        fresh.parentFile?.let { if (it != target.parentFile && it.list()?.isEmpty() == true) it.delete() }
        if (OfflineDownloads.store.get(item.id) == null) 0 else saved
    }
}
