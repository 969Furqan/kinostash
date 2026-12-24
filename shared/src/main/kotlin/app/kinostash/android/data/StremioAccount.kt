package app.kinostash.android.data

import app.kinostash.android.platform.Platform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException

/**
 * Optional sign-in to a Stremio account, used to import the addons you already installed in
 * Stremio. Talks to Stremio's public API (api.strem.io). Only the auth key is stored.
 */
class StremioAccount(
    platform: Platform, private val clock: () -> Long = System::currentTimeMillis,
    /** Stands in for the network in tests: what Stremio answers, and what time it is there. */
    private val standIn: (suspend (method: String, body: JSONObject) -> Pair<JSONObject, Long>)? = null,
    internal val dice: kotlin.random.Random = kotlin.random.Random.Default,
) {
    private val prefs = platform.prefs("stremio_account")
    private val _email = MutableStateFlow(prefs.getString("email", null))
    val email: StateFlow<String?> = _email
    private val authKey: String? get() = prefs.getString("authKey", null)

    // --- What time it is -----------------------------------------------------------------------
    // Everything your devices tell each other about has its time with it, and the later one counts. A clock that's wrong
    // (a TV box set to another time zone, say) would always win, or never: Stremio's answers say what time it really is.

    /** How much this device's clock is behind (or, negative, ahead). */
    @Volatile private var behind = 0L
    /** (It says whole seconds. Two devices that go by it mustn't call two different versions the same.) */
    private val within = dice.nextLong(1_000)
    private fun itIs(there: Long) { behind = (there - clock()).let { if (kotlin.math.abs(it) < 5_000) 0 else it + within } }

    /** A time of this device's clock, as everyone else calls it; and back. */
    fun toThere(here: Long) = here + behind
    fun toHere(there: Long) = there - behind

    /** For a change to a title: always later than the one before. (Of two versions, Stremio's own apps take the later one.) */
    fun stamp(before: Long): Long = maxOf(toThere(clock()), before + 1)

    private suspend fun call(method: String, body: JSONObject): JSONObject {
        standIn?.let { ask -> return ask(method, body).let { (said, at) -> itIs(at); said } }
        return overHttp(method, body)
    }

    private suspend fun overHttp(method: String, body: JSONObject): JSONObject = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("$API/$method")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        AddonClient.http.newCall(req).execute().use { r ->
            r.headers.getDate("Date")?.let { itIs(it.time) }
            val json = JSONObject(r.body?.string() ?: "{}")
            json.optJSONObject("error")?.let { throw IOException(it.optString("message", "Stremio API error")) }
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            json
        }
    }

    suspend fun login(email: String, password: String) {
        val res = call("login", JSONObject().put("type", "Login").put("email", email).put("password", password).put("facebook", false))
            .optJSONObject("result") ?: throw IOException("Unexpected response")
        val key = res.optString("authKey").takeIf { it.isNotBlank() } ?: throw IOException("Login failed")
        become(key, email)
    }

    /** Whose account this is changes. (Twice, as something could just be beginning with the one before.) */
    private fun become(key: String?, email: String?) {
        onAccountChanged?.invoke()
        prefs.edit().apply { if (key == null) clear() else putString("authKey", key).putString("email", email) }.apply()
        _email.value = email
        onAccountChanged?.invoke()
    }

    /** The sign-in to hand to your TV (see TvLink), or null when not signed in. */
    fun shareable(): Pair<String, String>? = authKey?.let { k -> _email.value?.let { k to it } }

    /** Signed in by another of your devices: use its sign-in here. */
    fun useSignIn(authKey: String, email: String) = become(authKey, email)

    /** Signing in or out changes whose account this is: sync state from before must go (set by Core). */
    var onAccountChanged: (() -> Unit)? = null

    fun logout() = become(null, null)

    /** Your Stremio account's addons as (transportUrl, manifest). */
    suspend fun addons(): List<Pair<String, JSONObject>> {
        val key = authKey ?: throw IOException("Not signed in")
        val res = call("addonCollectionGet", JSONObject().put("type", "AddonCollectionGet").put("authKey", key).put("update", true))
        val arr = res.optJSONObject("result")?.optJSONArray("addons") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val a = arr.getJSONObject(i)
            val url = a.optString("transportUrl").takeIf { it.startsWith("http") } ?: return@mapNotNull null
            val m = a.optJSONObject("manifest") ?: return@mapNotNull null
            url to m
        }
    }

    /**
     * Library titles and removed ids among Stremio library items. (One that's only there because you've watched some of it
     * is "temp", and "removed" too: the library doesn't have it.)
     */
    fun snapshotOf(objs: List<JSONObject>): Pair<List<LibraryItem>, Set<String>> {
        val items = mutableListOf<LibraryItem>()
        val removed = mutableSetOf<String>()
        for (o in objs) {
            val id = o.optString("_id")
            val type = o.optString("type")
            if (id.isBlank() || (type != "movie" && type != "series")) continue
            if (o.optBoolean("removed")) { removed += id; continue }
            if (o.optBoolean("temp")) continue
            // When you added it, as far as the account knows: that's how the library is sorted.
            val added = timeIn(o, "_ctime").takeIf { it > 0 } ?: timeIn(o, "_mtime")
            items += LibraryItem(id, type, o.optString("name"), o.optStr("poster"), if (added > 0) minOf(toHere(added), clock()) else clock())
        }
        return Pair(items, removed)
    }

    val isSignedIn: Boolean get() = authKey != null

    /**
     * Create a Stremio account (Stremio's own sign-up API). The user must accept Stremio's Terms
     * and Privacy Policy; [marketing] is opt-in.
     */
    suspend fun register(email: String, password: String, marketing: Boolean = false) {
        val consent = JSONObject()
        consent.put("tos", true)
        consent.put("privacy", true)
        consent.put("marketing", marketing)
        consent.put("time", java.time.Instant.now().toString())
        consent.put("from", "kinostash")
        val body = JSONObject()
        body.put("type", "Register")
        body.put("email", email)
        body.put("password", password)
        body.put("gdpr_consent", consent)
        val res = call("register", body).optJSONObject("result") ?: throw IOException("Unexpected response")
        val key = res.optString("authKey").takeIf { it.isNotBlank() } ?: throw IOException("Sign-up failed")
        prefs.edit().putString("authKey", key).putString("email", email).apply()
        _email.value = email
    }

    /** Add these addons (manifest URL -> manifest) to the account's addon collection, keeping what's there. */
    suspend fun addToAccount(addons: List<Pair<String, JSONObject>>): Int {
        val key = authKey ?: throw IOException("Not signed in")
        val get = JSONObject()
        get.put("type", "AddonCollectionGet")
        get.put("authKey", key)
        get.put("update", true)
        val current = call("addonCollectionGet", get).optJSONObject("result")?.optJSONArray("addons") ?: org.json.JSONArray()
        val have = mutableSetOf<String>()
        for (i in 0 until current.length()) have += current.getJSONObject(i).optString("transportUrl")
        var added = 0
        for ((url, manifest) in addons) {
            if (url in have) continue
            val flags = JSONObject()
            flags.put("official", false)
            flags.put("protected", false)
            val descriptor = JSONObject()
            descriptor.put("transportUrl", url)
            descriptor.put("manifest", manifest)
            descriptor.put("flags", flags)
            current.put(descriptor)
            added++
        }
        if (added > 0) {
            val set = JSONObject()
            set.put("type", "AddonCollectionSet")
            set.put("authKey", key)
            set.put("addons", current)
            call("addonCollectionSet", set)
        }
        return added
    }

    /** Every library item on the account, including watched titles not in the library (temp/removed). */
    suspend fun allLibraryItems(): List<JSONObject> {
        val key = authKey ?: return emptyList()
        val body = JSONObject()
        body.put("authKey", key)
        body.put("collection", "libraryItem")
        body.put("ids", org.json.JSONArray())
        body.put("all", true)
        val arr = call("datastoreGet", body).optJSONArray("result") ?: return emptyList()
        return (0 until arr.length()).map { arr.getJSONObject(it) }
    }

    /**
     * When each item in your Stremio library last changed (id -> epoch ms), without the items
     * themselves: a cheap way to see what changed since the last sync.
     */
    suspend fun libraryMeta(): Map<String, Long> {
        val key = authKey ?: return emptyMap()
        val body = JSONObject().put("authKey", key).put("collection", "libraryItem")
        val arr = call("datastoreMeta", body).optJSONArray("result") ?: throw IOException("Unexpected response")
        val out = HashMap<String, Long>()
        for (i in 0 until arr.length()) {
            val e = arr.optJSONArray(i) ?: continue
            val id = e.optString(0).takeIf { it.isNotBlank() } ?: continue
            val t = e.opt(1)
            out[id] = when (t) {
                is Number -> t.toLong()
                is String -> t.toLongOrNull() ?: runCatching { java.time.Instant.parse(t).toEpochMilli() }.getOrDefault(0L)
                else -> 0L
            }
        }
        return out
    }

    /** These library items, fetched in batches. */
    suspend fun libraryItems(ids: Collection<String>): List<JSONObject> =
        ids.chunked(200).flatMap { fetchLibraryItems(it) }

    /** The item, or null when the account has none. Throws when Stremio can't be reached: "couldn't ask" isn't "not there". */
    suspend fun libraryItem(id: String): JSONObject? = fetchLibraryItems(listOf(id)).firstOrNull()

    suspend fun putLibraryItem(obj: JSONObject) {
        val key = authKey ?: return
        val changes = org.json.JSONArray()
        changes.put(obj)
        val body = JSONObject()
        body.put("authKey", key)
        body.put("collection", "libraryItem")
        body.put("changes", changes)
        call("datastorePut", body)
    }

    private suspend fun fetchLibraryItems(ids: List<String>): List<JSONObject> {
        val key = authKey ?: return emptyList()
        val body = JSONObject()
        body.put("authKey", key)
        body.put("collection", "libraryItem")
        body.put("ids", org.json.JSONArray(ids))
        body.put("all", false)
        val arr = call("datastoreGet", body).optJSONArray("result") ?: return emptyList()
        return (0 until arr.length()).map { arr.getJSONObject(it) }
    }

    /** A new entry in Stremio's library-item format. */
    fun newLibraryItem(item: LibraryItem): JSONObject {
        val state = JSONObject()
        state.put("lastWatched", JSONObject.NULL)
        state.put("timeWatched", 0)
        state.put("timeOffset", 0)
        state.put("overallTimeWatched", 0)
        state.put("timesWatched", 0)
        state.put("flaggedWatched", 0)
        state.put("duration", 0)
        state.put("video_id", JSONObject.NULL)
        state.put("watched", JSONObject.NULL)
        state.put("noNotif", false)
        val hints = JSONObject()
        hints.put("defaultVideoId", JSONObject.NULL)
        hints.put("featuredVideoId", JSONObject.NULL)
        hints.put("hasScheduledVideos", false)
        val o = JSONObject()
        o.put("_id", item.id)
        o.put("name", item.name)
        o.put("type", item.type)
        o.put("poster", item.poster ?: JSONObject.NULL)
        o.put("posterShape", "poster")
        o.put("_ctime", java.time.Instant.ofEpochMilli(toThere(clock())).toString())
        o.put("removed", false)
        o.put("temp", false)
        o.put("state", state)
        o.put("behaviorHints", hints)
        return o
    }

    companion object {
        /** One of a library item's times, in milliseconds; 0 when it has none. */
        fun timeIn(o: JSONObject, name: String): Long = o.optStr(name)?.let { runCatching { java.time.Instant.parse(it).toEpochMilli() }.getOrNull() } ?: 0L

        /** Stremio's API (tests point it at a stand-in). */
        @Volatile var API = "https://api.strem.io/api"
    }
}
