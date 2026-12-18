package app.kinostash.android.data

import app.kinostash.android.Core
import app.kinostash.android.groups.streamFrom
import app.kinostash.android.groups.streamJson
import app.kinostash.android.player.PlayRequest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * One end-to-end-encrypted room on the Kinostash relay (the one groups use): [id] picks the room,
 * [token] gets in (the first token a room sees claims it), and everything is sealed with [key]
 * (AES-256-GCM), which never leaves your devices. The relay only passes ciphertext along.
 */
class RelayRoom(
    private val id: String,
    private val key: ByteArray,
    private val token: String,
    private val onItem: (key: String, value: JSONObject?) -> Unit = { _, _ -> },
    private val onMessage: (JSONObject) -> Unit = {},
    private val onConnected: (Boolean) -> Unit = {},
) {
    @Volatile private var ws: WebSocket? = null
    @Volatile private var ready = false
    @Volatile private var closed = false
    private var retry: Job? = null
    private var backoff = 2_000L
    private val pending = ArrayDeque<String>()

    fun open() {
        closed = false
        val url = Core.settings.relayUrl.trimEnd('/').replaceFirst("https://", "wss://").replaceFirst("http://", "ws://") + "/g/" + id
        ws = AddonClient.http.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                backoff = 2_000L
                synchronized(pending) {
                    webSocket.send(JSONObject().put("op", "auth").put("token", token).toString())
                    ready = true
                    while (pending.isNotEmpty()) webSocket.send(pending.removeFirst())
                }
            }
            override fun onMessage(webSocket: WebSocket, text: String) = handle(text)
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = lost()
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = lost()
        })
    }

    fun close() { closed = true; retry?.cancel(); ws?.close(1000, null); ws = null; ready = false }

    fun put(k: String, v: JSONObject) = send(JSONObject().put("op", "put").put("key", k).put("val", seal(v)))
    fun del(k: String) = send(JSONObject().put("op", "del").put("key", k))
    fun message(v: JSONObject) = send(JSONObject().put("op", "msg").put("val", seal(v)))

    private fun send(o: JSONObject) {
        val s = o.toString()
        synchronized(pending) { if (!ready || ws?.send(s) != true) { if (pending.size < 50) pending.addLast(s) } }
    }

    private fun lost() {
        ready = false
        ws = null
        onConnected(false)
        if (closed) return
        retry = Core.appScope.launch { delay(backoff); backoff = (backoff * 2).coerceAtMost(30_000); if (!closed) open() }
    }

    private fun handle(text: String) {
        val m = runCatching { JSONObject(text) }.getOrNull() ?: return
        when (m.optString("op")) {
            "hello" -> {
                onConnected(true)
                m.optJSONObject("items")?.let { o -> o.keys().forEach { k -> open(o.getString(k))?.let { onItem(k, it) } } }
            }
            "denied" -> { closed = true; onConnected(false) }
            "put" -> open(m.optString("val"))?.let { onItem(m.optString("key"), it) }
            "del" -> onItem(m.optString("key"), null)
            "msg" -> open(m.optString("val"))?.let(onMessage)
        }
    }

    private fun seal(o: JSONObject): String {
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv)) }
        return b64(iv + c.doFinal(o.toString().toByteArray()))
    }

    /** Null for anything not sealed with our key. */
    private fun open(s: String): JSONObject? = runCatching {
        val raw = Base64.getUrlDecoder().decode(s)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, raw, 0, 12)) }
        JSONObject(String(c.doFinal(raw, 12, raw.size - 12)))
    }.getOrNull()

    companion object {
        fun b64(b: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(b)
        fun random(n: Int) = ByteArray(n).also { SecureRandom().nextBytes(it) }
    }
}

/** A phone or computer and a TV that were paired: they share a private room for "Play on TV" and the remote. */
data class DeviceLink(val id: String, val key: String, val token: String, val name: String) {
    fun json(): JSONObject = JSONObject().put("id", id).put("key", key).put("token", token).put("name", name)

    companion object {
        fun from(o: JSONObject) = DeviceLink(o.getString("id"), o.getString("key"), o.getString("token"), o.optString("name").ifBlank { "TV" })
        fun create(name: String) = DeviceLink(RelayRoom.b64(RelayRoom.random(18)), RelayRoom.b64(RelayRoom.random(32)), RelayRoom.b64(RelayRoom.random(32)), name)
    }
}

/** What the TV is playing, as the remote shows it. */
data class TvNowPlaying(
    val title: String, val label: String?, val poster: String?, val positionMs: Long, val durationMs: Long,
    val playing: Boolean, val hasNext: Boolean, val at: Long,
)

