package app.kinostash.android.data

import app.kinostash.android.platform.Platform
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Installed addons (persisted), plus helpers that query all of them. */
class AddonRepository(platform: Platform, private val links: OwnLinks? = null) {
    private val file = SavedFile(File(platform.filesDir, "addons.json"))

    /** Raw (transportUrl, manifest) entries: the persisted source of truth, in display order. */
    @Volatile
    private var entries: List<Pair<String, JSONObject>> = load()

    private fun load(): List<Pair<String, JSONObject>> = file.load { text ->
        SavedFile.list(text) { arr, i -> arr.getJSONObject(i).let { o -> o.getString("transportUrl") to o.getJSONObject("manifest") } }
    }.orEmpty()

    private val _addons = MutableStateFlow(parse(entries))
    val addons: StateFlow<List<Addon>> = _addons

    private fun parse(list: List<Pair<String, JSONObject>>) =
        list.mapNotNull { (url, m) -> runCatching { AddonClient.parseManifest(url, m) }.getOrNull() }

    /** Change the list from what it is at that moment, so two changes at once can't undo each other. */
    @Synchronized
    private fun change(f: (List<Pair<String, JSONObject>>) -> List<Pair<String, JSONObject>>) = commit(f(entries))

    @Synchronized
    private fun commit(list: List<Pair<String, JSONObject>>) {
        entries = list
        _addons.value = parse(list)
        val arr = JSONArray()
        list.forEach { (url, m) -> arr.put(JSONObject().put("transportUrl", url).put("manifest", m)) }
        file.save(arr.toString())
        // Results kept from the addons as they were lack a new addon's (and still have a removed one's).
        searches.clear()
        streamRuns.clear()
    }

    /** Installed addons as (manifest URL, raw manifest), e.g. to add them to a Stremio account. */
    fun rawEntries(): List<Pair<String, JSONObject>> = entries

    private val prefs = platform.prefs("addon_repo")
    private val settingUp = Mutex()
    private val _installingFirst = MutableStateFlow(false)
    /** The first addons are being installed at this moment. */
    val installingFirst: StateFlow<Boolean> = _installingFirst
    /** Some of the first addons are still to come: being installed, or waiting for the internet. */
    val awaitsFirst: Boolean get() = prefs.getBoolean(DEFAULTS_PENDING, false)

    /**
     * First launch: install the defaults (Cinemeta for catalogs/metadata, Torrentio, OpenSubtitles).
     * [again]: asked for by someone who removed them all.
     */
    suspend fun installFirst(again: Boolean = false) = settingUp.withLock {
        if (_addons.value.isEmpty() || awaitsFirst) {
            // First launch, or one whose installs didn't all go through (no network, or closed halfway):
            // each default is installed until it has been once; one removed after that stays removed.
            val done = if (again) mutableSetOf() else prefs.getStringSet(DEFAULTS_DONE, emptySet()).orEmpty().toMutableSet()
            fun missing() = firstAddons.filter { it !in done }
            prefs.edit().putBoolean(DEFAULTS_PENDING, missing().isNotEmpty()).putBoolean(BUNDLED_TORRENTSDB, true).apply()
            if (missing().isEmpty()) return@withLock
            _installingFirst.value = true
            try {
                for (url in missing()) {
                    if (runCatching { install(url) }.isFailure) continue
                    done += url
                    prefs.edit().putStringSet(DEFAULTS_DONE, done.toSet()).putBoolean(DEFAULTS_PENDING, missing().isNotEmpty()).apply()
                }
            } finally { _installingFirst.value = false }
            return@withLock
        }
        // Sources bundled after someone installed: added once (removing one later keeps it removed).
        if (!prefs.getBoolean(BUNDLED_TORRENTSDB, false)) {
            runCatching { if (_addons.value.none { it.id == TORRENTSDB_ID }) install(TORRENTSDB) }
                .onSuccess { prefs.edit().putBoolean(BUNDLED_TORRENTSDB, true).apply() }
        }
    }

