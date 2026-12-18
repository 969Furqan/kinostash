package app.kinostash.android.data

import app.kinostash.android.platform.writeAtomic

import app.kinostash.android.platform.Platform
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Installed addons (persisted), plus helpers that query all of them. */
class AddonRepository(platform: Platform) {
    private val file = File(platform.filesDir, "addons.json")

    /** Raw (transportUrl, manifest) entries: the persisted source of truth, in display order. */
    @Volatile
    private var entries: List<Pair<String, JSONObject>> = load()

    /** Entry by entry: one damaged addon doesn't lose the rest. An unreadable file is kept aside, not overwritten by the defaults. */
    private fun load(): List<Pair<String, JSONObject>> {
        if (!file.isFile) return emptyList()
        val arr = runCatching { JSONArray(file.readText()) }.getOrElse {
            runCatching { file.copyTo(File(file.path + ".unreadable"), overwrite = true) }
            return emptyList()
        }
        return (0 until arr.length()).mapNotNull { i ->
            runCatching { arr.getJSONObject(i).let { o -> o.getString("transportUrl") to o.getJSONObject("manifest") } }.getOrNull()
        }
    }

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
        runCatching {
            val arr = JSONArray()
            list.forEach { (url, m) -> arr.put(JSONObject().put("transportUrl", url).put("manifest", m)) }
            file.writeAtomic(arr.toString())
        }
    }

    /** Installed addons as (manifest URL, raw manifest), e.g. to add them to a Stremio account. */
    fun rawEntries(): List<Pair<String, JSONObject>> = entries

    /** First launch: install the defaults (Cinemeta for catalogs/metadata, Torrentio, OpenSubtitles). */
    private val prefs = platform.prefs("addon_repo")

    suspend fun ensureDefaults() {
        if (_addons.value.isEmpty() || prefs.getBoolean(DEFAULTS_PENDING, false)) {
            // First launch, or one whose installs didn't all go through (no network halfway):
            // each default is installed until it has been once; one removed after that stays removed.
            val done = prefs.getStringSet(DEFAULTS_DONE, emptySet()).orEmpty().toMutableSet()
            for (url in DEFAULT_ADDONS) {
                if (url in done) continue
                if (runCatching { install(url) }.isSuccess) done += url
            }
            prefs.edit().putStringSet(DEFAULTS_DONE, done).putBoolean(DEFAULTS_PENDING, done.size < DEFAULT_ADDONS.size)
                .putBoolean(BUNDLED_TORRENTSDB, true).apply()
            return
        }
        // Sources bundled after someone installed: added once (removing one later keeps it removed).
        if (!prefs.getBoolean(BUNDLED_TORRENTSDB, false)) {
            runCatching { if (_addons.value.none { it.id == TORRENTSDB_ID }) install(TORRENTSDB) }
                .onSuccess { prefs.edit().putBoolean(BUNDLED_TORRENTSDB, true).apply() }
        }
    }

    suspend fun install(rawUrl: String): Addon {
        val url = AddonClient.normalizeManifestUrl(rawUrl)
        // Asked for now, past any cached copy or cool-down: a reinstall is for picking up changes.
        val json = AddonClient.getJson(url, fresh = true)
        val addon = AddonClient.parseManifest(url, json)
        // Reinstalled (or newly configured): start its record afresh.
        AddonClient.health.reset(addon.baseUrl)
        change { list -> list.filterNot { (u, m) -> u == url || m.optString("id") == addon.id } + (url to json) }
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

    private fun searchKey(query: String, type: String?) = "${type.orEmpty()}|${query.trim().lowercase()}"

    /** Finished results for a search done in the last few minutes (shown instantly, no waiting). */
    fun cachedSearch(query: String, type: String? = null): List<SearchSection>? = searches.peek(searchKey(query, type))

    /**
     * Search every searchable catalog, or only catalogs of [type] ("movie", "series") when given.
     * "anime" searches anime catalogs plus the anime among movie and series results.
     * Sections arrive as each catalog answers.
     */
    fun searchFlow(query: String, type: String? = null): Flow<Partial<SearchSection>> = searches.get(searchKey(query, type)) {
        val anime = type == "anime"
        val targets = _addons.value.flatMap { a -> a.catalogs.filter { it.supportsSearch && (type == null || it.type == type || (anime && it.type in listOf("movie", "series"))) }.map { a to it } }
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
                    items = AddonClient.catalog(a, c, search = query.trim()).distinctBy { it.type + it.id }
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
    suspend fun meta(type: String, id: String): MetaDetail? {
        val candidates = _addons.value.filter { it.supports("meta", type, id) }
            .sortedBy { if (AddonClient.health.statusOf(it.baseUrl)?.state == AddonHealth.State.DOWN) 1 else 0 }
        return firstInOrder(candidates, META_HEDGE_MS) { a -> AddonClient.meta(a, type, id) }
    }

    /** Every addon's streams for one video, arriving as each addon answers (and kept a few minutes). */
    fun streamsFlow(type: String, id: String, fresh: Boolean = false): Flow<Partial<StreamItem>> =
        streamRuns.get("$type|$id", fresh) { fetchStreams(type, id, fresh) }

    /** Start loading [id]'s streams now, so the list (or Play) is instant when it's needed. */
    fun prefetchStreams(type: String, id: String) = streamRuns.prefetch("$type|$id") { fetchStreams(type, id) }

    private fun fetchStreams(type: String, id: String, fresh: Boolean = false) = fanOut(
        _addons.value.filter { it.supports("stream", type, id) }, timeoutMs = AddonHttp.Kind.STREAM.baseMs,
        timeoutFor = { a -> AddonClient.health.budget(a.baseUrl, AddonHttp.Kind.STREAM.baseMs, AddonHttp.Kind.STREAM.maxMs) },
        name = { a -> a.name },
        fetch = { a -> AddonClient.streams(a, type, id, fresh) },
        merge = { StreamAggregator.aggregate(it.flatten(), hideJunk = runCatching { app.kinostash.android.Core.settings.hideJunkStreams }.getOrDefault(true)) },
    )

    suspend fun streams(type: String, id: String): List<StreamItem> = streamsFlow(type, id).last().items

    /**
     * Subtitles from every addon. With [extra] (the file's hash, size and name, see VideoHash) ones
     * matching this exact file come first; an addon that can't take it is asked without.
     */
    suspend fun subtitles(type: String, id: String, extra: String = ""): List<SubtitleItem> = coroutineScope {
        _addons.value.filter { it.supports("subtitles", type, id) }
            .map { a ->
                async {
                    (if (extra.isNotBlank()) runCatching { AddonClient.subtitles(a, type, id, extra) }.getOrNull()?.takeIf { it.isNotEmpty() } else null)
                        ?: runCatching { AddonClient.subtitles(a, type, id) }.getOrDefault(emptyList())
                }
            }
            .awaitAll().flatten()
    }

    companion object {
        /** Ask the next meta addon too when the one before hasn't answered in this long. */
        const val META_HEDGE_MS = 3_000L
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
    }
}
