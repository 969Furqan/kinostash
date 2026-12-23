package app.kinostash.android.groups


import app.kinostash.android.Core
import app.kinostash.android.data.OwnLinks
import app.kinostash.android.data.StreamItem
import app.kinostash.android.data.SubtitleItem
import app.kinostash.android.downloads.DownloadMeta
import app.kinostash.android.downloads.DownloadStatus
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.platform.Platform
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * A group you belong to. Groups have a username ([handle]) and a password: both the encryption [key]
 * and the relay access [token] are derived from them on this device. The key never leaves members'
 * devices; the relay only learns (a hash of) the token, which can't be turned back into the key.
 * Older groups made with an invite code have no handle.
 */
data class Group(
    val id: String, val key: String, val name: String, val autoDownload: Boolean = true, val joinedAt: Long = System.currentTimeMillis(),
    val handle: String? = null, val token: String = legacyToken(key),
    /** Join this group's watch parties as soon as they start (or when the app opens during one). */
    val autoJoin: Boolean = false,
) {
    /** Share this to invite someone: it contains the group id and key. */
    val inviteCode: String get() = "KS-" + b64(Base64.getUrlDecoder().decode(id) + Base64.getUrlDecoder().decode(key))

    companion object {
        /** Group usernames: 3–32 of a–z, 0–9, dot, dash, underscore (case-insensitive). */
        fun normalizeHandle(h: String) = h.trim().lowercase().takeIf { it.matches(Regex("[a-z0-9._-]{3,32}")) }

        /** Derive (id, key, token) from a group username and password. Slow on purpose (PBKDF2). */
        fun derive(handle: String, password: String): Triple<String, String, String> {
            val id = b64(MessageDigest.getInstance("SHA-256").digest("kinostash-group:$handle".toByteArray())).take(24)
            val spec = javax.crypto.spec.PBEKeySpec(password.toCharArray(), "kinostash:$handle".toByteArray(), 120_000, 512)
            val out = javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            return Triple(id, b64(out.copyOfRange(0, 32)), b64(out.copyOfRange(32, 64)))
        }

        fun legacyToken(key: String) = b64(MessageDigest.getInstance("SHA-256").digest("kinostash-auth:$key".toByteArray()))

        fun parseInvite(code: String): Pair<String, String>? = runCatching {
            val raw = Base64.getUrlDecoder().decode(code.trim().substringAfterLast('/').removePrefix("KS-"))
            if (raw.size != 48) return null
            b64(raw.copyOfRange(0, 16)) to b64(raw.copyOfRange(16, 48))
        }.getOrNull()
    }
}

/** [account]: hash of the member device's Stremio account (null if not signed in), see [Groups.myAccount]. */
data class Member(val id: String, val name: String, val seen: Long, val device: String, val account: String? = null)

/** A download the group host shared: every member's app queues it. */
data class GroupDownload(
    val id: String, val stream: StreamItem, val meta: DownloadMeta, val addedBy: String, val addedAt: Long,
    /** Account of the device that shared it ([Groups.myAccount]); null for older shares. */
    val account: String? = null,
)

/** The group's current watch party (stored in the group so late joiners can catch up). */
data class Party(
    val id: String, val hostId: String, val hostName: String,
    val title: String, val metaType: String, val metaId: String, val videoId: String, val metaName: String,
    val poster: String?, val label: String?, val stream: StreamItem?,
    val playing: Boolean, val positionMs: Long, val at: Long, val rate: Float,
    /** Anyone (not just the host) can play/pause/seek. */
    val everyone: Boolean,
    /** Host paused automatically while someone buffers. */
    val holdFor: String? = null,
    /** Ready check: everyone loads the video and waits; the host starts a countdown when all are ready. */
    val lobby: Boolean = false,
    /** Counts the changes, to tell what was said knowing of another one from what was said at the same moment. (0: from before 1.23.0.) */
    val rev: Int = 0,
    /** A player said this by itself (it waits for someone, say), not a person. */
    val auto: Boolean = false,
    /** What a person did last (who, and which of theirs): what a player says by itself may not have known about it. */
    val act: String? = null,
    /** The party this one goes on from (the episode before). */
    val after: String? = null,
) {
    /** Playing at relay time [now] (a start time in the future is the countdown). */
    fun playingAt(now: Long) = playing && now >= at
    /** Where playback should be at relay time [now]. */
    fun expectedAt(now: Long) = if (playingAt(now)) positionMs + ((now - at) * rate).toLong() else positionMs
}

/**
 * The relay's clock, as it's known here. Each of its messages says when it was sent and gets here a
 * little later, now and then seconds later: the quickest of the last minutes is nearest to the truth.
 * (Counted on this device's own steady clock: the time of day can be set while a film plays.)
 */
class RelayClock(private val steady: () -> Long = { System.nanoTime() / 1_000_000 }) {
    /** When it was heard, and how far ahead of [steady] the relay seemed to be: only those that may still turn out to be the best. */
    private val heard = ArrayDeque<Pair<Long, Long>>()
    @Volatile private var ahead: Long? = null

    @Synchronized fun heard(saidAt: Long) {
        val now = steady(); val seems = saidAt - now
        while (heard.isNotEmpty() && heard.last().second <= seems) heard.removeLast()
        heard.addLast(now to seems)
        while (now - heard.first().first > 5 * 60_000) heard.removeFirst()
        ahead = heard.first().second
    }