    /**
     * Right after installing, the first addons may still be on their way: waits for one, up to
     * [maxMs]. False when they couldn't be had. (Without any because they were all removed, there's
     * nothing to wait for.)
     */
    suspend fun firstOnes(maxMs: Long): Boolean {
        if (_addons.value.isNotEmpty() || !awaitsFirst) return true
        val installing = background.launch { runCatching { installFirst() } } // (once more, if that failed before)
        withTimeoutOrNull(maxMs) {
            coroutineScope {
                val one = launch { _addons.first { it.isNotEmpty() } }
                select { one.onJoin {}; installing.onJoin {} }
                one.cancel()
            }
        }
        return _addons.value.isNotEmpty()
    }

    suspend fun install(rawUrl: String): Addon {
        val url = AddonClient.normalizeManifestUrl(rawUrl)
        // Asked for now, past any cached copy or cool-down: a reinstall is for picking up changes.
        val json = AddonClient.getJson(url, fresh = true)
        val addon = AddonClient.parseManifest(url, json)
        // Reinstalled (or newly configured): start its record afresh.
        AddonClient.health.reset(addon.baseUrl)
        change { list ->
            // The same one with other settings takes the old one's place in the order.
            val old = list.withIndex().filter { (_, e) -> e.first == url || e.second.optString("id") == addon.id }.map { it.index }
            list.filterIndexed { i, _ -> i !in old }.toMutableList().apply { add(old.firstOrNull() ?: size, url to json) }
        }
        return addon
    }

    /** Replace all addons with this list of (transportUrl, manifest) e.g. from a Stremio account. */
    fun replaceAll(items: List<Pair<String, JSONObject>>) {
        val valid = items.filter { (url, m) -> runCatching { AddonClient.parseManifest(url, m) }.isSuccess }
        if (valid.isNotEmpty()) commit(valid)
    }

    fun remove(addon: Addon) = change { list -> list.filterNot { it.first == addon.transportUrl } }

    fun move(addon: Addon, up: Boolean) = change { current ->
        val list = current.toMutableList()
        val i = list.indexOfFirst { it.first == addon.transportUrl }
        val j = if (up) i - 1 else i + 1
        if (i >= 0 && j in list.indices) list[i] = list[j].also { list[j] = list[i] }
        list
    }

    // --- aggregate queries ------------------------------------------------------------------

    /** Catalogs that can be shown on the home screen (no required extras). */
    fun homeCatalogs(): List<Pair<Addon, CatalogDef>> =
        _addons.value.flatMap { a -> a.catalogs.filter { !it.requiresExtra }.map { a to it } }

    /** One result section per searchable catalog. */
    data class SearchSection(val key: String, val title: String, val items: List<MetaPreview>)

    private val background = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
    private val searches = ProgressiveCache<SearchSection>(background, max = 32, ttlMs = 10 * 60_000L)
    private val streamRuns = ProgressiveCache<StreamItem>(background, max = 24, ttlMs = 10 * 60_000L)
    private val numbers = OtherNumbers(File(platform.filesDir, "other_numbers.txt"), background, ::meta)

    private fun searchKey(query: String, type: String?) = "${type.orEmpty()}|${query.trim().lowercase()}"

    /** The catalogs a search asks: every searchable one, or the ones that can have titles of [type]. */
    private fun searchable(type: String?): List<Pair<Addon, CatalogDef>> = _addons.value.flatMap { a ->
        a.catalogs.filter { it.supportsSearch && (type == null || it.type == type || (type == "anime" && it.type in listOf("movie", "series"))) }.map { a to it }
    }

    /** Whether any installed addon can be searched at all (for titles of [type]). */
    fun canSearch(type: String? = null): Boolean = searchable(type).isNotEmpty()

    /** Finished results for a search done in the last few minutes (shown instantly, no waiting). */
    fun cachedSearch(query: String, type: String? = null): List<SearchSection>? = searches.peek(searchKey(query, type))

    /** The last results of a search, also while some are still coming in, or when they're too old to be [cachedSearch]. */
    fun lastSearch(query: String, type: String? = null): Partial<SearchSection>? = searches.latest(searchKey(query, type))

