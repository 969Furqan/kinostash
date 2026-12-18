package app.kinostash.android.data

import app.kinostash.android.platform.writeAtomic

import app.kinostash.android.platform.Platform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File

/**
 * Tells anime from other titles, for Home's Anime tab. Kitsu, MAL, AniList and AniDB ids are anime;
 * IMDb ids are looked up in the community anime-lists project (github.com/Fribb/anime-lists), which
 * maps every AniDB entry to its IMDb id. That list is fetched about once a week and kept on disk.
 */
object AnimeIds {
    private const val LIST_URL = "https://raw.githubusercontent.com/Fribb/anime-lists/master/anime-list-mini.json"
    private const val MAX_AGE_MS = 7L * 24 * 3600 * 1000
    private val PREFIXES = listOf("kitsu:", "mal:", "anilist:", "anidb:")

    private var file: File? = null
    @Volatile private var ids: Set<String> = emptySet()
    private val lock = Mutex()

    private val _version = MutableStateFlow(0)
    /** Goes up whenever the list changes, so screens can filter again. */
    val version: StateFlow<Int> = _version

    fun init(platform: Platform) {
        val f = File(platform.filesDir, "anime_ids.txt").also { file = it }
        ids = runCatching { f.readLines().filter { it.startsWith("tt") }.toHashSet() }.getOrDefault(emptySet())
    }

    /**
     * Only the list decides for IMDb ids, not what anime addons report: Kitsu also lists some western
     * cartoons (e.g. Avatar: The Last Airbender), which would then hop between tabs depending on
     * which Kitsu pages happened to load.
     */
    fun isAnime(id: String): Boolean = PREFIXES.any { id.startsWith(it) } || id in ids
    /** Also true for anything an anime catalog listed (on the Anime tab's own rows). */
    fun isAnime(m: MetaPreview): Boolean = m.anime || isAnime(m.id)

    /** Make sure the list is there and not too old (downloads it if needed). Safe to call often. */
    suspend fun ensure() {
        val f = file ?: return
        val age = System.currentTimeMillis() - f.lastModified()
        if (ids.isNotEmpty() && age < MAX_AGE_MS) return
        lock.withLock {
            if (ids.isNotEmpty() && System.currentTimeMillis() - f.lastModified() < MAX_AGE_MS) return
            val fresh = runCatching { download() }.getOrNull()
            if (fresh.isNullOrEmpty()) return
            ids = fresh
            runCatching { f.writeAtomic(fresh.joinToString("\n")) }
            _version.value++
        }
    }

    // The file is a few MB of JSON; only the IMDb ids matter, so pick them out without parsing it.
    private suspend fun download(): Set<String> = withContext(Dispatchers.IO) {
        AddonClient.http.newCall(Request.Builder().url(LIST_URL).build()).execute().use { res ->
            if (!res.isSuccessful) error("HTTP ${res.code}")
            Regex("tt\\d{7,}").findAll(res.body?.string().orEmpty()).map { it.value }.toHashSet()
        }
    }
}