    fun now(): Long = ahead?.let { steady() + it } ?: System.currentTimeMillis()
}

/** Live state of one group as seen through the relay. */
data class GroupLive(
    val connected: Boolean = false,
    val name: String? = null,
    val hostId: String? = null,
    val members: List<Member> = emptyList(),
    val downloads: List<GroupDownload> = emptyList(),
    val party: Party? = null,
    val error: String? = null,
    /** Planned movie nights, soonest first. */
    val nights: List<MovieNight> = emptyList(),
    /** The group's watchlist, most votes first. */
    val watchlist: List<WatchItem> = emptyList(),
    /** Shows the group watches together, with where the group and each member are. */
    val together: List<TogetherShow> = emptyList(),
) {
    /**
     * The party that's on at relay time [now]. Not one whose host hasn't been heard of for minutes: their app was closed in
     * the middle of it (with others there, one of them is the host within a minute).
     */
    fun partyOn(now: Long): Party? = party?.takeIf { p -> members.any { it.id == p.hostId && now - it.seen < 6 * 60_000 } }
}

/** A title someone put on the group's watchlist; [votes] holds member ids. */
data class WatchItem(
    val metaType: String, val metaId: String, val name: String, val poster: String?,
    val by: String, val byName: String, val at: Long, val votes: Set<String>,
)

/** Chat / reactions / party signals: sent to whoever is connected, not stored. */
data class GroupEvent(
    val groupId: String, val type: String, val from: String, val name: String, val data: JSONObject, val at: Long,
    /** With "party": what the relay has of the watch party from now on. ([Groups.live] only ever shows the latest.) */
    val party: Party? = null,
)

/**
 * Groups and their connection to the relay. A person can be in several groups. Each group's data
 * (name, members, shared downloads, watch party) lives encrypted on the relay; the relay only sees
 * ciphertext. While the app is open, groups stay connected and shared downloads are queued.
 */
