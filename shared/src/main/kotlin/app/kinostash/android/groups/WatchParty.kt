package app.kinostash.android.groups

import app.kinostash.android.Core
import app.kinostash.android.downloads.DownloadStatus
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.player.PlayRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import kotlin.math.abs

/** What a player must offer to take part in a watch party. Called on the player's own thread. */
interface PartyPlayer {
    fun positionMs(): Long
    /** Wants to play (true while buffering too); false only when paused. */
    fun isPlaying(): Boolean
    fun isBuffering(): Boolean
    /** The video is loaded and could play now (not still finding or opening the stream). */
    fun isLoaded(): Boolean = true
    /** You're in another app: the film stands still, and catches up with the party when you're back. */
    fun isAway(): Boolean = false
    fun play()
    fun pause()
    fun seekTo(ms: Long)
    fun setRate(rate: Float)
}

/** Which party a player belongs to (part of [PlayRequest]). */
data class PartyRef(val groupId: String, val partyId: String, val host: Boolean)

data class ChatLine(val from: String, val name: String, val text: String, val at: Long, val mine: Boolean)
data class Reaction(val emoji: String, val name: String, val at: Long)

object WatchParties {
    /** The party this device is in right now (null when not in one). */
    @Volatile var current: String? = null
    /** The group of the party this device is in. */
    @Volatile var currentGroup: String? = null

    /** Start a party in [groupId] for what's playing (you become the host). */
    fun start(groupId: String, req: PlayRequest, positionMs: Long, playing: Boolean, everyone: Boolean = true, lobby: Boolean = false): PartyRef {
        val g = Core.groups
        val id = java.util.UUID.randomUUID().toString().take(8)
        g.putParty(
            groupId,
            Party(
                id, g.myId, g.myName, req.title, req.metaType, req.metaId, req.videoId, req.metaName, req.poster, req.label,
                req.stream, playing && !lobby, positionMs, g.relayNow(), 1f, everyone, lobby = lobby,
            ),
        )
        return PartyRef(groupId, id, host = true)
    }

    /** Start a planned movie night: a party with a ready check, playing your own copy when you have it. */
    fun startNight(groupId: String, n: MovieNight) {
        val local = OfflineDownloads.store.items.value.firstOrNull { it.videoId == n.meta.videoId && it.status == DownloadStatus.COMPLETED && it.filePath?.let { f -> java.io.File(f).exists() } == true }
        if (local == null && n.stream == null) { Core.platform.toast("Not downloaded here yet, and no stream to play"); return }
        val req = PlayRequest(
            stream = if (local == null) n.stream else null, title = n.meta.title, metaType = n.meta.metaType, metaId = n.meta.metaId, videoId = n.meta.videoId,
            metaName = n.meta.showName, poster = n.meta.poster,
            label = listOfNotNull(n.meta.season?.let { s -> n.meta.episode?.let { "S${s}E$it" } }, n.meta.episodeTitle).joinToString(" · ").ifBlank { null }, filePath = local?.filePath, downloadId = local?.id,
        )
        val ref = start(groupId, req, 0, playing = true, lobby = true)
        Core.player.play(req.copy(party = ref))
    }

    /**
     * Join a group's party: plays your own downloaded copy when you have it (so nothing is streamed),
     * otherwise the host's stream.
     */
    fun join(groupId: String) {
        val p = Core.groups.live.value[groupId]?.party ?: return
        if (current == p.id) return // already watching it
        val local = OfflineDownloads.store.items.value.firstOrNull { it.videoId == p.videoId && it.status == DownloadStatus.COMPLETED && it.filePath?.let { f -> java.io.File(f).exists() } == true }
        PlayRequest(p.stream, p.title, p.metaType, p.metaId, p.videoId, p.metaName, p.poster, p.label).let(Core.links::learn)
        Core.player.play(
            PlayRequest(
                stream = if (local == null) p.stream else null, title = p.title, metaType = p.metaType, metaId = p.metaId, videoId = p.videoId,
                metaName = p.metaName, poster = p.poster, label = p.label, filePath = local?.filePath, downloadId = local?.id,
                party = PartyRef(groupId, p.id, host = p.hostId == Core.groups.myId),
            ),
        )
    }
}

/** When the host starts a party after the ready check. */
object Lobby {
    /** Start anyway after this long, even if someone isn't ready. */
    const val MAX_WAIT = 45_000L
    /** With nobody else joined yet, wait this long for them. */
    const val ALONE_WAIT = 15_000L
    /** The countdown everyone sees before playback starts together. */
    const val COUNTDOWN = 3_000L