    /**
     * Search every searchable catalog, or only catalogs of [type] ("movie", "series") when given.
     * "anime" searches anime catalogs plus the anime among movie and series results.
     * Sections arrive as each catalog answers. [fresh]: ask again even if there are recent results ("Try again").
     */
    fun searchFlow(query: String, type: String? = null, fresh: Boolean = false): Flow<Partial<SearchSection>> = searches.get(searchKey(query, type), fresh) {
        val anime = type == "anime"
        val targets = searchable(type)
        fanOut(
            targets, timeoutMs = AddonHttp.Kind.SEARCH.baseMs,
            // A search addon known to be slow gets a little longer instead of always being cut off.
            timeoutFor = { (a, _) -> AddonClient.health.budget(a.baseUrl, AddonHttp.Kind.SEARCH.baseMs, AddonHttp.Kind.SEARCH.maxMs) },
            name = { (a, _) -> a.name },
            fetch = { (a, c) ->
                // Movie/series results need the anime ID list to be filtered; anime catalogs don't.
                val needsIds = anime && c.type in listOf("movie", "series")
                if (needsIds) runCatching { AnimeIds.ensure() }
                // Several catalogs share a name (e.g. Cinemeta's "Popular" for movies and for
                // series), so the key includes the addon, type and catalog id.
                val typeLabel = when (c.type) { "movie" -> "Movies"; "series" -> "Series"; "anime" -> "Anime"; else -> c.type.replaceFirstChar { it.uppercase() } }
                SearchSection(
                    key = "${a.transportUrl}|${c.type}|${c.id}",
                    title = "${c.name} · $typeLabel · ${a.name}",
                    items = AddonClient.catalog(a, c, search = query.trim(), fresh = fresh).distinctBy { it.type + it.id }
                        .filter { !needsIds || AnimeIds.isAnime(it) },
                )
            },
            merge = { list -> SearchDedupe.apply(list.filter { it.items.isNotEmpty() }.distinctBy { it.key }) },
        )
    }

    /**
     * Settings' "Check now" for an addon marked not responding: ask it for its manifest straight
     * away, so its status shows the real answer (working again, or still down for a while longer).
     */
    fun checkNow(addon: Addon) {
        background.launch { runCatching { AddonClient.getJson(addon.transportUrl, fresh = true) } }
    }

    @Volatile private var warmedAt = 0L

    /**
     * Open connections to the search addons now (the search box got focus), so the first search
     * doesn't also pay for connecting: on a phone that can be most of a second. At most once a minute.
     */
    fun warmSearch() {
        val now = System.currentTimeMillis()
        if (now - warmedAt < 60_000) return
        warmedAt = now
        _addons.value.filter { a -> a.catalogs.any { it.supportsSearch } }.forEach { a ->
            background.launch {
                runCatching {
                    AddonClient.http.newCall(okhttp3.Request.Builder().url(a.transportUrl).header("User-Agent", "Kinostash").build()).execute().close()
                }
            }
        }
    }

    suspend fun search(query: String, type: String? = null): List<SearchSection> = searchFlow(query, type).last().items

    /**
     * A title's details from the first addon (in your order) that has them. The next addon is
     * asked too if the one before it fails, or hasn't answered within [META_HEDGE_MS], so one slow
     * or broken addon doesn't hold up the title page; an earlier addon's answer still wins when it
     * comes in time. Addons currently being skipped (not responding) go last.
     */
    suspend fun meta(type: String, id: String): MetaDetail? = look(id, type).meta