class Groups(
    private val platform: Platform,
    /** (Tests have one each, that they can hold up.) */
    private val relay: () -> String = { Core.settings.relayUrl },
    /** The Stremio account this device is signed in to (a parameter so tests can be two people or one). */
    private val accountEmail: () -> String? = { Core.account.email.value },
) : PartyLine {
    private val prefs = platform.prefs("groups")
    private val file = app.kinostash.android.data.SavedFile(File(platform.filesDir, "groups.json"))
    private val http = OkHttpClient.Builder().pingInterval(20, TimeUnit.SECONDS).readTimeout(0, TimeUnit.MILLISECONDS).build()

    /** This device's member id (the same in every group). */
    override val myId: String = prefs.getString("member_id", null) ?: b64(random(12)).also { prefs.edit().putString("member_id", it).apply() }

    /**
     * Who owns this device: a hash of the Stremio account it's signed in to (null when signed out).
     * Your phone and laptop on the same account are one person, so they don't download each other's
     * shared downloads: each device keeps its own downloads.
     */
    val myAccount: String?
        get() = accountEmail()?.trim()?.lowercase()?.takeIf { it.isNotBlank() }?.let { sha("kinostash-account:$it").take(16) }

    /** True if [d] was shared by another device signed in to the same account as this one. */
    fun fromMyOtherDevice(d: GroupDownload) = d.addedBy != myId && d.account != null && d.account == myAccount

    /** True if [m] is another device signed in to the same account as this one. */
    fun isMyOtherDevice(m: Member) = m.id != myId && m.account != null && m.account == myAccount

    override var myName: String
        get() = prefs.getString("name", null) ?: Core.account.email.value?.substringBefore('@') ?: "Me"
        set(v) { prefs.edit().putString("name", v.trim().take(40)).apply(); _groups.value.forEach { announce(it.id) } }

    private val _groups = MutableStateFlow(load())
    val groups: StateFlow<List<Group>> = _groups

    private val _live = MutableStateFlow<Map<String, GroupLive>>(emptyMap())
    override val live: StateFlow<Map<String, GroupLive>> = _live

    private val _events = MutableSharedFlow<GroupEvent>(extraBufferCapacity = 64)
    override val events: SharedFlow<GroupEvent> = _events

    private val clock = RelayClock()
    override fun relayNow() = clock.now()

    private val conns = mutableMapOf<String, Conn>()
    private var started = false
    private var chores: Job? = null

    val relayUrl: String get() = relay().trimEnd('/')

    // --- membership ----------------------------------------------------------------------------

    /** Result of creating or joining a group. */
    sealed interface Access { data class Ok(val group: Group) : Access; data class Error(val message: String) : Access }

    /** Ask the relay whether a group exists and whether our token fits: 200 yes, 401 wrong password, 404 no such group. */
    private suspend fun probe(id: String, token: String): Int = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        if (relayUrl.isBlank()) return@withContext -1
        runCatching {
            http.newCall(Request.Builder().url("$relayUrl/g/$id").header("Authorization", "Bearer $token").build()).execute().use { it.code }
        }.getOrDefault(-1)
    }

    /** Create a group with a username and password (you become its host). */
    suspend fun create(handleInput: String, password: String, displayName: String): Access {
        val handle = Group.normalizeHandle(handleInput) ?: return Access.Error("Use 3–32 letters, digits, dots, dashes or underscores for the group username.")
        if (password.length < 8) return Access.Error("Use a password of at least 8 characters.")
        val (id, key, token) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { Group.derive(handle, password) }
        when (probe(id, token)) {
            404 -> Unit
            200 -> return Access.Error("A group called “$handle” already exists (and that's its password). Use Join instead.")
            401 -> return Access.Error("The group username “$handle” is taken. Pick another.")
            else -> return Access.Error("Couldn't reach the relay. Check your connection.")
        }
        val g = Group(id, key, displayName.trim().ifBlank { handle }, handle = handle, token = token)
        changeGroups { list -> list.filterNot { it.id == id } + g }
        connect(g)
        put(g.id, "meta", JSONObject().put("name", g.name).put("host", myId).put("handle", handle))
        return Access.Ok(g)
    }

    /** Join a group with its username and password. */
    suspend fun join(handleInput: String, password: String): Access {
        val handle = Group.normalizeHandle(handleInput) ?: return Access.Error("That isn't a valid group username.")
        val (id, key, token) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { Group.derive(handle, password) }
        _groups.value.firstOrNull { it.id == id }?.let { return Access.Ok(it) }
        return when (probe(id, token)) {
            200 -> { val g = Group(id, key, handle, handle = handle, token = token); changeGroups { list -> list + g }; connect(g); Access.Ok(g) }
            401 -> Access.Error("Wrong password for “$handle”.")
            404 -> Access.Error("There's no group called “$handle”.")
            else -> Access.Error("Couldn't reach the relay. Check your connection.")
        }
    }

    /** Join with an invite code; null if the code isn't valid. */
    fun joinWithCode(code: String): Group? {
        val (id, key) = Group.parseInvite(code) ?: return null
        _groups.value.firstOrNull { it.id == id }?.let { return it }
        val g = Group(id, key, "Group")
        changeGroups { list -> list + g }
        connect(g)
        return g
    }

    fun leave(groupId: String) {
        del(groupId, "m:$myId")
        Core.appScope.launch {
            delay(500)
            conns.remove(groupId)?.close()
            changeGroups { list -> list.filterNot { it.id == groupId } }
            _live.value = _live.value - groupId
        }
    }

    fun setAutoDownload(groupId: String, on: Boolean) = changeGroups { list -> list.map { if (it.id == groupId) it.copy(autoDownload = on) else it } }
    fun setAutoJoin(groupId: String, on: Boolean) {
        changeGroups { list -> list.map { if (it.id == groupId) it.copy(autoJoin = on) else it } }
        if (on) maybeAutoJoin(groupId)
    }

    /** Join the group's running party if auto-join is on (and we aren't in it or hosting it). */
    private fun maybeAutoJoin(groupId: String) {
        val g = _groups.value.firstOrNull { it.id == groupId } ?: return
        val p = _live.value[groupId]?.partyOn(relayNow()) ?: return
        if (!g.autoJoin || p.hostId == myId || !WatchParties.isNew(p)) return
        platform.toast("Joining ${p.hostName}'s watch party: ${p.title}")
        WatchParties.join(groupId)
    }
    fun isHost(groupId: String) = _live.value[groupId]?.hostId == myId
    fun hostedGroups() = _groups.value.filter { isHost(it.id) }
    /** The groups that this title can be brought to: none if it's the page of a link of yours, which would mean nothing to the others. */
    fun groupsFor(titleId: String) = if (OwnLinks.isOwn(titleId)) emptyList() else _groups.value
    fun hostedFor(titleId: String) = groupsFor(titleId).filter { isHost(it.id) }

    fun rename(groupId: String, name: String) {
        if (!isHost(groupId)) return
        put(groupId, "meta", JSONObject().put("name", name.trim()).put("host", myId))
    }

    // --- shared downloads ----------------------------------------------------------------------

    /** Host: download [stream] here and on every member's device. */
    fun shareDownload(groupId: String, stream: StreamItem, meta: DownloadMeta) {
        // Download here too, unless this device already has (or is getting) it.
        if (OfflineDownloads.store.items.value.none { it.videoId == meta.videoId && it.status != DownloadStatus.FAILED }) OfflineDownloads.enqueue(stream, meta)
        val id = sha(meta.videoId + "|" + (stream.infoHash ?: stream.url)).take(20)
        put(groupId, "d:$id", JSONObject().put("stream", streamJson(stream)).put("meta", metaJson(meta)).put("by", myId).put("acct", myAccount).put("at", relayNow()))
    }

    fun unshareDownload(groupId: String, id: String) = del(groupId, "d:$id")

    // --- movie nights --------------------------------------------------------------------------

    /** Plan a movie night: everyone sees it in the group, gets reminders, and the title downloads to everyone beforehand. */
    fun planNight(groupId: String, stream: StreamItem?, meta: DownloadMeta, at: Long): String {
        val id = sha(meta.videoId + "|" + at).take(16)
        if (stream != null) shareDownload(groupId, stream, meta)
        put(groupId, "n:$id", JSONObject().put("meta", metaJson(meta)).put("stream", stream?.let(::streamJson)).put("at", at).put("by", myId).put("byName", myName))
        return id
    }

    fun cancelNight(groupId: String, id: String) = del(groupId, "n:$id")

    override fun platformToast(text: String) = platform.toast(text)

    // --- shows watched together ------------------------------------------------------------------

    /** Start watching a show together with the group; your own progress so far is shared with it. */
    fun startTogether(groupId: String, type: String, metaId: String, name: String, poster: String?) {
        put(groupId, "t:$metaId", JSONObject().put("type", type).put("name", name).put("poster", poster).put("by", myId).put("at", relayNow()))
        myFurthest(metaId)?.let { publishProgress(groupId, metaId, it) }
    }

    fun stopTogether(groupId: String, metaId: String) = del(groupId, "t:$metaId")

    /** Move the group's together point (after an episode watched in a party; or set by hand). */
    fun setTogetherPoint(groupId: String, metaId: String, ep: Ep?) {
        val t = synchronized(items(groupId)) { items(groupId)["t:$metaId"] } ?: return
        put(groupId, "t:$metaId", JSONObject(t.toString()).apply { if (ep == null) remove("point") else put("point", epJson(ep)) })
    }

    /** Share how far you've got in a show the group watches together. */
    fun publishProgress(groupId: String, metaId: String, ep: Ep) =
        put(groupId, "p:$metaId:$myId", epJson(ep).put("name", myName))

    /** The furthest episode of [metaId] you've finished, from your history. */
    fun myFurthest(metaId: String): Ep? =
        Core.history.entries.value.filter { it.metaId == metaId && Core.history.isWatched(it.videoId) }.mapNotNull { Ep.of(it.videoId, it.updatedAt) }.maxOrNull()

    /**
     * An episode finished: in every group watching this show together, share your progress; and when
     * it was watched in that group's party, move the group's together point.
     */
    fun onEpisodeFinished(metaId: String, videoId: String) {
        val ep = Ep.of(videoId, relayNow()) ?: return
        _live.value.forEach { (gid, l) ->
            val show = l.together.find { it.metaId == metaId } ?: return@forEach
            if (show.members[myId]?.let { ep > it } != false) publishProgress(gid, metaId, ep)
            if (WatchParties.currentGroup == gid && l.party != null && show.point?.let { ep > it } != false) setTogetherPoint(gid, metaId, ep)
        }
    }

    private fun items(groupId: String): MutableMap<String, JSONObject> = conns[groupId]?.items ?: mutableMapOf()

    // --- group watchlist -----------------------------------------------------------------------

    /** Suggest a title for the group (you vote for it too). Each vote is its own entry, so votes never overwrite each other. */
    fun addToWatchlist(groupId: String, type: String, metaId: String, name: String, poster: String?) {
        put(groupId, "w:$metaId", JSONObject().put("type", type).put("name", name).put("poster", poster).put("by", myId).put("byName", myName).put("at", relayNow()))
        vote(groupId, metaId, true)
    }

    fun removeFromWatchlist(groupId: String, metaId: String) = del(groupId, "w:$metaId")

    fun vote(groupId: String, metaId: String, on: Boolean) =
        if (on) put(groupId, "v:$metaId:$myId", JSONObject().put("at", relayNow())) else del(groupId, "v:$metaId:$myId")

    private val reminded = mutableSetOf<String>()

    /** Reminders for planned nights while the app is open: 15 minutes before, and when it's time. */
    private fun remindNights() {
        val now = System.currentTimeMillis()
        _live.value.forEach { (gid, l) ->
            l.nights.forEach { n ->
                NightTimes.dueReminders(n, now, reminded).forEach { key ->
                    reminded += key
                    val group = l.name ?: _groups.value.firstOrNull { it.id == gid }?.name ?: "Your group"
                    platform.toast(
                        if (key.endsWith(":soon")) "$group: movie night in 15 min · ${n.meta.title}"
                        else "$group: movie night is starting · ${n.meta.title}. Open the group to start the party.",
                        long = true,
                    )
                }
            }
        }
    }

    /** Queue the group's shared downloads that aren't on this device yet (each only once). */
    private fun syncDownloads(groupId: String) {
        val g = _groups.value.firstOrNull { it.id == groupId } ?: return
        if (!g.autoDownload) return
        val done = prefs.getStringSet("taken:$groupId", emptySet()).orEmpty()
        val fresh = _live.value[groupId]?.downloads.orEmpty().filter { it.id !in done }
        if (fresh.isEmpty()) return
        val local = OfflineDownloads.store.items.value
        var queued = 0
        fresh.forEach { d ->
            // Shared from this person's own other device: that device has it; this one keeps its own downloads.
            if (fromMyOtherDevice(d)) return@forEach
            val have = local.any { it.videoId == d.meta.videoId && it.status != DownloadStatus.FAILED }
            if (!have && OfflineDownloads.enqueue(d.stream, d.meta) != null) queued++
        }
        prefs.edit().putStringSet("taken:$groupId", done + fresh.map { it.id }).apply()
        if (queued > 0) platform.toast("${_live.value[groupId]?.name ?: g.name}: downloading $queued shared item${if (queued == 1) "" else "s"}")
    }

    // --- watch party ---------------------------------------------------------------------------

    /** (A play or pause that couldn't be sent for a while has lost its meaning; a new party hasn't.) */
    override fun putParty(groupId: String, p: Party) = put(groupId, "party", partyJson(p), keepMs = if (p.rev == 0) 5 * 60_000 else 10_000)
    override fun endParty(groupId: String) = del(groupId, "party")
    override fun check(groupId: String) { conns[groupId]?.check() }
    /** The internet is back: no need to wait until the next try. */
    fun reconnect() = conns.values.toList().forEach { it.now() }

    override fun send(groupId: String, type: String, data: JSONObject) {
        conns[groupId]?.say(encrypt(groupId, data.put("type", type).put("from", myId).put("name", myName)))
    }

    /** When the people in each group's party were last heard of here. */
    private val partyHeardAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
    /** Parties of this device's that it isn't in any more, and since when. */
    private val left = HashMap<String, Long>()

    /** The app was closed in the middle of a party: nobody ended that. (Were others watching, one of them is its host by now.) */
    internal fun clearLeftParties(afterMs: Long = 60_000) {
        val now = steady()
        val mine = _live.value.filter { (_, l) -> l.connected && l.party?.let { it.hostId == myId && it.id != WatchParties.current } == true }.map { (g, l) -> g to l.party!!.id }
        left.keys.retainAll { k -> mine.any { it.second == k } }
        mine.forEach { (g, id) ->
            val since = left.getOrPut(id) { now }
            if (now - since >= afterMs && now - (partyHeardAt[g] ?: Long.MIN_VALUE / 2) >= afterMs) endParty(g)
        }
    }

    // --- connection ----------------------------------------------------------------------------

    /** Connect every group (called when the app starts; safe to call again, e.g. after the relay URL changes). */
    fun start() {
        started = true
        conns.values.forEach { it.close() }; conns.clear()
        if (relayUrl.isBlank()) return
        _groups.value.forEach { connect(it) }
        chores?.cancel()
        chores = Core.appScope.launch {
            var tick = 0
            while (true) {
                delay(30_000)
                runCatching { remindNights() }
                runCatching { clearLeftParties() }
                if (++tick % 4 == 0) _groups.value.forEach { announce(it.id) }
            }
        }
    }

    private fun connect(g: Group) {
        if (!started || relayUrl.isBlank()) return
        conns[g.id]?.close()
        conns[g.id] = Conn(g).also { it.open() }
    }

    private fun announce(groupId: String) =
        put(groupId, "m:$myId", JSONObject().put("name", myName).put("seen", relayNow()).put("device", System.getProperty("os.name") ?: "?").put("acct", myAccount))

    private fun put(groupId: String, key: String, obj: JSONObject, keepMs: Long = Long.MAX_VALUE) {
        val value = encrypt(groupId, obj)
        // (A title that's only a link you opened, say: the relay wouldn't take it, and wouldn't say so.)
        if (!KEY.matches(key) || value.length > MOST) { if (key.startsWith("w:") || key.startsWith("t:")) platform.toast("This title can't be shared with a group"); return }
        conns[groupId]?.put(key, value, keepMs)
    }

    private fun del(groupId: String, key: String) { conns[groupId]?.del(key) }

    private fun steady() = System.nanoTime() / 1_000_000

    /** Something for the relay. What it stores ([key]) it also sends back: until then it isn't known to have arrived. */
    private class Letter(val key: String?, val value: String?, val text: String, val until: Long) {
        var sentOn = 0
        var sentAt = 0L
        var tries = 0
    }

    private inner class Conn(val g: Group) {
        @Volatile private var ws: WebSocket? = null
        @Volatile private var closed = false
        /** Which connection this is: what an earlier one still has to say doesn't count any more. */
        @Volatile private var turn = 0
        /** The relay has let us in; anything sent earlier waits in [outbox]. */
        private var ready = false
        private var retry: Job? = null
        private var backoff = 2_000L
        val items = mutableMapOf<String, JSONObject>()
        private val outbox = ArrayList<Letter>()
        private var pump: Job? = null
        /** The relay takes 30 messages a second and drops the rest without a word. */
        private val lately = ArrayDeque<Long>()
        private var heardAt = 0L

        fun open() {
            val mine = synchronized(outbox) { ready = false; ++turn }
            val url = relayUrl.replaceFirst("https://", "wss://").replaceFirst("http://", "ws://") + "/g/" + g.id
            ws = http.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) { webSocket.send(JSONObject().put("op", "auth").put("token", g.token).toString()) }
                override fun onMessage(webSocket: WebSocket, text: String) { if (mine == turn) handle(text) }
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null); lost(mine) }
                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = lost(mine)
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = lost(mine)
            })
        }

        /** [keepMs]: how long it's worth sending, should there be no connection. */
        fun put(key: String, value: String, keepMs: Long = Long.MAX_VALUE) =
            post(Letter(key, value, JSONObject().put("op", "put").put("key", key).put("val", value).toString(), end(keepMs)))
        fun del(key: String) = post(Letter(key, null, JSONObject().put("op", "del").put("key", key).toString(), Long.MAX_VALUE))
        fun say(value: String) = post(Letter(null, null, JSONObject().put("op", "msg").put("val", value).toString(), end(10_000)))
        private fun end(keepMs: Long) = if (keepMs == Long.MAX_VALUE) keepMs else steady() + keepMs

        private fun post(l: Letter): Unit = synchronized(outbox) {
            if (closed) return
            if (l.key != null) outbox.removeAll { it.key == l.key } // the last word on each thing counts
            outbox += l
            deliver()
            if (outbox.isEmpty() || pump != null) return
            pump = Core.appScope.launch {
                while (true) {
                    delay(if (ready) 100 else 1_000)
                    synchronized(outbox) { deliver(); if (outbox.isEmpty() || closed) { pump = null; return@launch } }
                }
            }
        }

        /** Sends what hasn't been sent on this connection, and once more what hasn't come back. */
        private fun deliver() {
            val now = steady()
            outbox.removeAll { now > it.until || it.tries > 6 }
            val w = ws?.takeIf { ready } ?: return
            while (lately.isNotEmpty() && now - lately.first() > 1_100) lately.removeFirst()
            val late = outbox.filter { it.sentOn == turn && now - it.sentAt > 4_000L * it.tries }
            // Not a word since: the connection is gone, though nothing says so yet.
            if (late.any { heardAt < it.sentAt }) return again()
            for (l in outbox.filter { it.sentOn != turn } + late) {
                if (lately.size >= PER_SECOND) return
                if (!w.send(l.text)) return
                lately.addLast(now); l.sentOn = turn; l.sentAt = now; l.tries++
                if (l.key == null) outbox.remove(l) // (what's only said doesn't come back)
            }
        }

        /** The relay has it. */
        private fun arrived(key: String, value: String?) = synchronized(outbox) { outbox.removeAll { it.key == key && it.value == value } }

        /** A new connection, right away. */
        private fun again() { if (closed) return; retry?.cancel(); ws?.cancel(); ws = null; open(); update { it.copy(connected = false) } }

        private var asked = 0L
        /** Nothing heard for a while: is anybody there? */
        fun check() = synchronized(outbox) {
            val now = steady(); val w = ws?.takeIf { ready }
            if (w != null && asked > heardAt && now - asked > 4_000) again()
            else if (w != null && asked <= heardAt && now - heardAt > 6_000) { asked = now; w.send(JSONObject().put("op", "ping").toString()) }
        }

        /** The internet is back: no need to wait for the next try. */
        fun now() = synchronized(outbox) { if (!ready && !closed) { backoff = 2_000L; again() } }

        fun close() {
            synchronized(outbox) { closed = true; turn++; ready = false; retry?.cancel() }
            ws?.close(1000, null); ws = null
            update { it.copy(connected = false) }
        }

        private fun lost(which: Int): Unit = synchronized(outbox) {
            if (which != turn || closed) return
            ready = false; turn++
            ws = null
            update { it.copy(connected = false) }
            // (In the middle of a watch party nobody waits half a minute.)
            val wait = if (WatchParties.currentGroup == g.id) backoff.coerceAtMost(3_000) else backoff
            backoff = (backoff * 2).coerceAtMost(30_000)
            retry = Core.appScope.launch { delay(wait); if (!closed) open() }
        }

        private fun handle(text: String) {
            val m = runCatching { JSONObject(text) }.getOrNull() ?: return
            val t = m.optLong("t")
            heardAt = steady()
            if (t > 0) clock.heard(t)
            when (m.optString("op")) {
                "hello" -> {
                    synchronized(items) {
                        items.clear()
                        m.optJSONObject("items")?.let { o -> o.keys().forEach { k -> decrypt(g.id, o.getString(k))?.let { items[k] = it } } }
                    }
                    rebuild(connected = true)
                    synchronized(outbox) {
                        ready = true; backoff = 2_000L
                        // Meanwhile someone else has played, paused or jumped: that's newer than what couldn't be sent.
                        val theirs = synchronized(items) { items["party"] }
                        outbox.removeAll { it.key == "party" && it.value != null && theirs != null && olderParty(decrypt(g.id, it.value), theirs) }
                        deliver()
                    }
                    announce(g.id)
                }
                "denied" -> { closed = true; update { it.copy(connected = false, error = "Wrong password: the group's password was changed or this device has an old one. Leave and join again.") } }
                "put" -> { arrived(m.optString("key"), m.optString("val")); decrypt(g.id, m.optString("val"))?.let { v ->
                    synchronized(items) { items[m.getString("key")] = v }
                    if (m.optString("key") == "party") partyFrom(v)?.let { _events.tryEmit(GroupEvent(g.id, "party", "", "", v, t, it)) }
                }; rebuild() }
                "del" -> { arrived(m.optString("key"), null); synchronized(items) { items.remove(m.optString("key")) }; rebuild() }
                "msg" -> decrypt(g.id, m.optString("val"))?.let { e ->
                    if (e.optString("type") in PARTY_WORDS) partyHeardAt[g.id] = steady()
                    _events.tryEmit(GroupEvent(g.id, e.optString("type"), e.optString("from"), e.optString("name"), e, t))
                }
            }
        }

        private fun rebuild(connected: Boolean? = null) {
            val snap = synchronized(items) { items.toMap() }
            val meta = snap["meta"]
            val members = snap.filterKeys { it.startsWith("m:") }.map { (k, v) -> Member(k.removePrefix("m:"), v.optString("name"), v.optLong("seen"), v.optString("device"), v.optString("acct").ifBlank { null }) }
            val downloads = snap.filterKeys { it.startsWith("d:") }.mapNotNull { (k, v) ->
                runCatching {
                    GroupDownload(k.removePrefix("d:"), streamFrom(v.getJSONObject("stream")), metaFrom(v.getJSONObject("meta")), v.optString("by"), v.optLong("at"), v.optString("acct").ifBlank { null })
                }.getOrNull()
            }.sortedBy { it.addedAt }
            val now = System.currentTimeMillis()
            val nights = snap.filterKeys { it.startsWith("n:") }.mapNotNull { (k, v) ->
                runCatching {
                    MovieNight(k.removePrefix("n:"), metaFrom(v.getJSONObject("meta")), v.optJSONObject("stream")?.let(::streamFrom), v.getLong("at"), v.optString("by"), v.optString("byName"))
                }.getOrNull()
            }.filter { it.current(now) }.sortedBy { it.at }
            val votes = snap.keys.filter { it.startsWith("v:") }.map { it.removePrefix("v:") }
                .groupBy({ it.substringBeforeLast(':') }, { it.substringAfterLast(':') })
            val watchlist = snap.filterKeys { it.startsWith("w:") }.map { (k, v) ->
                val id = k.removePrefix("w:")
                WatchItem(v.optString("type"), id, v.optString("name"), v.optString("poster").takeIf { it.isNotBlank() && it != "null" },
                    v.optString("by"), v.optString("byName"), v.optLong("at"), votes[id].orEmpty().toSet())
            }.sortedWith(compareByDescending<WatchItem> { it.votes.size }.thenBy { it.at })
            val progress = snap.filterKeys { it.startsWith("p:") }.mapNotNull { (k, v) ->
                val rest = k.removePrefix("p:")
                epFrom(v)?.let { Triple(rest.substringBeforeLast(':'), rest.substringAfterLast(':'), it) }
            }.groupBy { it.first }
            val together = snap.filterKeys { it.startsWith("t:") }.map { (k, v) ->
                val id = k.removePrefix("t:")
                TogetherShow(v.optString("type"), id, v.optString("name"), v.optString("poster").takeIf { it.isNotBlank() && it != "null" }, v.optString("by"),
                    v.optJSONObject("point")?.let(::epFrom), progress[id].orEmpty().associate { it.second to it.third })
            }.sortedBy { it.name }
            update {
                it.copy(
                    connected = connected ?: it.connected, name = meta?.optString("name"), hostId = meta?.optString("host"),
                    members = members.sortedByDescending { m -> m.seen }, downloads = downloads, party = snap["party"]?.let(::partyFrom), nights = nights, watchlist = watchlist, together = together,
                )
            }
            meta?.optString("name")?.takeIf { it.isNotBlank() && it != g.name }?.let { n -> changeGroups { list -> list.map { x -> if (x.id == g.id) x.copy(name = n) else x } } }
            Core.appScope.launch { syncDownloads(g.id) }
            maybeAutoJoin(g.id)
        }

        private fun update(f: (GroupLive) -> GroupLive) = synchronized(_live) { _live.value = _live.value + (g.id to f(_live.value[g.id] ?: GroupLive())) }
    }

    // --- crypto (AES-256-GCM with the group key) -------------------------------------------------

    private fun keyOf(groupId: String) = _groups.value.firstOrNull { it.id == groupId }?.key?.let { SecretKeySpec(Base64.getUrlDecoder().decode(it), "AES") }

    private fun encrypt(groupId: String, obj: JSONObject): String {
        val iv = random(12)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, keyOf(groupId), GCMParameterSpec(128, iv)) }
        return b64(iv + c.doFinal(obj.toString().toByteArray()))
    }

    /** Null for anything that isn't from someone with the group key (wrong key, tampered, garbage). */
    private fun decrypt(groupId: String, s: String): JSONObject? = runCatching {
        val raw = Base64.getUrlDecoder().decode(s)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, keyOf(groupId), GCMParameterSpec(128, raw, 0, 12)) }
        JSONObject(String(c.doFinal(raw, 12, raw.size - 12)))
    }.getOrNull()

    // --- storage ---------------------------------------------------------------------------------

    private fun load(): List<Group> = file.load { text ->
        app.kinostash.android.data.SavedFile.list(text) { a, i ->
            a.getJSONObject(i).let {
                val key = it.getString("key")
                Group(it.getString("id"), key, it.optString("name"), it.optBoolean("auto", true), it.optLong("joined"),
                    it.optString("handle").takeIf { h -> h.isNotBlank() }, it.optString("token").ifBlank { Group.legacyToken(key) },
                    it.optBoolean("autojoin", false))
            }
        }
    }.orEmpty()

    /** Change the group list from what it is now (under the lock), so changes made at the same time don't undo each other. */
    @Synchronized private fun changeGroups(f: (List<Group>) -> List<Group>) = save(f(_groups.value))

    @Synchronized private fun save(list: List<Group>) {
        _groups.value = list
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("id", it.id).put("key", it.key).put("name", it.name).put("auto", it.autoDownload).put("joined", it.joinedAt).put("handle", it.handle).put("token", it.token).put("autojoin", it.autoJoin)) }
        file.save(a.toString())
    }
}

