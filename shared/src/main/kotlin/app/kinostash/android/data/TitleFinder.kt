package app.kinostash.android.data

import app.kinostash.android.Core
import app.kinostash.android.data.AddonHttp.await
import app.kinostash.android.data.TitleLinks.Clue
import app.kinostash.android.data.TitleLinks.Named
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.text.Normalizer
import java.util.concurrent.TimeUnit

/**
 * Finds the title a link or message is about, from what [TitleLinks] read in it: by its id, by the
 * page the link leads to, or by its name and year. When all there is is a name, that's to be
 * searched for.
 */
object TitleFinder {
    sealed interface Found
    /** Exactly this one, at the episode [videoId] if the link was for one. */
    data class Title(val item: MetaPreview, val videoId: String? = null, /** The link was a copy of it, which Play takes. */ val link: OwnLinks.Link? = null) : Found
    /** Only what it's called is known. */
    data class Words(val text: String) : Found
    /** No title. [name]: of the single episode it's about ([Why.ONE_EPISODE]). */
    data class None(val why: Why, val name: String? = null) : Found {
        /** Trying again may help. */
        val passing: Boolean get() = why == Why.NO_ANSWER || why == Why.NO_PEERS
    }

    enum class Why {
        /** Nothing in it, or behind it, names a title. */
        NO_TITLE,
        /** It says which title it is, but no addon has that one. */
        UNKNOWN,
        /** An IMDb link to one episode, which doesn't say of which series. */
        ONE_EPISODE,
        /** Couldn't be looked up now. */
        NO_ANSWER,
        /** An addon's link. */
        ADDON,
        /** A torrent that doesn't say what it is, and nobody who has it answered. */
        NO_PEERS,
        /** No magnet in it, and no video's address. */
        NO_COPY,
    }