    /** [meta] as it is right now, not as it was when it was last loaded. */
    suspend fun metaNow(type: String, id: String): MetaDetail? =
        _addons.value.filter { it.supports("meta", type, id) }.firstNotNullOfOrNull { a -> runCatching { AddonClient.meta(a, type, id, fresh = true) }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }.getOrNull() }

    /** A title's details and what it was asked for as, or none. [answered]: false when that may only be because an addon didn't answer. */
    class Looked(val meta: MetaDetail?, val type: String?, val answered: Boolean)

    /**
     * [meta], for when it matters whether there's no such title or just no answer, or when only the id
     * is known. An addon asked for several [types] says what the title is: the first of them it has
     * (and that [fits]). One that leaves any of those questions open says nothing: the same id can
     * bring up something else altogether as another type.
     */
    suspend fun look(id: String, vararg types: String, fits: (type: String, meta: MetaDetail) -> Boolean = { _, _ -> true }): Looked {
        // The page of a link you opened: nobody else knows it (or should).
        if (OwnLinks.isOwn(id)) return links?.meta(id)?.takeIf { it.type in types }.let { Looked(it, it?.type, answered = true) }
        val candidates = _addons.value.filter { a -> types.any { a.supports("meta", it, id) } }
            .sortedBy { if (AddonClient.health.statusOf(it.baseUrl)?.state == AddonHealth.State.DOWN) 1 else 0 }
        val answers = java.util.concurrent.atomic.AtomicInteger()
        val found = firstInOrder(candidates, META_HEDGE_MS) { a ->
            coroutineScope {
                val asked = types.filter { a.supports("meta", it, id) }.map { t -> t to async { runCatching { AddonClient.meta(a, t, id) } } }
                asked.firstNotNullOfOrNull { (t, m) -> m.await().getOrThrow()?.takeIf { fits(t, it) }?.let { it to t } }.also { coroutineContext.cancelChildren() }
            }.also { answers.incrementAndGet() }
        }
        return Looked(found?.first, found?.second, found != null || answers.get() == candidates.size)
    }

    /** The addon at [rawUrl], as it introduces itself, without installing it. */
    suspend fun preview(rawUrl: String): Addon = AddonClient.normalizeManifestUrl(rawUrl).let { AddonClient.parseManifest(it, AddonClient.getJson(it, fresh = true)) }

    /** Every addon's streams for one video, arriving as each addon answers (and kept a few minutes). */
    fun streamsFlow(type: String, id: String, fresh: Boolean = false): Flow<Partial<StreamItem>> =
        streamRuns.get("$type|$id", fresh) { fetchStreams(type, id, fresh) }

    /**
     * The copies of a video to choose one from now, without waiting long for an addon that's slow or
     * down. [waitMs]: how long to give the others with these copies in (see [settle]).
     */
    suspend fun streamsSoon(type: String, id: String, waitMs: (List<StreamItem>) -> Long?): Partial<StreamItem> {
        val copies = streamsFlow(type, id)
        return copies.settle(streamRuns.askedAt("$type|$id") ?: System.currentTimeMillis(), waitMs = waitMs)
    }

    /**
     * Asks only the addons that didn't answer for a video once more, and puts what they have with the
     * rest, also for whoever looks next. Often an addon's server went on working on it and has it by
     * now. [now]: someone's waiting, so even one that's being skipped for failing too often is asked.
     * Null when it wasn't asked for before, or is being asked for afresh.
     */
    suspend fun askMissing(type: String, id: String, now: Boolean = false): Partial<StreamItem>? {
        val key = "$type|$id"
        val had = streamRuns.ended(key) ?: return null
        val more = askForStreams(understand("stream", type, id).filter { it.name in had.failed }, type, id, now).last()
        if (more.items.isEmpty() && more.failed == had.failed) return had
        return Partial(together(listOf(had.items, more.items)), complete = true, failed = more.failed).also { streamRuns.add(key, had, it) }
    }

    /** Start loading [id]'s streams now, so the list (or Play) is instant when it's needed. */
    fun prefetchStreams(type: String, id: String) = streamRuns.prefetch("$type|$id") { fetchStreams(type, id) }

    private fun fetchStreams(type: String, id: String, fresh: Boolean = false) = askForStreams(
        // The links you opened yourself count as one more addon.
        listOfNotNull(OwnLinks.ADDON.takeIf { links?.hasCopy(id) == true }) + (if (OwnLinks.isOwn(id)) emptyList() else understand("stream", type, id)),
        type, id, fresh,
    )

    /** The addons that can say something about [id], be it by what it's called elsewhere ([OtherNumbers]). */
    private fun understand(what: String, type: String, id: String): List<Addon> {
        val others = OtherNumbers.kinds(id)
        return _addons.value.filter { a -> a.supports(what, type, id) || others.any { a.supports(what, type, it) } }
    }

    /**
     * No addon can be asked for the copies of [id]: it's known by another site's number only, by which hardly any goes, and it has
     * none of those they do go by (a new Chinese show, mostly).
     */
    suspend fun isUnlisted(type: String, id: String): Boolean = OtherNumbers.isForeign(id) && type == "series" && numbers.all(type, id).isEmpty()

    /** What a video is called elsewhere, worked out once for everyone who's asked about it. (A long show's page takes a while to read.) */
    private inner class Names(private val type: String, private val id: String) {
        private val lock = Mutex(); private var known: List<OtherNumbers.Name>? = null
        suspend fun all(): List<OtherNumbers.Name> = lock.withLock { known ?: numbers.all(type, id).also { known = it } }
    }

    /**
     * What an addon is asked: for the copies of a video by its own id, or by the [nth] of those it has elsewhere. [before]: how many
     * it had by the ones before (null: it didn't answer), and [now] with this one.
     */
    private class Ask(val addon: Addon, val nth: Int?, val before: CompletableDeferred<Int?>?) { val now = CompletableDeferred<Int?>() }

    /**
     * Every addon is asked by the video's own id. One that doesn't go by those is asked by what it's called elsewhere, and so is
     * one that had hardly anything: anime are often listed under one of their numbers only.
     */
    private fun askForStreams(who: List<Addon>, type: String, id: String, fresh: Boolean): Flow<Partial<StreamItem>> {
        val kinds = OtherNumbers.kinds(id)
        val names = Names(type, id)
        val asks = who.flatMap { a ->
            val own = Ask(a, null, null).takeIf { a === OwnLinks.ADDON || a.supports("stream", type, id) }
            val more = if (a === OwnLinks.ADDON || kinds.none { a.supports("stream", type, it) }) 0 else NAMES
            (0 until more).fold(listOfNotNull(own)) { l, n -> l + Ask(a, n, l.lastOrNull()?.now) }
        }.sortedBy { if (it.nth == null) -1 else it.nth }
        val base = AddonHttp.Kind.STREAM.baseMs; val most = AddonHttp.Kind.STREAM.maxMs
        fun budget(a: Addon) = AddonClient.health.budget(a.baseUrl, base, most)
        return fanOut(
            asks, timeoutMs = base,
            // (One that's asked once more ends by itself: that it has no more to say isn't worth a word.)
            timeoutFor = { q -> if (q.nth == null) budget(q.addon) else if (q.before == null) budget(q.addon) + NUMBER_MS else (q.nth + 2) * (most + NUMBER_MS) },
            name = { q -> q.addon.name },
            fetch = { q ->
                var had: Int? = null
                try {
                    if (q.nth == null) (if (q.addon === OwnLinks.ADDON) links!!.streams(id) else AddonClient.streams(q.addon, type, id, fresh)).also { l -> had = l.count { it.isPlayable } }
                    else {
                        had = if (q.before == null) 0 else q.before.await()
                        val soFar = had?.takeIf { it < HARDLY_ANY } ?: return@fanOut null
                        suspend fun name() = names.all().filter { q.addon.supports("stream", type, it.id) }.getOrNull(q.nth)
                        if (q.before == null) {
                            had = null // (until it has answered)
                            val n = name()
                            (if (n == null) emptyList() else AddonClient.streams(q.addon, type, n.id, fresh).filter { n.fits(it.filename) }).also { l -> had = l.count { it.isPlayable } }
                        } else {
                            val n = withTimeoutOrNull(NUMBER_MS) { name() } ?: return@fanOut null
                            withTimeoutOrNull(base) { runCatching { AddonClient.streams(q.addon, type, n.id, fresh) }.getOrNull() }?.filter { n.fits(it.filename) }?.also { l -> had = soFar + l.count { it.isPlayable } }
                        }
                    }
                } finally { q.now.complete(had) }
            },
            merge = { OtherEpisodes.mark(id, together(it), app.kinostash.android.ui.MetaCache.get(type, id.substringBeforeLast(':').substringBeforeLast(':'))?.name) },
        )
    }

    private fun together(lists: List<List<StreamItem>>) =
        StreamAggregator.aggregate(lists.flatten(), hideJunk = runCatching { app.kinostash.android.Core.settings.hideJunkStreams }.getOrDefault(true))
            .onEach { it.sound } // (read here, not when the list is drawn; what's marked later keeps none of it, but that's few)

    init { links?.onChange = { streamRuns.clear() } }

    /** A setting that decides which streams are listed changed: put the lists together again. */
    fun streamRulesChanged() = streamRuns.clear()

    suspend fun streams(type: String, id: String): List<StreamItem> = streamsFlow(type, id).last().items

    /**
     * Subtitles from every addon. With [extra] (the file's hash, size and name, see VideoHash) ones
     * matching this exact file come first; an addon that can't take it is asked without.
     */
    /**
     * Every addon's subtitles for this video, in the addons' order. [some] gets those that are there each time
     * another one has answered. One that takes longer than [withinMs] is left out: it mustn't keep the others' from you.
     */
    suspend fun subtitles(type: String, id: String, extra: String = "", withinMs: Long = 10_000, some: (List<SubtitleItem>) -> Unit = {}): List<SubtitleItem> = coroutineScope {
        val asked = if (OwnLinks.isOwn(id)) emptyList() else understand("subtitles", type, id)
        val answers = arrayOfNulls<List<SubtitleItem>>(asked.size); val names = Names(type, id)
        fun there() = answers.filterNotNull().flatten()
        asked.mapIndexed { i, a ->
            async {
                val got = withTimeoutOrNull(withinMs) {
                    // (Most only go by IMDb's numbers.)
                    val by = if (a.supports("subtitles", type, id)) id else names.all().firstOrNull { a.supports("subtitles", type, it.id) }?.id ?: return@withTimeoutOrNull null
                    (if (extra.isNotBlank()) runCatching { AddonClient.subtitles(a, type, by, extra) }.getOrNull()?.takeIf { it.isNotEmpty() } else null)
                        ?: runCatching { AddonClient.subtitles(a, type, by) }.getOrDefault(emptyList())
                }
                if (!got.isNullOrEmpty()) synchronized(answers) { answers[i] = got; some(there()) }
            }
        }.awaitAll()
        synchronized(answers) { there() }
    }

    companion object {
        /** Ask the next meta addon too when the one before hasn't answered in this long. */
        const val META_HEDGE_MS = 3_000L
        /** With fewer copies than this by one id, an addon is asked by the next one as well. */
        private const val HARDLY_ANY = 5
        /** So many ids of a video that it has elsewhere are tried at most (see [OtherNumbers.all]). */
        private const val NAMES = 3
        /** What finding the other id may take. */
        private const val NUMBER_MS = 12_000L
        const val TORRENTSDB = "https://torrentsdb.com/manifest.json"
        private const val TORRENTSDB_ID = "com.torrentsdb.addon"
        private const val BUNDLED_TORRENTSDB = "bundled_torrentsdb"
        private const val DEFAULTS_DONE = "defaults_installed"
        private const val DEFAULTS_PENDING = "defaults_pending"
        val DEFAULT_ADDONS = listOf(
            "https://v3-cinemeta.strem.io/manifest.json",
            "https://torrentio.strem.fun/manifest.json",
            // A second torrent source (YTS, EZTV, 1337x, TPB, Nyaa, …): more streams and peers, no setup.
            "https://torrentsdb.com/manifest.json",
            "https://opensubtitles-v3.strem.io/manifest.json",
        )
        /** What [installFirst] installs. (Replaced in tests.) */
        internal var firstAddons = DEFAULT_ADDONS
    }
}