// --- JSON helpers ----------------------------------------------------------------------------------

internal fun b64(b: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(b)
private fun random(n: Int) = ByteArray(n).also { SecureRandom().nextBytes(it) }
private fun sha(s: String) = b64(MessageDigest.getInstance("SHA-256").digest(s.toByteArray()))

fun streamJson(s: StreamItem): JSONObject = JSONObject().put("addon", s.addonName).put("name", s.name).put("desc", s.description)
    .put("hash", s.infoHash).put("idx", s.fileIdx).put("url", s.url).put("tr", JSONArray(s.trackers)).put("file", s.filename)
    .apply { if (s.groups.isNotEmpty()) put("grp", JSONArray(s.groups)); if (s.videoSize != null) put("size", s.videoSize) }
    .apply { if (s.headers.isNotEmpty()) put("hdr", JSONObject(s.headers)); if (s.subtitles.isNotEmpty()) put("subs", subsJson(s.subtitles)) }

/** Subtitles with their addresses, written down. */
fun subsJson(l: List<SubtitleItem>) = JSONArray(l.map { JSONObject().put("id", it.id).put("url", it.url).put("lang", it.lang) })
fun subsFrom(a: JSONArray?): List<SubtitleItem> = (0 until (a?.length() ?: 0)).mapNotNull { a!!.optJSONObject(it) }.map { SubtitleItem(it.optString("id"), it.optString("url"), it.optString("lang")) }
fun headersFrom(o: JSONObject?): Map<String, String> = o?.keys()?.asSequence().orEmpty().associateWith { o!!.optString(it) }

fun streamFrom(o: JSONObject) = StreamItem(
    o.optString("addon"), o.optString("name"), o.optString("desc"), o.optString("hash").ifBlank { null }?.takeIf { it != "null" },
    if (o.has("idx") && !o.isNull("idx")) o.optInt("idx") else null, o.optString("url").ifBlank { null }?.takeIf { it != "null" },
    o.optJSONArray("tr")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty(), o.optString("file").ifBlank { null }?.takeIf { it != "null" },
    o.optJSONArray("grp")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty(), o.optLong("size").takeIf { it > 0 },
    headersFrom(o.optJSONObject("hdr")), subsFrom(o.optJSONArray("subs")),
)

private fun metaJson(m: DownloadMeta) = JSONObject().put("title", m.title).put("poster", m.poster).put("type", m.metaType).put("metaId", m.metaId)
    .put("videoId", m.videoId).put("show", m.showName).put("s", m.season).put("e", m.episode).put("et", m.episodeTitle)

private fun metaFrom(o: JSONObject) = DownloadMeta(
    o.getString("title"), o.optString("poster").takeIf { it.isNotBlank() && it != "null" }, o.getString("type"), o.getString("metaId"), o.getString("videoId"),
    o.optString("show"), if (o.isNull("s")) null else o.optInt("s"), if (o.isNull("e")) null else o.optInt("e"), o.optString("et").takeIf { it.isNotBlank() && it != "null" },
)

private fun partyJson(p: Party) = JSONObject().put("id", p.id).put("host", p.hostId).put("hostName", p.hostName).put("title", p.title)
    .put("type", p.metaType).put("metaId", p.metaId).put("videoId", p.videoId).put("metaName", p.metaName).put("poster", p.poster).put("label", p.label)
    .put("stream", p.stream?.let(::streamJson)).put("playing", p.playing).put("pos", p.positionMs).put("at", p.at).put("rate", p.rate.toDouble())
    .put("everyone", p.everyone).put("hold", p.holdFor).put("lobby", p.lobby).put("rev", p.rev).put("auto", p.auto).put("act", p.act).put("after", p.after)

/** Whether someone has changed the party since [mine] was written. */
private fun olderParty(mine: JSONObject?, theirs: JSONObject) = mine != null && mine.optString("id") == theirs.optString("id") && mine.optInt("rev") <= theirs.optInt("rev")

/** What the people in a party say to each other. */
private val PARTY_WORDS = setOf("here", "join", "ready", "buffer")
/** Fewer than the relay takes ([Groups.Conn]). */
private const val PER_SECOND = 20
/** What the relay takes for a key, and how much under it (relay/src/room.js). */
private val KEY = Regex("^[A-Za-z0-9:_.-]{1,120}$")
private const val MOST = 64 * 1024

private fun partyFrom(o: JSONObject) = runCatching {
    Party(
        o.getString("id"), o.getString("host"), o.optString("hostName"), o.optString("title"), o.optString("type"), o.optString("metaId"),
        o.optString("videoId"), o.optString("metaName"), o.optString("poster").takeIf { it.isNotBlank() && it != "null" },
        o.optString("label").takeIf { it.isNotBlank() && it != "null" }, o.optJSONObject("stream")?.let(::streamFrom),
        o.optBoolean("playing"), o.optLong("pos"), o.optLong("at"), o.optDouble("rate", 1.0).toFloat(), o.optBoolean("everyone"),
        o.optString("hold").takeIf { it.isNotBlank() && it != "null" },
        o.optBoolean("lobby"), o.optInt("rev"), o.optBoolean("auto"), o.optString("act").takeIf { it.isNotBlank() && it != "null" }, o.optString("after").takeIf { it.isNotBlank() && it != "null" },
    )
}.getOrNull()

private fun epJson(e: Ep) = JSONObject().put("vid", e.videoId).put("s", e.season).put("e", e.episode).put("at", e.at)
private fun epFrom(o: JSONObject) = runCatching { Ep(o.getString("vid"), o.getInt("s"), o.getInt("e"), o.optLong("at")) }.getOrNull()
