package app.kinostash.android.player

import androidx.compose.runtime.mutableStateOf
import app.kinostash.android.Core
import app.kinostash.android.data.SubtitleItem
import app.kinostash.android.data.VideoHash
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.downloads.OfflineSubtitles
import app.kinostash.android.server.ownSubtitles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The subtitles there are for what's on, those that fit this copy best first (see [SubtitleFit]), and the
 * one to put on by itself in a language. Shared by the players.
 */
class SubtitleChoices {
    /** All of them: the copy's own, then the addons'. */
    val all = mutableStateOf<List<SubtitleItem>>(emptyList())
    private val facts = mutableStateOf(SubtitleFit.Facts())
    private var own: List<SubtitleItem> = emptyList()
    /** Counts the copies: which subtitles were made for the one before says nothing about this one. */
    @Volatile private var copy = 0
    /** The addons have been asked with this copy's fingerprint. */
    @Volatile private var fingerprinted = false
    /** The addons' list is here (another copy of the same video has the same one). */
    @Volatile private var listed = false
    private val voting = Mutex()
    private var winner: Pair<Any, SubtitleItem>? = null

    /** [req]'s copy is on now: what's there is sorted for this one. [saved]: the subtitles kept with it (see [OfflineSubtitles]). */
    @Synchronized fun copyIs(req: PlayRequest, saved: List<SubtitleItem> = emptyList()) {
        val s = req.stream
        val others = all.value - own.toSet()
        copy++; fingerprinted = false
        own = ownSubtitles(s?.url, s?.headers.orEmpty(), s?.subtitles.orEmpty())
        facts.value = (if (s != null) SubtitleFit.of(s) else {
            val d = req.downloadId?.let { runCatching { OfflineDownloads.store.get(it) }.getOrNull() }
            SubtitleFit.read(d?.filename, d?.about, req.filePath?.replace('\\', '/')?.substringAfterLast('/'))
        }).copy(exact = (own + saved.filter { it.byFingerprint }).mapTo(HashSet()) { it.url })
        put(others)
    }

    private fun put(others: List<SubtitleItem>) { all.value = (own + SubtitleFit.sort(others, facts.value)).distinctBy { it.url } }

    /** The addons' answer about copy [of]. [more]: besides the ones that are listed already. */
    @Synchronized private fun came(list: List<SubtitleItem>, of: Int, more: Boolean) {
        if (of == copy) list.filter { it.byFingerprint }.map { it.url }.let { if (it.isNotEmpty()) facts.value = facts.value.copy(exact = facts.value.exact + it) }
        // (What was made for this file is known by its address: the same subtitle stays the same one, it may be on.)
        val plain = list.map { if (it.byFingerprint) it.copy(byFingerprint = false) else it }
        put(if (more) all.value - own.toSet() + plain else plain)
    }

    /**
     * Asks the addons about what's on; [some] runs when there's something to choose from, and again when there's
     * more. Which ones are made for this very file they know by its fingerprint. A torrent's is in its first and
     * last pieces: the list doesn't wait for those.
     */
    suspend fun ask(req: PlayRequest, source: String?, some: suspend () -> Unit) = channelFlow {
        val of = copy
        val print = async { VideoHash.of(source) }
        var known: VideoHash.Info? = null
        if (!listed) {
            known = withTimeoutOrNull(if (torrent(req, source)) 1_000 else 6_000) { print.await() }
            val list = Core.addons.subtitles(req.metaType, req.videoId, VideoHash.extraFor(known, source, req.stream?.filename)) { came(it, of, more = false); trySend(Unit) }
            if (list.isNotEmpty()) listed = true
            if (known != null && of == copy) fingerprinted = true
        }
        if (known == null && madeForThis(req, source, print.await(), of)) trySend(Unit)
    }.flowOn(Dispatchers.Default).conflate().collect { some() }

    /** The film plays: a torrent's fingerprint can be read by now, if its pieces took too long before. */
    suspend fun askAgain(req: PlayRequest, source: String?, some: suspend () -> Unit) {
        if (!fingerprinted && torrent(req, source)) { val of = copy; if (madeForThis(req, source, VideoHash.of(source), of)) some() }
    }

    private fun torrent(req: PlayRequest, source: String?) = req.stream?.infoHash != null && source?.startsWith("http") == true

    /** True when the addons know subtitles made for exactly this file, by its fingerprint [print]. */
    private suspend fun madeForThis(req: PlayRequest, source: String?, print: VideoHash.Info?, of: Int): Boolean {
        val list = Core.addons.subtitles(req.metaType, req.videoId, VideoHash.extraFor(print ?: return false, source, req.stream?.filename))
        if (of != copy) return false
        fingerprinted = true
        return list.any { it.byFingerprint }.also { if (it) came(list, of, more = true) }
    }

    fun inLanguage(lang: String): List<SubtitleItem> = all.value.filter { OfflineSubtitles.sameLanguage(it.lang, lang) }

    /** The one in [lang] that's timed best for this copy, after reading a few; null when there's none that can be read. */
    suspend fun best(lang: String): SubtitleItem? = voting.withLock {
        val subs = all.value; val f = facts.value; val on = Triple(subs, f, lang)
        winner?.takeIf { it.first == on }?.second ?: withContext(Dispatchers.Default) { SubtitleFit.vote(subs, f, { OfflineSubtitles.sameLanguage(it.lang, lang) }, SubtitleFiles::cues) }?.also { winner = on to it }
    }

    /** What to call each of [subs] in a list: "English · made for this release", "English · BluRay CtrlHD", "English · addon (2)". */
    fun names(subs: List<SubtitleItem>): List<String> = numbered(subs.map { languageDisplayName(it.lang) + " · " + (SubtitleFit.label(it, facts.value) ?: "addon") })

    companion object {
        /** [names] in which each differs: the second "English" is "English (2)". */
        fun numbered(names: List<String>): List<String> = names.mapIndexed { i, n -> (names.take(i).count { it == n } + 1).let { if (it > 1) "$n ($it)" else n } }
    }
}