/**
 * Your phone (or computer) and your TV, working together:
 *
 * - **Sign in a TV with your phone.** The TV shows a short code; you type it on the phone. The phone
 *   hands over its Stremio sign-in (or, without one, its addons) and its debrid service, and the two
 *   are linked from then on. The code only opens a short-lived encrypted room on the relay: the
 *   sign-in is sealed with a key derived from the code, which the relay never sees.
 * - **Play on TV.** From the phone, send what you're about to watch (or what's playing) to the TV,
 *   which starts it from the same moment. Kinostash has to be open on the TV.
 * - **Remote.** While the TV plays, the phone shows what's on and works as its remote.
 *
 * Both work across networks (the TV and phone don't need to share Wi-Fi), through the relay.
 */
object TvLink {
    private val prefs get() = Core.device.prefs("tv_links")

    /** The devices this one is linked with: TVs on a phone or computer, phones and computers on a TV. */
    private val _links = MutableStateFlow<List<DeviceLink>>(emptyList())
    val links: StateFlow<List<DeviceLink>> get() { ensureLoaded(); return _links }

    private var loaded = false
    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        _links.value = runCatching {
            val a = JSONArray(prefs.getString("links", null) ?: "[]")
            (0 until a.length()).map { DeviceLink.from(a.getJSONObject(it)) }
        }.getOrDefault(emptyList())
    }

    private fun saveLinks(list: List<DeviceLink>) {
        _links.value = list
        prefs.edit().putString("links", JSONArray(list.map { it.json() }).toString()).apply()
    }

    fun forget(link: DeviceLink) {
        rooms.remove(link.id)?.close()
        saveLinks(links.value.filterNot { it.id == link.id })
    }

    /** This device's name as others see it ("Google Chromecast", "Windows 11"). */
    fun deviceName(): String = runCatching { Core.device.deviceInfo }.getOrDefault("").substringAfter(" · ").trim().ifBlank { "Kinostash" }.take(40)

    // --- The code -------------------------------------------------------------------------------

    /** Letters and digits that can't be mistaken for each other (no 0/O, 1/I). */
    private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"

    fun newCode(): String = buildString { val r = SecureRandom(); repeat(8) { append(ALPHABET[r.nextInt(ALPHABET.length)]) } }

    /** "K7QP4XMA" -> "K7QP-4XMA". */
    fun pretty(code: String) = code.take(4) + "-" + code.drop(4)

    /** What someone typed, as a code (case, spaces and dashes don't matter), or null when it can't be one. */
    fun clean(typed: String): String? = typed.uppercase().filter { it in ALPHABET }.takeIf { it.length == 8 }

    /** The pairing room a code opens: (room id, key, token). The code never goes to the relay. */
    fun pairingRoom(code: String): Triple<String, ByteArray, String> {
        // Everything, the room's id included, comes out of the slow derivation: the id the relay sees
        // (and might log) is as costly to trace back to the code as the key itself.
        val spec = javax.crypto.spec.PBEKeySpec(code.toCharArray(), "kinostash-pair".toByteArray(), 60_000, 640)
        val out = javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        return Triple(RelayRoom.b64(out.copyOfRange(64, 80)) + "pr", out.copyOfRange(0, 32), RelayRoom.b64(out.copyOfRange(32, 64)))
    }

    // --- On the TV: wait for a phone ------------------------------------------------------------

    sealed interface TvPairing {
        data class Waiting(val code: String) : TvPairing
        data class Applying(val from: String) : TvPairing
        data class Done(val from: String, val summary: String) : TvPairing
        data class Failed(val message: String) : TvPairing
    }

    private val _tvPairing = MutableStateFlow<TvPairing?>(null)
    val tvPairing: StateFlow<TvPairing?> = _tvPairing
    private var pairRoom: RelayRoom? = null

    /** Show a code and wait for a phone to type it (the code works for 10 minutes). */
    fun startTvPairing() {
        stopTvPairing()
        val code = newCode()
        _tvPairing.value = TvPairing.Waiting(code)
        val link = DeviceLink.create(deviceName())
        Core.appScope.launch {
            val (id, key, token) = withContext(Dispatchers.Default) { pairingRoom(code) }
            var room: RelayRoom? = null
            room = RelayRoom(id, key, token, onItem = { k, v ->
                if (k == "phone" && v != null && _tvPairing.value is TvPairing.Waiting) Core.appScope.launch { applyFromPhone(v, link, room!!) }
            })
            pairRoom = room
            room.open()
            room.put("tv", JSONObject().put("name", link.name))
            delay(10 * 60_000L)
            // Still this code, still waiting: it has run out.
            if (pairRoom === room && (_tvPairing.value as? TvPairing.Waiting)?.code == code) {
                _tvPairing.value = TvPairing.Failed("The code ran out. Get a new one.")
                stopTvPairing(keepState = true)
            }
        }
    }

    fun stopTvPairing(keepState: Boolean = false) {
        // Mid sign-in: let it finish (it tells the phone it's done, then closes its own room).
        if (_tvPairing.value is TvPairing.Applying) return
        pairRoom?.close(); pairRoom = null
        if (!keepState) _tvPairing.value = null
    }

    private suspend fun applyFromPhone(v: JSONObject, link: DeviceLink, room: RelayRoom) {
        val from = v.optString("name").ifBlank { "your phone" }
        _tvPairing.value = TvPairing.Applying(from)
        val notes = mutableListOf<String>()
        try {
            val acct = v.optJSONObject("account")
            if (acct != null) {
                Core.account.useSignIn(acct.getString("authKey"), acct.getString("email"))
                val r = runCatching { AccountSync.afterSignIn() }.getOrNull()
                notes += "Signed in as ${acct.getString("email")}" + (r?.let { " (${it.addonsImported} addons, ${it.libraryImported} titles)" } ?: "")
            } else {
                // No Stremio account on the phone: bring its addons instead.
                val urls = v.optJSONArray("addons")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
                val have = Core.addons.addons.value.map { it.transportUrl }.toSet()
                var added = 0
                for (u in urls.filter { it !in have }) if (runCatching { Core.addons.install(u) }.isSuccess) added++
                if (added > 0) notes += "$added addons added"
            }
            v.optJSONObject("debrid")?.let { d ->
                val s = DebridService.entries.firstOrNull { it.name == d.optString("service") }
                if (s != null) runCatching { Debrid.connect(s, d.getString("key")) }.onSuccess { notes += "${s.label} connected" }
            }
            saveLinks(links.value.filterNot { it.id == link.id } + link.copy(name = from))
            listen()
            room.put("done", JSONObject().put("link", link.json()).put("name", link.name))
            _tvPairing.value = TvPairing.Done(from, notes.joinToString(" · ").ifBlank { "Linked with $from" })
        } catch (e: Exception) {
            room.put("done", JSONObject().put("error", e.message ?: "failed"))
            _tvPairing.value = TvPairing.Failed("Couldn't finish: ${e.message}")
        }
        delay(3_000)
        room.del("tv"); room.del("phone"); room.del("done")
        delay(1_000)
        // Close this pairing's room only: a new code may already be showing (its own room).
        room.close()
        if (pairRoom === room) pairRoom = null
    }

    // --- On the phone: type the TV's code ---------------------------------------------------------

    /**
     * Sign in the TV showing [typedCode] with this device's Stremio account (or addons) and debrid
     * service, and link the two. Returns a line to show; throws with a plain message on failure.
     */
    suspend fun signInTv(typedCode: String): String {
        val code = clean(typedCode) ?: throw java.io.IOException("The code is 8 letters and numbers, like K7QP-4XMA")
        val (id, key, token) = withContext(Dispatchers.Default) { pairingRoom(code) }
        val tvSeen = CompletableDeferred<String>()
        val done = CompletableDeferred<JSONObject>()
        val room = RelayRoom(id, key, token, onItem = { k, v ->
            if (k == "tv" && v != null) tvSeen.complete(v.optString("name"))
            if (k == "done" && v != null) done.complete(v)
        })
        room.open()
        try {
            val tvName = withTimeoutOrNull(15_000) { tvSeen.await() }
                ?: throw java.io.IOException("No TV is showing that code. Check it, or get a new one on the TV.")
            val payload = JSONObject().put("name", deviceName())
            Core.account.shareable()?.let { (k, e) -> payload.put("account", JSONObject().put("authKey", k).put("email", e)) }
            payload.put("addons", JSONArray(Core.addons.addons.value.map { it.transportUrl }))
            val ds = Debrid.service; val dk = Debrid.key
            if (ds != null && dk != null) payload.put("debrid", JSONObject().put("service", ds.name).put("key", dk))
            room.put("phone", payload)
            val answer = withTimeoutOrNull(90_000) { done.await() } ?: throw java.io.IOException("The TV didn't finish. Try again.")
            answer.optString("error").takeIf { it.isNotBlank() }?.let { throw java.io.IOException("The TV couldn't finish: $it") }
            val link = DeviceLink.from(answer.getJSONObject("link")).copy(name = tvName.ifBlank { "TV" })
            saveLinks(links.value.filterNot { it.id == link.id } + link)
            listen()
            return "${link.name} is signed in and linked: use Play on TV"
        } finally {
            // Don't leave the sealed sign-in on the relay when the TV never took it.
            if (!done.isCompleted) { room.del("phone"); delay(500) }
            room.close()
        }
    }

    // --- Play on TV, and the remote ------------------------------------------------------------------

    private val rooms = java.util.concurrent.ConcurrentHashMap<String, RelayRoom>()
    private val _now = MutableStateFlow<Map<String, TvNowPlaying>>(emptyMap())
    /** What each linked TV is playing (by link id), as it last said. */
    val nowPlaying: StateFlow<Map<String, TvNowPlaying>> = _now
    private val acks = java.util.concurrent.ConcurrentHashMap<String, CompletableDeferred<Boolean>>()

    /** What a TV does with a request (set by the TV app). Null on phones and computers. */
    @Volatile var receiver: Receiver? = null

    interface Receiver {
        /** Start [req] (from [resumeMs], when given). False when it can't now (the TV app isn't open). */
        fun play(req: PlayRequest, resumeMs: Long?): Boolean
        /** A remote button: toggle, seek (by), seekTo (to), next, stop. */
        fun command(cmd: String, value: Long)
    }

    /** Keep a room open with every linked device (called when the app starts and after linking). */
    fun listen() {
        links.value.forEach { l ->
            if (rooms.containsKey(l.id)) return@forEach
            val room = RelayRoom(l.id, Base64.getUrlDecoder().decode(l.key), l.token, onMessage = { m -> onMessage(l, m) })
            rooms[l.id] = room
            room.open()
        }
    }

    private fun onMessage(l: DeviceLink, m: JSONObject) {
        val r = receiver
        when (m.optString("type")) {
            "play" -> if (r != null) runCatching {
                val req = requestFrom(m.getJSONObject("req"))
                val resume = m.optLong("resume", -1).takeIf { it >= 0 }
                val ref = m.optString("ref")
                Core.appScope.launch(Dispatchers.Main) {
                    // Only answer when it's starting: no answer tells the phone to open Kinostash on the TV.
                    if (r.play(req, resume)) rooms[l.id]?.message(JSONObject().put("type", "ack").put("ref", ref))
                }
            }
            "cmd" -> if (r != null) Core.appScope.launch(Dispatchers.Main) { r.command(m.optString("cmd"), m.optLong("value")) }
            "ack" -> acks.remove(m.optString("ref"))?.complete(true)
            "now" -> _now.value = _now.value + (l.id to TvNowPlaying(
                m.optString("title"), m.optString("label").ifBlank { null }, m.optString("poster").ifBlank { null },
                m.optLong("pos"), m.optLong("dur"), m.optBoolean("playing"), m.optBoolean("next"), System.currentTimeMillis(),
            ))
            "stopped" -> _now.value = _now.value - l.id
        }
    }

    /**
     * Send [req] to [tv] to play there, from [resumeMs] (or where you left off). True once the TV
     * said it's starting; false when it didn't answer (Kinostash isn't open on it).
     */
    suspend fun playOnTv(tv: DeviceLink, req: PlayRequest, resumeMs: Long? = null): Boolean {
        listen()
        val ref = RelayRoom.b64(RelayRoom.random(6))
        val ack = CompletableDeferred<Boolean>().also { acks[ref] = it }
        val resume = resumeMs ?: Core.history.positionFor(req.videoId).takeIf { it > 0 }
        rooms[tv.id]?.message(JSONObject().put("type", "play").put("ref", ref).put("req", requestJson(req)).apply { resume?.let { put("resume", it) } })
        return (withTimeoutOrNull(12_000) { ack.await() } ?: false).also { acks.remove(ref) }
    }

    /** A remote button for [tv]: toggle, seek (by [value] ms), seekTo ([value] ms), next, stop. */
    fun command(tv: DeviceLink, cmd: String, value: Long = 0) {
        rooms[tv.id]?.message(JSONObject().put("type", "cmd").put("cmd", cmd).put("value", value))
    }

    /** On the TV: tell linked devices what's playing (null: nothing any more). */
    fun reportNow(now: TvNowPlaying?) {
        val m = if (now == null) JSONObject().put("type", "stopped") else JSONObject().put("type", "now").put("title", now.title).put("label", now.label)
            .put("poster", now.poster).put("pos", now.positionMs).put("dur", now.durationMs).put("playing", now.playing).put("next", now.hasNext)
        rooms.values.forEach { it.message(m) }
    }

    private fun requestJson(r: PlayRequest): JSONObject = JSONObject().put("stream", r.stream?.let(::streamJson)).put("title", r.title).put("type", r.metaType)
        .put("metaId", r.metaId).put("videoId", r.videoId).put("metaName", r.metaName).put("poster", r.poster).put("label", r.label)

    private fun requestFrom(o: JSONObject) = PlayRequest(
        stream = o.optJSONObject("stream")?.let(::streamFrom), title = o.getString("title"), metaType = o.getString("type"),
        metaId = o.getString("metaId"), videoId = o.getString("videoId"), metaName = o.optString("metaName"),
        poster = o.optString("poster").takeIf { it.isNotBlank() && it != "null" }, label = o.optString("label").takeIf { it.isNotBlank() && it != "null" },
    )
}