    /** What links led to, for coming back to one: only what's certain. */
    private val found = object : LinkedHashMap<Clue, Found>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Clue, Found>?) = size > 32
    }

    private val _asking = MutableStateFlow(false)
    /** The others who have a torrent are being asked what's in it: that can take a while. */
    val asking: StateFlow<Boolean> get() = _asking

    fun known(clue: Clue): Found? = synchronized(found) { found[clue] }?.takeIf { f -> (f as? Title)?.link?.let(Core.links::has) != false }

    /** Look [clue] up. Takes as long as the addons and the page do, up to about half a minute when they don't answer. */
    suspend fun find(clue: Clue): Found {
        known(clue)?.let { return it }
        val lookup = Lookup(clue)
        val f = lookup.run()
        // Something didn't answer, and all there is is a name (or a page of a link's own): the next try may find the title itself.
        if (f !is None && (lookup.sure || (f is Title && f.link == null))) synchronized(found) { found[clue] = f }
        return f
    }

    /**
     * Puts the copy a link leads to (a magnet, a video's address) with [item]: with the episode its files say they are, or else with
     * [videoId], for which it was added. [Title.videoId]: which one to go on with.
     */
    suspend fun add(text: String, item: MetaPreview, videoId: String): Found = TitleLinks.read(text)?.copy?.let { Lookup(Clue(copy = it)).into(item, videoId, it) } ?: None(Why.NO_COPY)

    /** A link's copy is put with its title: what you just opened is what Play takes, also where you had begun with another copy. */
    fun keep(link: OwnLinks.Link) {
        Core.links.add(link)
        Core.lastStreams.forget(link.copies.keys)
    }

    private class Lookup(private val clue: Clue) {
        /** Whatever was asked has answered. */
        var sure = true
            private set
        /** Why there's no title, as far as that's known. */
        private var why = None(Why.NO_TITLE)
        /** What the title with the link's id is called, when no addon here has it. */
        private var called: Named? = null

        suspend fun run(): Found {
            if (clue.addon != null) return None(Why.ADDON)
            // Opened by a link right after installing: the first addons are still on their way.
            val addons = Core.addons.firstOnes(FIRST_ADDONS_MS)
            if (!addons) sure = false
            clue.copy?.let { c -> byCopy(c)?.let { return it } }
            if (!addons) return None(Why.NO_ANSWER)
            clue.id?.let { id -> byId(id, clue.type, clue.videoId)?.let { return it } }
            var named = called ?: clue.named
            if (clue.page != null && (clue.pageFirst || named == null)) {
                val page = try { readPage(clue.page) } catch (e: IOException) { noAnswer(); null }
                page?.copy?.let { c -> byCopy(c)?.let { return it } }
                page?.id?.let { id -> byId(id)?.let { return it } }
                // The page's own words, if there were none, or if they add the year. (Without what kind of title it is, that's as the link has it.)
                val there = page?.named
                val said = named
                if (there != null && (said == null || (there.year != null && (SearchTop.sameName(there.name, said.name) || SearchTop.sameName(there.name, said.text)))))
                    named = there.copy(type = there.type ?: said?.type ?: clue.type)
            }
            named = named ?: clue.guess ?: return why
            named.year?.let { y -> byYear(named.name, y, named.type)?.let { return Title(it) } }
            return Words(named.text)
        }

        private fun noAnswer() { sure = false; why = None(Why.NO_ANSWER) }

        // --- Copies: magnets and videos ---

        /**
         * The title a torrent or a video is a copy of, with that copy put on its page; or a page of its
         * own, when nothing is known by that name. Null when it's a web page after all.
         */
        private suspend fun byCopy(c: OwnLinks.Copy): Found? {
            if (c.url != null && isPage(c.url)) return null
            var torrent: TorrentInfo? = null
            suspend fun ask(maxMs: Long) {
                val hash = c.infoHash ?: return
                _asking.value = true
                try { torrent = Core.server.look(hash, c.trackers, maxMs) } catch (e: IOException) {} catch (e: IllegalStateException) {} finally { _asking.value = false }
            }
            // What the message around it calls the title.
            val told = clue.named ?: clue.guess?.takeIf { it.year != null }
            var read = c.name?.let(FileTitle::read) ?: told?.let { FileTitle.Read(it.name, it.year) }
            // Several films or episodes, or a torrent without a name: what's in it tells.
            if (c.infoHash != null && (read == null || read.pack)) {
                ask(TORRENT_MS)
                if (torrent == null && read == null) { sure = false; return None(Why.NO_PEERS) }
            }
            var title = clue.id?.let { byId(it, clue.type, clue.videoId) }
            var of: Map<String, TorrentFile> = emptyMap()
            suspend fun place() {
                val r = torrent?.let(::said) ?: read ?: return
                read = r
                if (r.pack && !r.isSeries) return // several films
                val files = torrent?.videos.orEmpty().ifEmpty { listOf(TorrentFile(-1, c.name ?: r.name)) }
                suspend fun fits(t: Title): Boolean { of = copiesOf(t.item, r, files); if (of.isNotEmpty()) title = t; return of.isNotEmpty() }
                if (title?.let { fits(it) } == true || byFile(r, c.infoHash).any { fits(it) }) return
                if (told != null && !SearchTop.sameName(told.name, r.name)) byFile(r.copy(name = told.name, year = told.year ?: r.year, also = emptyList()), c.infoHash).any { fits(it) }
            }
            place()
            // Nothing is known by its name: what's in it may say more, and is needed for a page of its own.
            if (of.isEmpty() && c.infoHash != null && torrent == null) { ask(UNKNOWN_MS); if (torrent != null) place() }
            val t = title
            val name = torrent?.name ?: c.name ?: c.url?.substringAfter("://")?.substringBefore('/') ?: return None(Why.NO_PEERS)
            if (t != null && of.isNotEmpty()) {
                val link = OwnLinks.Link(c, name, t.item.id, t.item.type, of).also(::keep)
                return t.copy(videoId = t.videoId ?: of.keys.first().takeIf { t.item.type != "movie" }, link = link)
            }
            val page = OwnLinks.pageOf(c)
            val videos = torrent?.videos.orEmpty()
            val link = if (videos.size > 1) OwnLinks.Link(c, name, page, "series", videos.associateBy { "$page:${it.idx}" })
                else OwnLinks.Link(c, name, page, "movie", mapOf(page to (videos.firstOrNull() ?: TorrentFile(-1, c.name ?: name))))
            keep(link)
            val m = Core.links.meta(page)!!
            app.kinostash.android.ui.MetaCache.put(m)
            if (torrent == null && c.infoHash != null) sure = false // there may be more to it, once somebody answers
            return Title(MetaPreview(page, m.type, m.name, null, m.releaseInfo), link = link)
        }

        /** Puts [c] with [item], as [TitleFinder.add] says. Null: it's no copy of anything. */
        suspend fun into(item: MetaPreview, videoId: String, c: OwnLinks.Copy): Title? {
            if (c.url != null && isPage(c.url)) return null
            var torrent: TorrentInfo? = null
            var read = c.name?.let(FileTitle::read)
            if (c.infoHash != null && (read == null || read.pack || item.type != "movie" && read.episode == null)) {
                _asking.value = true
                try { torrent = Core.server.look(c.infoHash, c.trackers, TORRENT_MS) } catch (e: IOException) {} catch (e: IllegalStateException) {} finally { _asking.value = false }
                read = torrent?.let(::said) ?: read
            }
            val files = torrent?.videos.orEmpty().ifEmpty { listOf(TorrentFile(-1, c.name ?: item.name)) }
            var of = read?.let { copiesOf(item, it, files) }.orEmpty()
            if (of.isEmpty()) of = if (files.size == 1 || item.type == "movie") mapOf(videoId to files.maxBy { it.size }) else {
                // (They don't say which they are: in their order, then.)
                val aired = app.kinostash.android.ui.MetaCache.load(item.type, item.id)?.videos.orEmpty().filter { (it.season ?: 1) > 0 }.sortedWith(compareBy({ it.season ?: 1 }, { it.episode ?: 0 }))
                aired.map { it.id }.zip(files).toMap().ifEmpty { mapOf(videoId to files[0]) }
            }
            val link = OwnLinks.Link(c, torrent?.name ?: c.name ?: item.name, item.id, item.type, of).also(::keep)
            return Title(item, videoId.takeIf { it in of } ?: of.keys.first(), link)
        }

        /** What a torrent is, going by its name and what's in it. */
        private fun said(t: TorrentInfo): FileTitle.Read? {
            val whole = FileTitle.read(t.name)
            val each = t.videos.map { FileTitle.read(it.name) }
            if (each.isEmpty()) return whole
            if (each.size == 1) {
                val one = each[0] ?: return whole
                return if (whole == null || whole.pack || one.isSeries || (whole.year == null && one.year != null)) one else whole.copy(release = whole.release || one.release)
            }
            val episodes = t.videos.filter { FileTitle.episode(it.name, whole?.season) != null }
            // A season, called what its files are when it doesn't say it itself.
            if (episodes.size * 2 > each.size && (whole?.season != null || each.count { it?.episode != null } * 2 > each.size)) {
                val first = each.firstOrNull { it?.episode != null }
                return (whole ?: first)?.let { it.copy(season = it.season ?: first?.season, episode = null, lastEpisode = null, pack = true, isSeries = true) }
            }
            // Several films, or one with something extra.
            val several = whole == null || whole.pack || each.mapNotNull { it?.year }.distinct().size > 1
            return if (several) whole?.copy(year = null, pack = true) else whole
        }

        /** Which film or episodes of [item] these files are. */
        private suspend fun copiesOf(item: MetaPreview, r: FileTitle.Read, files: List<TorrentFile>): Map<String, TorrentFile> {
            if (item.type == "movie") return if (r.isSeries) emptyMap() else mapOf(item.id to files.maxBy { it.size })
            val aired = app.kinostash.android.ui.MetaCache.load(item.type, item.id)?.videos.orEmpty()
            val inOrder = aired.filter { (it.season ?: 1) > 0 }.sortedWith(compareBy({ it.season ?: 1 }, { it.episode ?: 0 }))
            val out = LinkedHashMap<String, TorrentFile>()
            for (f in files) {
                val (season, episode) = (if (files.size == 1 && r.episode != null) r.season to r.episode else FileTitle.episode(f.name, r.season)) ?: continue
                // Without a season, it's counted from the very first episode, as anime does.
                val v = if (season != null) aired.firstOrNull { it.season == season && it.episode == episode } else inOrder.getOrNull(episode - 1)
                if (v != null && (out[v.id]?.size ?: -1) < f.size) out[v.id] = f
            }
            return out
        }

        /** The titles a file's name may stand for, the likeliest first: by name and year, or else those whose copies, as the addons list them, include this very torrent. */
        private suspend fun byFile(r: FileTitle.Read, hash: String?): List<Title> {
            val type = if (r.isSeries) "series" else "movie"
            val names = (listOf(r.name) + r.also).take(4)
            r.year?.let { y -> for (n in names) byYear(n, y, type)?.let { return listOf(Title(it)) } }
            val hits = coroutineScope {
                // ("Wonder Woman 1984": the year may be part of the name.)
                (names + r.words).distinct().map { n -> async { n to Core.addons.searchFlow(n, type).settle(System.currentTimeMillis()) { l -> if (l.any { it.items.isNotEmpty() }) OTHERS_MS else SEARCH_MS } } }.awaitAll()
            }
            if (hits.any { !it.second.complete || it.second.failed.isNotEmpty() }) sure = false
            fun year(m: MetaPreview) = m.releaseInfo?.trim()?.take(4)?.toIntOrNull()
            val fitting = hits.flatMap { (n, p) -> p.items.flatMap { it.items }.filter { it.type == type }.map { n to it } }
                .filter { (n, m) -> r.year == null || r.isSeries || n == r.words || year(m)?.let { it in r.year - 1..r.year + 1 } == true }.distinctBy { it.second.id }
            val (called, others) = fitting.partition { (n, m) -> SearchTop.sameName(m.name, n) }
            val listed = if (hash == null) emptyList() else coroutineScope {
                (called.take(4) + others.take(4)).map { it.second }.map { m -> async { m.takeIf { hasTorrent(it, r, hash) } } }.awaitAll().filterNotNull()
            }
            // The best known one of that name, when it's surely a release of something ("Home.mp4" can be anything).
            return listed.ifEmpty { called.filter { (n, _) -> r.isSeries || if (r.year == null) r.release else n == r.words }.map { it.second } }.map { Title(it) }
        }

        /** Whether an addon lists this torrent among the copies of [m]. */
        private suspend fun hasTorrent(m: MetaPreview, r: FileTitle.Read, hash: String): Boolean {
            val video = if (m.type == "movie") m.id else {
                val aired = app.kinostash.android.ui.MetaCache.load(m.type, m.id)?.videos.orEmpty().filter { (it.season ?: 1) > 0 }
                (if (r.season != null) aired.firstOrNull { it.season == r.season && it.episode == (r.episode ?: 1) }
                    else aired.sortedWith(compareBy({ it.season ?: 1 }, { it.episode ?: 0 })).getOrNull((r.episode ?: 1) - 1))?.id ?: return false
            }
            return withTimeoutOrNull(COPIES_MS) { Core.addons.streamsFlow(m.type, video).firstOrNull { p -> p.items.any { it.infoHash.equals(hash, ignoreCase = true) } } } != null
        }

        /** Whether a link that looks like a video's own leads to a page about it (a wiki's "File:Sintel.webm"). */
        private suspend fun isPage(url: String): Boolean = try {
            val ask = runCatching { Request.Builder().url(url) }.getOrNull()?.header("Range", "bytes=0-0")?.build()
            ask != null && http.newCall(ask).await { r -> r.isSuccessful && r.body?.contentType()?.let { it.type == "text" && it.subtype == "html" } == true }
        } catch (e: IOException) { false }

        private suspend fun byId(id: String, type: String? = null, videoId: String? = null): Title? =
            when (val r = withTimeoutOrNull(ID_MS) { byIdNow(id, type, videoId) } ?: None(Why.NO_ANSWER)) {
                is Title -> r
                is None -> { if (r.why == Why.NO_ANSWER) sure = false; if (why.why == Why.NO_TITLE) why = r; null }
                is Words -> null
            }

        /**
         * The title with this id. Links to IMDb don't say whether it's a film or a series, and asking for a
         * series as a film can bring up some other film altogether: so only what isn't a series is a film.
         */
        private suspend fun byIdNow(id: String, type: String?, videoId: String?): Found {
            val imdb = id.startsWith("tt")
            val types = if (type == "movie" || type == "series") arrayOf(type) else arrayOf("series", "movie")
            val here = Core.addons.look(id, *types) { t, m -> m.name.isNotBlank() && (t == "movie" || !imdb || m.videos.isNotEmpty() || m.type == "series") }
            // An anime site's number, and no addon here goes by those: the one that does is asked, as most have an IMDb title too.
            val there = animeAddon?.takeIf { here.meta == null && !imdb && it.supports("meta", "series", id) }?.let { a -> runCatching { AddonClient.meta(a, "series", id) } }
            val m = here.meta ?: there?.getOrNull()?.takeIf { it.name.isNotBlank() }
                ?: return None(if (here.answered && there?.isFailure != true) Why.UNKNOWN else Why.NO_ANSWER)
            val kind = if (imdb) here.type!! else m.type
            // An episode's id gets an answer too, with next to nothing in it.
            if (imdb && type == null && kind == "movie" && m.poster == null && m.cast.isEmpty() && m.genres.isEmpty()) return None(Why.ONE_EPISODE, m.name)
            // Anime sites count each season as a series; the rest of Kinostash goes by the IMDb one, like the catalogs do.
            m.imdbId?.takeIf { !imdb }?.let { tt ->
                val whole = Core.addons.look(tt, kind).meta?.takeIf { it.name.isNotBlank() } ?: return@let
                val episode = m.videos.firstOrNull { it.id == videoId }?.imdbId
                return title(whole, tt, whole.type, episode?.takeIf { e -> whole.videos.any { it.id == e } })
            }
            if (here.meta == null) { // known elsewhere, but not here: its name may bring it up
                called = Named(m.name, m.releaseInfo?.trim()?.take(4)?.toIntOrNull(), if (kind == "movie") "movie" else "series")
                return None(Why.UNKNOWN)
            }
            // (By the id the addon goes by itself, whichever site's number it was asked for.)
            return title(m, if (imdb) id else m.id.ifBlank { id }, kind, videoId)
        }

        private fun title(m: MetaDetail, id: String, type: String, videoId: String?): Title {
            app.kinostash.android.ui.MetaCache.put(m) // its page opens at once
            val rating = m.imdbRating?.takeIf { (it.toDoubleOrNull() ?: 1.0) > 0.0 }
            return Title(MetaPreview(id, if (type == "movie") "movie" else "series", m.name, m.poster, m.releaseInfo, rating, anime = AnimeIds.isAnime(id)), videoId)
        }

        /** The one title of this name from that year, if a search finds exactly one. (Sites differ by a year now and then: a festival, or the cinemas.) */
        private suspend fun byYear(name: String, year: Int, type: String?): MetaPreview? {
            fun hits(l: List<AddonRepository.SearchSection>, years: IntRange) = l.flatMap { it.items }.filter { m ->
                SearchTop.sameName(m.name, name) && (type == null || m.type == type) && m.releaseInfo?.trim()?.take(4)?.toIntOrNull()?.let { it in years } == true
            }.distinctBy { it.id }
            // Knowing the kind, the first one is it. Otherwise a film and a series of that name may both turn up, but an addon that hangs isn't waited for.
            val p = Core.addons.searchFlow(name).settle(System.currentTimeMillis()) { l -> if (hits(l, year..year).isEmpty()) SEARCH_MS else if (type != null) 0 else OTHERS_MS }
            val one = hits(p.items, year..year).ifEmpty { hits(p.items, year - 1..year + 1) }.singleOrNull()
            if (one == null && (!p.complete || p.failed.isNotEmpty())) sure = false
            return one
        }
    }

    /** Goes by the numbers of Kitsu, MyAnimeList, AniList and AniDB, and knows the IMDb title and episode they stand for. (Replaced in tests.) */
    internal var animeAddon: Addon? = AddonClient.parseManifest(
        "https://anime-kitsu.strem.fun/manifest.json",
        JSONObject("""{"id":"community.anime.kitsu","name":"Anime Kitsu","resources":["meta"],"types":["anime","movie","series"],"idPrefixes":["kitsu","mal","anilist","anidb"]}"""),
    )

    // --- Pages ---------------------------------------------------------------------------------

    internal class Page(val id: String?, val named: Named?, val copy: OwnLinks.Copy? = null)

    private val http by lazy { AddonClient.http.newBuilder().cache(null).callTimeout(PAGE_MS, TimeUnit.MILLISECONDS).build() }

    /** What a page is about, or null if it won't say (or isn't a page). Throws when it can't be reached. */
    private suspend fun readPage(url: String): Page? {
        val request = runCatching { Request.Builder().url(url) }.getOrNull()
            ?.header("User-Agent", "Mozilla/5.0 (compatible; Kinostash)")?.header("Accept-Language", "en")?.header("Accept", "text/html,application/json;q=0.9")?.build() ?: return null
        return http.newCall(request).await { r ->
            // A short link (imdb.to/…, g.co/…): where it leads may say it all, even if that page turns apps away.
            val led = r.request.url.takeIf { it != request.url }?.let { TitleLinks.read(it.toString()) }
            if (led?.id != null) return@await Page(led.id, null)
            val said = (led?.named ?: led?.guess)?.let { Page(null, it) }
            // Too busy just now, which says nothing about the page.
            if (said == null && (r.code == 429 || r.code >= 500)) throw IOException("HTTP ${r.code}")
            if (r.isSuccessful) video(r)?.let { return@await Page(null, null, it) }
            val body = r.body?.takeIf { r.isSuccessful && it.contentType()?.let { t -> t.type == "text" || t.subtype.contains("json") || t.subtype.contains("html") } != false }
            val page = body?.source()?.let { source ->
                source.request(LONGEST_PAGE)
                val text = source.buffer.readString(minOf(source.buffer.size, LONGEST_PAGE), body.contentType()?.charset() ?: Charsets.UTF_8)
                runCatching { parsePage(text) }.getOrNull() // (whatever is on it can't bring the app down)
            }
            page?.takeIf { it.id != null || it.named != null } ?: said ?: page
        }
    }

    /** Not a page but a video, though its address doesn't say so. */
    private fun video(r: okhttp3.Response): OwnLinks.Copy? {
        val type = r.body?.contentType() ?: return null
        val file = r.header("Content-Disposition")?.let { Regex("""filename\*?=(?:UTF-8'')?"?([^";]+)""", RegexOption.IGNORE_CASE).find(it)?.groupValues?.get(1) }
        val isVideo = type.type == "video" || "mpegurl" in type.subtype || (type.type == "application" && file != null && FileTitle.isVideo(file))
        return if (isVideo) OwnLinks.Copy(null, r.request.url.toString(), name = file ?: r.request.url.pathSegments.lastOrNull { it.isNotBlank() }) else null
    }

    private val IMDB_LINK = Regex("""(?:imdb\.com/(?:[a-z]{2}/)?title/|imdb_?(?:id)?["'\s:=]{1,6})(tt\d{7,10})""", RegexOption.IGNORE_CASE)
    private val HEAD_TITLE = Regex("""<title[^>]*>([^<]{1,500})</title>""", RegexOption.IGNORE_CASE)
    private val META = Regex("""<meta\s[^>]{1,2000}>""", RegexOption.IGNORE_CASE)
    private val ENTITY = Regex("""&(?:#(\d{1,7})|#x([0-9a-f]{1,6})|([a-z]{2,8}));""", RegexOption.IGNORE_CASE)

    internal fun parsePage(text: String): Page {
        // A page about one title links to it on IMDb; one that links to several is about something else.
        val id = IMDB_LINK.inLong(text) { it.group(1) }.distinct().take(2).toList().singleOrNull()
        // YouTube tells what a video is called in JSON.
        if (text.startsWith("{")) return Page(id, runCatching { JSONObject(text).optString("title") }.getOrNull()?.let { TitleLinks.pageTitle(it)?.first })
        val head = text.take(HEAD)
        val tags = META.inLong(head) { it.group() }.toList()
        fun meta(name: String) = tags.firstOrNull { attribute(it, "property") == name || attribute(it, "name") == name }?.let { attribute(it, "content") }?.let(::unescape)
        val site = meta("og:site_name")
        val shared = meta("og:title")?.let { TitleLinks.pageTitle(it, site) }
        val title = HEAD_TITLE.find(head)?.let { TitleLinks.pageTitle(unescape(it.groupValues[1]), site) }
        val about = meta("og:type").orEmpty().lowercase()
        val kind = when { "episode" in about -> return Page(id, null); "movie" in about -> "movie"; "tv_show" in about -> "series"; else -> null } // (an episode's page has its own name)
        val named = if (kind != null && shared != null) shared.first.copy(year = shared.first.year ?: title?.first?.year, type = kind)
            else listOfNotNull(shared, title).let { l -> l.firstOrNull { it.first.year != null } ?: l.firstOrNull { it.second } ?: l.firstOrNull { it.first.name.length <= 60 } }?.first // a longer one is a headline
        return Page(id, named)
    }

    private fun attribute(tag: String, name: String): String? =
        Regex("""\s$name\s*=\s*(?:"([^"]*)"|'([^']*)')""", RegexOption.IGNORE_CASE).find(tag)?.let { m -> m.groupValues[1].ifEmpty { m.groupValues[2] } }

    private fun unescape(s: String): String = ENTITY.replace(s) { m ->
        val code = m.groupValues[1].toIntOrNull() ?: m.groupValues[2].toIntOrNull(16)
        if (code != null) return@replace if (Character.isValidCodePoint(code)) String(Character.toChars(code)) else ""
        when (m.groupValues[3].lowercase()) {
            "amp" -> "&"; "quot" -> "\""; "apos" -> "'"; "lt" -> "<"; "gt" -> ">"; "nbsp" -> " "
            "ndash" -> "–"; "mdash" -> "—"; "bull" -> "•"; "middot" -> "·"; "hellip" -> "…"
            "lsquo" -> "‘"; "rsquo" -> "’"; "ldquo" -> "“"; "rdquo" -> "”"
            // &eacute; and the like: a letter and its mark.
            else -> ACCENTS[m.groupValues[3].drop(1).lowercase()]?.let { Normalizer.normalize("${m.groupValues[3][0]}$it", Normalizer.Form.NFC) } ?: m.value
        }
    }
    private val ACCENTS = mapOf("acute" to '\u0301', "grave" to '\u0300', "circ" to '\u0302', "uml" to '\u0308', "tilde" to '\u0303', "cedil" to '\u0327', "ring" to '\u030A', "caron" to '\u030C')

    private const val FIRST_ADDONS_MS = 15_000L
    private const val ID_MS = 12_000L
    private const val PAGE_MS = 10_000L
    /** How long others get to say what's in a torrent: when it has no name; and when there's a name, but no title by it. */
    private const val TORRENT_MS = 60_000L
    private const val UNKNOWN_MS = 20_000L
    private const val COPIES_MS = 8_000L
    private const val SEARCH_MS = 6_000L
    /** With one title found, how long after the start of the search others may still turn up. */
    private const val OTHERS_MS = 2_000L
    /** Most of a page is read (its IMDb link can be near the end), but not something endless. */
    private const val LONGEST_PAGE = 3_000_000L
    private const val HEAD = 300_000
}
