package app.kinostash.android.groups

import app.kinostash.android.Core
import app.kinostash.android.downloads.DownloadStatus
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.player.PlayRequest
import app.kinostash.android.player.ResumePoint
import app.kinostash.android.ui.MetaCache
import app.kinostash.android.ui.TitleActions
import kotlinx.coroutines.launch

/** What a player must offer to take part in a watch party. Called on the player's own thread. */
interface PartyPlayer {
    fun positionMs(): Long
    /** Wants to play (true while buffering too); false only when paused. */
    fun isPlaying(): Boolean
    fun isBuffering(): Boolean
    /** The video is loaded and could play now (not still finding or opening the stream). */
    fun isLoaded(): Boolean = true
    /** The film has come to its end here. */
    fun isOver(): Boolean = false
    /** You're in another app: the film stands still, and catches up with the party when you're back. */
    fun isAway(): Boolean = false
    /** A live channel: everyone's counts from another moment, so only play and pause are shared. */
    fun isLive(): Boolean = false
    fun play()
    fun pause()
    fun seekTo(ms: Long)
    fun setRate(rate: Float)
}

/** Which party a player belongs to (part of [PlayRequest]). [after]: the party it goes on from, the episode before. */
data class PartyRef(val groupId: String, val partyId: String, val host: Boolean, val after: String? = null)

data class ChatLine(val from: String, val name: String, val text: String, val at: Long, val mine: Boolean)
data class Reaction(val emoji: String, val name: String, val at: Long)

object WatchParties {
    /** The party this device is in right now (null when not in one). */
    @Volatile var current: String? = null
    /** The group of the party this device is in. */
    @Volatile var currentGroup: String? = null

    /** The line to the others. (Replaced in tests.) */
    @Volatile internal var line: PartyLine? = null

    /** Parties this device has been in: one you've left isn't joined again by itself. */
    val known: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** Whether this device may be asked into [p], or join it by itself: not once it has been in it, nor for the next episode when you've left. */
    fun isNew(p: Party) = p.id !in known && (p.after == null || p.after !in known)

    /** What was said in the party this device was in last: the conversation goes on with the next episode. */
    @Volatile internal var talk: Pair<String, List<ChatLine>>? = null

    private fun mine(videoId: String) = OfflineDownloads.store.items.value
        .firstOrNull { it.videoId == videoId && it.status == DownloadStatus.COMPLETED && it.filePath?.let { f -> java.io.File(f).exists() } == true }

    /** Start a party in [groupId] for what's playing (you become the host). [after]: the party of the episode before, which goes on in this one. */
    fun start(groupId: String, req: PlayRequest, positionMs: Long, playing: Boolean, everyone: Boolean = true, lobby: Boolean = false, after: String? = null): PartyRef {
        val g = Core.groups
        val id = java.util.UUID.randomUUID().toString().take(8)
        // You play your download: the others who don't have it stream it from where it came from.
        val stream = req.stream ?: req.downloadId?.let { OfflineDownloads.store.get(it)?.source }
        g.putParty(
            groupId,
            Party(
                id, g.myId, g.myName, req.title, req.metaType, req.metaId, req.videoId, req.metaName, req.poster, req.label,
                stream, playing && !lobby, positionMs, g.relayNow(), 1f, everyone, lobby = lobby, after = after,
            ),
        )
        return PartyRef(groupId, id, host = true, after = after)
    }

    /** Start a planned movie night: a party with a ready check, playing your own copy when you have it. */
    fun startNight(groupId: String, n: MovieNight) {
        val local = mine(n.meta.videoId)
        val stream = n.stream ?: local?.source
        if (local == null && stream == null) { Core.platform.toast("Not downloaded here yet, and no stream to play"); return }
        val req = PlayRequest(
            stream = stream, title = n.meta.title, metaType = n.meta.metaType, metaId = n.meta.metaId, videoId = n.meta.videoId,
            metaName = n.meta.showName, poster = n.meta.poster,
            label = listOfNotNull(n.meta.season?.let { s -> n.meta.episode?.let { "S${s}E$it" } }, n.meta.episodeTitle).joinToString(" · ").ifBlank { null }, filePath = local?.filePath, downloadId = local?.id,
        )
        val ref = start(groupId, req, 0, playing = true, lobby = true)
        ResumePoint.startNextAt(req.videoId, 0)
        Core.player.play(req.copy(stream = stream.takeIf { local == null }, party = ref))
    }

    /**
     * Join a group's party: plays your own downloaded copy when you have it (so nothing is streamed),
     * otherwise the host's stream, or the best one your addons have.
     */
    fun join(groupId: String) {
        val p = Core.groups.live.value[groupId]?.party ?: return
        if (current == p.id) return // already watching it
        known += p.id
        if (p.after != null) Core.platform.toast("${p.hostName} has started the next episode")
        val local = mine(p.videoId)
        val ref = PartyRef(groupId, p.id, host = p.hostId == Core.groups.myId, after = p.after)
        // Straight to where the others are, instead of loading the beginning first.
        ResumePoint.startNextAt(p.videoId, p.expectedAt(Core.groups.relayNow()))
        val req = PlayRequest(p.stream, p.title, p.metaType, p.metaId, p.videoId, p.metaName, p.poster, p.label)
        Core.links.learn(req)
        if (local != null || p.stream != null) {
            Core.player.play(req.copy(stream = p.stream.takeIf { local == null }, filePath = local?.filePath, downloadId = local?.id, party = ref))
            return
        }
        Core.platform.toast("Finding a copy of ${p.title}…")
        Core.appScope.launch {
            val meta = runCatching { MetaCache.load(p.metaType, p.metaId) }.getOrNull()
            val problem = if (meta == null) "Couldn't find ${p.title}" else TitleActions.playBest(meta, meta.videos.find { it.id == p.videoId }, ask = false, party = ref)
            problem?.let { Core.platform.toast(it, long = true) }
        }
    }

    // --- the next episode ------------------------------------------------------------------------

    /** The next episode that's being opened for everyone in a party. */
    private class Handover(val session: PartySession, val videoId: String) { val at = System.nanoTime() }
    @Volatile private var handover: Handover? = null

    /** This player goes on with [videoId], and everyone in the party with it. */
    fun goOnWith(session: PartySession, videoId: String) { session.handedOver = true; handover = Handover(session, videoId) }

    /** It couldn't be opened: the party stays where it is. */
    fun stay(session: PartySession) { session.handedOver = false; handover = null }

    /** What a player opens, as part of the party when it's the episode that's to go on with. */
    fun carryOn(req: PlayRequest): PlayRequest {
        val h = handover ?: return req
        if (req.party != null || req.videoId != h.videoId || System.nanoTime() - h.at > 2 * 60_000_000_000) return req
        handover = null
        ResumePoint.startNextAt(req.videoId, 0)
        return req.copy(party = start(h.session.ref.groupId, req, 0, playing = true, everyone = h.session.everyoneCanControl(), lobby = true, after = h.session.ref.partyId))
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