    fun shouldStart(elapsedMs: Long, others: Int, othersReady: Int, meReady: Boolean): Boolean = when {
        elapsedMs >= MAX_WAIT -> true
        !meReady -> false
        others == 0 -> elapsedMs >= ALONE_WAIT
        else -> othersReady >= others
    }
}

/**
 * Keeps one player in sync with its group's party. The host's play/pause/seek go to everyone; others
 * follow: a big difference is fixed by seeking, a small one by playing 5% faster or slower until
 * caught up. If someone buffers, the host's player pauses everyone until they're ready.
 */
class PartySession(
    val ref: PartyRef, private val player: PartyPlayer, private val scope: CoroutineScope,
    private val groups: Groups = Core.groups,
    /** The longest everyone waits for one person's trouble. */
    private val holdMs: Long = 30_000,
    /** How often the host says where the party is, for people who join later. */
    private val refreshMs: Long = 20_000,
) {
    private val me = groups.myId

    val chat = MutableStateFlow<List<ChatLine>>(emptyList())
    val reactions = MutableStateFlow<List<Reaction>>(emptyList())
    private val _status = MutableStateFlow<String?>(null)
    /** "Waiting for Sam…" etc. */
    val status: StateFlow<String?> = _status
    val watching = MutableStateFlow(1)
    /** In the ready check: "2 of 3 ready" and who's still loading; null otherwise. */
    val lobby = MutableStateFlow<LobbyState?>(null)
    /** Seconds left before playback starts together; null when not counting down. */
    val countdown = MutableStateFlow<Int?>(null)

    data class LobbyState(val ready: Int, val total: Int, val waitingFor: List<String>)

    private val ready = mutableMapOf<String, Pair<String, Boolean>>() // member -> (name, ready)
    private var readySent: Boolean? = null
    private var lobbySince = 0L
    /** New chat messages / reactions since the chat panel was last open. */
    val unread = MutableStateFlow(0)
    fun markRead() { unread.value = 0 }

    private var job: Job? = null
    private var lastApplied = 0L
    private var lastSent: Party? = null
    private var nudging = false
    private val buffering = mutableMapOf<String, Pair<String, Long>>() // member -> (name, since)
    private var iBuffer = false
    private var iBufferSince = 0L
    private val present = mutableMapOf<String, Long>()
    // Our player's state at the previous tick, to recognise the user's own play/pause/seek.
    private var prevPlaying: Boolean? = null
    private var prevPos = 0L
    private var prevAt = 0L

    // What we last published, used until the relay echoes it back (so we don't undo our own change).
    @Volatile private var sentAt = 0L
    private fun party(): Party? {
        val live = groups.live.value[ref.groupId]?.party?.takeIf { it.id == ref.partyId }
        val sent = lastSent
        if (sent != null && System.currentTimeMillis() - sentAt < 3_000) {
            if (live == sent) sentAt = 0L else if (live == null || live.id == sent.id) return sent
        }
        return live
    }
    private fun controller(p: Party) = p.hostId == me || p.everyone
    val isHost get() = party()?.hostId == me

    fun start() {
        WatchParties.current = ref.partyId
        WatchParties.currentGroup = ref.groupId
        groups.send(ref.groupId, "join")
        job = scope.launch {
            launch {
                groups.events.collect { e ->
                    if (e.groupId != ref.groupId || e.from == me) return@collect
                    present[e.from] = System.currentTimeMillis()
                    when (e.type) {
                        "chat" -> { chat.value = (chat.value + ChatLine(e.from, e.name, e.data.optString("text"), System.currentTimeMillis(), false)).takeLast(100); unread.value++ }
                        "react" -> { reactions.value = (reactions.value + Reaction(e.data.optString("emoji"), e.name, System.currentTimeMillis())).takeLast(20); unread.value++ }
                        "ready" -> { ready[e.from] = e.name to e.data.optBoolean("on") }
                        "join" -> { readySent = null; chat.value = (chat.value + ChatLine("", "", "${e.name} joined", System.currentTimeMillis(), false)).takeLast(100); groups.send(ref.groupId, "here") }
                        "leave" -> { present.remove(e.from); buffering.remove(e.from); ready.remove(e.from); chat.value = (chat.value + ChatLine("", "", "${e.name} left", System.currentTimeMillis(), false)).takeLast(100) }
                        "buffer" -> if (e.data.optBoolean("on")) buffering[e.from] = e.name to System.currentTimeMillis() else buffering.remove(e.from)
                    }
                }
            }
            launch { while (isActive) { delay(15_000); groups.send(ref.groupId, "here") } }
            while (isActive) {
                runCatching { tick() }
                delay(400)
            }
        }
    }

    private fun tick() {
        val now = System.currentTimeMillis()
        present.entries.removeAll { now - it.value > 40_000 }
        watching.value = present.size + 1
        val p = party() ?: run { _status.value = "The watch party ended"; return }
        val relayNow = groups.relayNow()
        // The host left and passed the party on.
        if (lastHost != null && lastHost != p.hostId) {
            chat.value = (chat.value + ChatLine("", "", if (p.hostId == me) "You're the host now" else "${p.hostName} is the host now", now, false)).takeLast(100)
            if (p.hostId == me) groups.platformToast("You're now hosting the watch party")
        }
        lastHost = p.hostId

        val away = player.isAway()
        // Tell others when we're stuck buffering, so the host can wait for us.
        val buf = player.isBuffering()
        if (buf != iBuffer) { iBuffer = buf; iBufferSince = now; groups.send(ref.groupId, "buffer", JSONObject().put("on", buf)) }

        // Ready check: load, then wait paused at the start point until everyone's ready.
        if (p.lobby) {
            countdown.value = null
            if (lobbySince == 0L) lobbySince = now
            // Ready = here, loaded and not buffering; a stream still being found isn't ready.
            val meReady = !away && !buf && player.isLoaded()
            if (readySent != meReady) { readySent = meReady; groups.send(ref.groupId, "ready", JSONObject().put("on", meReady)) }
            val others = present.keys.filter { it != me }
            val othersReady = others.count { ready[it]?.second == true }
            val here = LobbyState(
                othersReady + (if (meReady) 1 else 0), others.size + 1,
                others.filter { ready[it]?.second != true }.mapNotNull { ready[it]?.first ?: groups.live.value[ref.groupId]?.members?.find { m -> m.id == it }?.name },
            )
            lobby.value = here
            _status.value = "Getting ready · ${here.ready} of ${here.total}"
            // Players start on their own once loaded: hold them at the party's start point.
            if (!buf) {
                if (player.isPlaying()) player.pause()
                if (abs(player.positionMs() - p.positionMs) > 1_500) player.seekTo(p.positionMs)
            }
            if (p.hostId == me && Lobby.shouldStart(now - lobbySince, others.size, othersReady, meReady)) {
                publish(p.copy(lobby = false, playing = true, positionMs = p.positionMs, at = relayNow + Lobby.COUNTDOWN))
            }
            prevPlaying = player.isPlaying(); prevPos = player.positionMs(); prevAt = now
            return
        }
        lobby.value = null
        // Countdown: everyone starts at the same moment.
        if (p.playing && relayNow < p.at) {
            countdown.value = ((p.at - relayNow + 999) / 1000).toInt()
            _status.value = "Starting in ${countdown.value}…"
            if (!buf) {
                if (player.isPlaying()) player.pause()
                if (abs(player.positionMs() - p.positionMs) > 1_500) player.seekTo(p.positionMs)
            }
            prevPlaying = player.isPlaying(); prevPos = player.positionMs(); prevAt = now
            return
        }
        countdown.value = null

        // Host: hold everyone while a member buffers (at most [holdMs] each), then resume. The same for the
        // host's own trouble (or a phone call), unless it's over in a moment, as after a jump.
        if (p.hostId == me) {
            buffering.entries.removeAll { now - it.value.second > holdMs }
            val myself = groups.myName.takeIf { buf && present.isNotEmpty() && now - iBufferSince in 1_500..holdMs }
            val waitingFor = buffering.values.firstOrNull()?.first ?: myself
            val place = if (away) p.expectedAt(relayNow) else player.positionMs()
            if (waitingFor != null && p.playing && p.holdFor == null) {
                publish(p.copy(playing = false, positionMs = place, at = relayNow, holdFor = waitingFor)); if (!away) player.pause()
                lastApplied = now; prevPlaying = player.isPlaying(); prevPos = player.positionMs(); prevAt = now
                return
            } else if (waitingFor == null && p.holdFor != null) {
                publish(p.copy(playing = true, positionMs = place, at = relayNow, holdFor = null)); if (!away) player.play()
                lastApplied = now; prevPlaying = player.isPlaying(); prevPos = player.positionMs(); prevAt = now
                return
            }
        }
        _status.value = waitingNote(p)

        val expected = p.expectedAt(relayNow)
        val local = player.positionMs()
        val localPlaying = player.isPlaying()

        // Did the user act on this player since the last tick? (Not a change we applied ourselves.)
        val prev = prevPlaying
        val projected = if (prev == true && !buf) prevPos + (now - prevAt) else prevPos
        val userToggled = prev != null && prev != localPlaying
        val userSeeked = prev != null && !buf && abs(local - projected) > 3_000
        prevPlaying = localPlaying; prevPos = local; prevAt = now
        // (Changes we apply ourselves update prev*, so they never count as the user's.)
        if ((userToggled || userSeeked) && p.holdFor == null) {
            if (controller(p)) { publish(p.copy(playing = localPlaying, positionMs = local, at = relayNow)); return }
            // Not allowed to control: snap back to the party.
        }
        // (Leaving the player pauses it, which has just been said if that's yours to say. From then on
        // the others go on without you, and once you're back you join them where they are.)
        if (away) { prevPlaying = null; return }
        // Host keeps the stored position fresh for people who join later (not one that's standing still, or that the
        // others have long gone on from: everyone would be taken back to it. The host catches up first, below).
        if (p.hostId == me && p.playing && !buf && relayNow - p.at > refreshMs && abs(expected - local) <= 2_000) publish(p.copy(positionMs = local, at = relayNow))

        // Follow the party.
        if (p.playing != localPlaying) { if (p.playing) player.play() else player.pause(); lastApplied = now; prevPlaying = p.playing; _status.value = waitingNote(p) }
        if (buf) return
        val diff = expected - local
        when {
            abs(diff) > 2_000 -> { player.seekTo(expected); player.setRate(p.rate); nudging = false; lastApplied = now; prevPos = expected }
            p.playing && abs(diff) > 350 -> { player.setRate(p.rate * if (diff > 0) 1.05f else 0.95f); nudging = true }
            nudging && abs(diff) < 120 -> { player.setRate(p.rate); nudging = false }
        }
    }

    /** "Waiting for Sam…" (nothing when it's this player: it says for itself what it's waiting for). */
    private fun waitingNote(p: Party) = p.holdFor?.takeIf { !(p.hostId == me && iBuffer && it == groups.myName) }?.let { "Waiting for $it…" }

    private fun publish(p: Party) {
        if (p == lastSent) return
        lastSent = p
        sentAt = System.currentTimeMillis()
        groups.putParty(ref.groupId, p)
    }

    fun sendChat(text: String) {
        if (text.isBlank()) return
        groups.send(ref.groupId, "chat", JSONObject().put("text", text.take(500)))
        chat.value = (chat.value + ChatLine(me, groups.myName, text, System.currentTimeMillis(), true)).takeLast(100)
    }

    fun react(emoji: String) {
        groups.send(ref.groupId, "react", JSONObject().put("emoji", emoji))
        reactions.value = (reactions.value + Reaction(emoji, groups.myName, System.currentTimeMillis())).takeLast(20)
    }

    fun setEveryoneCanControl(on: Boolean) { party()?.takeIf { it.hostId == me }?.let { publish(it.copy(everyone = on)) } }
    fun everyoneCanControl() = party()?.everyone == true

    /**
     * Leaving. When the host leaves and others are still watching, the party passes to one of them
     * (it carries on from where it is); the last one out ends it.
     */
    fun stop() {
        if (WatchParties.current == ref.partyId) { WatchParties.current = null; WatchParties.currentGroup = null }
        job?.cancel()
        groups.send(ref.groupId, "leave")
        val p = party() ?: return
        if (p.hostId != me) return
        val now = System.currentTimeMillis()
        val next = present.entries.filter { it.key != me && now - it.value < 40_000 }.maxByOrNull { it.value }?.key
        if (next == null) { groups.endParty(ref.groupId); return }
        val name = groups.live.value[ref.groupId]?.members?.find { it.id == next }?.name ?: ready[next]?.first ?: "Someone"
        val relayNow = groups.relayNow()
        val pos = runCatching { player.positionMs().takeIf { !player.isAway() } }.getOrNull() ?: p.expectedAt(relayNow)
        groups.putParty(ref.groupId, p.copy(hostId = next, hostName = name, positionMs = pos, at = relayNow, holdFor = null))
    }

    private var lastHost: String? = null
}
