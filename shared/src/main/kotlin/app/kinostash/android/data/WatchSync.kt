package app.kinostash.android.data

import app.kinostash.android.platform.Platform
import org.json.JSONObject
import java.io.IOException
import java.time.Instant
import kotlin.math.abs

/**
 * What you've watched and where you are in it, the same on all your devices: through your Stremio account, in the fields
 * Stremio's own apps use (state.watched, timesWatched, video_id, timeOffset, lastWatched).
 *
 * The account has one version of a title, and whoever changes something writes all of it. So nobody may just write what
 * it knows: another device can have been there meanwhile. What's done here is noted ([Acts]) until the account has it, and
 * goes on top of what the account says by then; about everything else the account knows better than this device does.
 * Of two places in a title the one you were at later counts.
 *
 * [StremioSync] decides when, and does the asking and sending.
 */
class WatchSync(
    platform: Platform, private val history: WatchHistory, private val account: StremioAccount,
    /** A title's episodes in any order: none for one that has none, null when its page can't be loaded. [fresh]: not from a cache. */
    private val episodes: suspend (type: String, id: String, fresh: Boolean) -> List<Video>?,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val prefs = platform.prefs("watch_sync")

    // --- What was done here --------------------------------------------------------------------------

    /** What was done with a title here that the account hasn't heard of yet. */
    private class Acts(
        /** When a video was marked as watched, or watched to the end; negative: when it was marked as not watched. */
        val marks: MutableMap<String, Long> = mutableMapOf(),
        /** When you were last somewhere in it, took it off "Continue watching", put it back there (0: not since). */
        var moved: Long = 0, var away: Long = 0, var back: Long = 0,
    ) {
        fun copy() = Acts(marks.toMutableMap(), moved, away, back)
        val nothing get() = marks.isEmpty() && moved == 0L && away == 0L && back == 0L
        fun json(): JSONObject = JSONObject().put("m", JSONObject(marks as Map<*, *>)).put("p", moved).put("a", away).put("b", back)

        /** This and what came after it. */
        fun then(later: Acts?): Acts = copy().also { a ->
            if (later == null) return@also
            a.marks += later.marks; a.moved = maxOf(moved, later.moved)
            if (later.away + later.back > 0) { a.away = later.away; a.back = later.back }
        }

        companion object {
            fun read(o: JSONObject) = Acts(
                o.optJSONObject("m")?.let { m -> m.keys().asSequence().associateWithTo(mutableMapOf()) { m.getLong(it) } } ?: mutableMapOf(),
                o.optLong("p"), o.optLong("a"), o.optLong("b"),
            )
        }
    }

    private val noted: MutableMap<String, Acts> = runCatching {
        val o = JSONObject(prefs.getString("acts", null) ?: "{}")
        o.keys().asSequence().associateWithTo(mutableMapOf()) { Acts.read(o.getJSONObject(it)) }
    }.getOrDefault(mutableMapOf())

    private fun save() {
        val o = JSONObject()
        noted.forEach { (id, a) -> o.put(id, a.json()) }
        prefs.edit().putString("acts", o.toString()).apply()
    }

    /** Titles with something to send. */
    val waiting: Set<String> get() = synchronized(noted) { noted.keys.toSet() }

    /** Something was done with [id] here. Returns whether that's to be sent. */
    fun note(id: String, what: WatchHistory.Change): Boolean {
        if (!account.isSignedIn || OwnLinks.onlyHere(id)) return false
        val now = clock()
        synchronized(noted) {
            val a = noted.getOrPut(id) { Acts() }
            what.marks.forEach { (v, on) -> a.marks[v] = if (on) now else -now }
            when (what.place) {
                WatchHistory.Place.MOVED -> a.moved = now
                WatchHistory.Place.PUT_AWAY -> { a.away = now; a.back = 0 }
                WatchHistory.Place.BACK -> { a.back = now; a.away = 0 }
                null -> Unit
            }
            save()
        }
        return true
    }

    /** The account has what was done here, as of [then]. What was done since still has to go. */
    private fun told(id: String, then: Acts?) = synchronized(noted) {
        val a = noted[id] ?: return@synchronized
        if (then != null) {
            then.marks.forEach { (v, t) -> if (a.marks[v] == t) a.marks.remove(v) }
            if (a.moved == then.moved) a.moved = 0
            if (a.away == then.away) a.away = 0
            if (a.back == then.back) a.back = 0
        }
        if (a.nothing) noted.remove(id)
        save()
    }

    /**
     * What was sent a moment ago, and with which version of the title. When another device wrote at the same moment, it
     * didn't know that yet, and its version is without it: it goes once more. (Not for ever: who writes after the second
     * or third time does know.)
     */
    private class Sent(val acts: Acts, val version: Long, val times: Int)
    private val sent = java.util.concurrent.ConcurrentHashMap<String, Sent>()

    /** This [version] isn't the one sent from here, though it has the same time. */
    fun notOurs(id: String, version: Long) { sent.computeIfPresent(id) { _, s -> if (s.version == version) Sent(s.acts, version - 1, s.times) else s } }

    /** This device and the account have talked about it. Until then nobody's marks may get lost: they add up. */
    private fun met(id: String) = prefs.getBoolean("synced:$id", false)

    /** Titles watched here that the account was never asked about (from before you signed in, say). */
    fun strangers(): Set<String> = history.entries.value.mapTo(LinkedHashSet()) { it.metaId }.filterNotTo(LinkedHashSet()) { met(it) || OwnLinks.onlyHere(it) }

    /** Titles you've been in since [then], also if you're still watching: the account hears of it now and then, in case this is where it ends (the battery, say). */
    fun movedSince(then: Long): Set<String> = history.entries.value.filter { it.updatedAt > then && (it.begun || it.finished && !it.markOnly) }.mapTo(LinkedHashSet()) { it.metaId }.filterNotTo(LinkedHashSet(), OwnLinks::onlyHere)

    /** Counted up with each account: what was begun with the one before doesn't count any more. */
    @Volatile private var era = 0

    /** Signed in or out: forget what was synced with the previous account. */
    fun reset() {
        era++
        synchronized(noted) { noted.clear() }
        sent.clear()
        prefs.edit().clear().apply()
    }

    // --- Both sides together ------------------------------------------------------------------------

    /** Where someone was in a title: [positionMs] into [videoId], and when that was. */
    private data class Spot(val videoId: String, val positionMs: Long, val durationMs: Long, val at: Long) {
        /** Not begun: Stremio's own apps point to the next episode like this. */
        val upNext get() = positionMs in 1 until 1_000
    }

    class Outcome(
        /** Something of it was new here. */
        val news: Boolean,
        /** The title as the account should have it from now on; null when that's what it has. */
        val send: JSONObject?,
        /** Not all of it could be told. */
        val again: Boolean = false,
        /** To be called when the account has it, with its version there. */
        val done: (version: Long) -> Unit,
    )

    /** Whether it's been looked into since this device knows how to: older versions left some of it as it was. */
    fun looked(id: String) = prefs.contains("marks:$id")

    /** Whether anybody has watched any of it, so that there's something to [settle]. */
    fun concerns(id: String, there: JSONObject?): Boolean {
        if (id in waiting || history.has(id)) return true
        val st = there?.optJSONObject("state") ?: return false
        if (there.optString("type") in setOf("other", "tv", "channel")) return false
        return met(id) || st.optStr("watched") != null || st.optInt("timesWatched") > 0 || st.optInt("flaggedWatched") > 0 || st.optLong("timeOffset") > 0
    }

    /** From before anything was noted: what was done with [id] here is still to be sent, and all that's known is how it is now. */
    fun noteAll(id: String) {
        val mine = history.of(id)
        if (mine.isEmpty()) return
        synchronized(noted) {
            val a = noted.getOrPut(id) { Acts() }
            mine.filter { it.watched }.forEach { e -> a.marks.putIfAbsent(e.videoId, e.updatedAt.coerceAtLeast(1)) }
            a.moved = maxOf(a.moved, mine.maxOf { it.updatedAt })
            save()
        }
    }

    /**
     * Brings [id] here up to date with [there], what the account says about it (null: nothing), and finds out what the
     * account doesn't know yet. [item]: the title, in case nobody has watched any of it. [thorough]: look at everything,
     * also at what seems not to have changed. Throws when that isn't possible now.
     */
    suspend fun settle(id: String, there: JSONObject?, item: LibraryItem? = null, thorough: Boolean = false): Outcome {
        val began = era
        val fresh = synchronized(noted) { noted[id]?.copy() }
        val version = there?.let { StremioAccount.timeIn(it, "_mtime") } ?: 0L
        val lost = sent[id]?.takeIf { there != null && version != it.version && abs(version - it.version) < AT_THE_SAME_TIME_MS && it.times < 5 }
        val acts = lost?.acts?.then(fresh) ?: fresh ?: Acts()
        val mine = history.of(id); val byVideo = mine.associateBy { it.videoId }
        val latest = mine.maxByOrNull { it.updatedAt }
        val type = there?.optStr("type") ?: latest?.type ?: item?.type
        if (type == null || type == "other" || there == null && mine.none { it.watched || it.begun }) return Outcome(false, null) { told(id, fresh) }
        val name = there?.optStr("name") ?: latest?.name.orEmpty(); val poster = there?.optStr("poster") ?: latest?.poster
        val st = there?.optJSONObject("state") ?: JSONObject()
        val now = clock()
        val spot = spotIn(st, id.takeIf { type == "movie" })
        // From later than now: some clock was wrong. So it counts as before what was done here, or else as from now.
        val wrongTime = spot != null && spot.at > now + SAME_MS
        val said = if (wrongTime) spot?.copy(at = if (acts.moved > 0 && mine.any { it.counts && !it.markOnly }) 1 else now) else spot

        // --- What's been watched. (Without a list of its episodes nobody can tell: that's only loaded when it has to be.)
        val packed = st.optStr("watched")
        val seenHere = mine.filter { it.watched }.mapTo(HashSet()) { it.videoId }
        val first = !met(id)
        // (Another app left it in the credits, which counts as watched here.)
        val inTheCredits = said?.takeIf { WatchEntry("", "", "", "", null, null, it.positionMs, it.durationMs, 0).finished }?.videoId
        val anew = thorough || !looked(id)
        val look = type == "movie" || anew && (packed != null || seenHere.isNotEmpty()) || acts.marks.isNotEmpty() || inTheCredits != null || prefs.getLong("marks:$id", 0) != fingerprint(packed) || first && seenHere.isNotEmpty()
        var list = if (look && type != "movie") Episodes.of(episodes, type, id, packed) ?: throw IOException("Couldn't load the episodes of ${name.ifEmpty { id }}") else null
        val alone = type == "movie" || list != null && list.order.isEmpty()
        val ids = if (alone) listOf(id) else list?.order.orEmpty()
        val seenThere = if (alone) (if (st.optInt("timesWatched") > 0 || st.optInt("flaggedWatched") > 0) setOf(id) else emptySet()) else list?.watched
        val unreadable = look && !alone && packed != null && seenThere == null
        val known = ids.toSet(); val had = seenHere.intersect(known)
        // (Not when it's been watched to its end since, somewhere else.)
        val takenBack = acts.marks.filter { (v, t) -> t < 0 && !(said != null && said.videoId == v && said.positionMs == 0L && said.at > -t && v in seenThere.orEmpty()) }.keys
        val added = acts.marks.filterValues { it > 0 }.keys + listOfNotNull(inTheCredits)
        // The first time the two meet nobody's marks are lost. After that the account knows best, but for what was just done here.
        val seen = (seenThere.orEmpty() + (if (first || seenThere == null) had else emptySet()) + added).intersect(known) - takenBack
        val gone = if (look && !unreadable) had - seen else emptySet()

        // --- Where you are: here, and as the account says.
        // The last of those that were watched was watched when the account says, the others before that: an hour each.
        val newest = said?.at?.takeIf { it > 1 } ?: listOf(StremioAccount.timeIn(st, "lastWatched"), version).firstOrNull { it > 0 }?.let(account::toHere)?.coerceAtMost(now) ?: now
        /** You had begun with it here before it was watched elsewhere: it's done now. Not if somebody is in the middle of it since. */
        fun done(e: WatchEntry) = !e.finished && e.updatedAt <= newest + SAME_MS && !(e.videoId == said?.videoId && said.positionMs >= 1_000)
        // (Marked as unwatched elsewhere: what was here before that is void.)
        val valid = mine.filter { it.counts && (it.videoId !in gone || it.begun && it.updatedAt > account.toHere(version)) }
        val my = valid.filter { !it.markOnly }.maxByOrNull { it.updatedAt }
            ?.let { Spot(it.videoId, if (it.finished || look && it.videoId in seenThere.orEmpty() && !it.seen && done(it)) 0 else it.positionMs, it.durationMs, it.updatedAt) }
        val myTime = my?.at ?: 0
        val marked = said?.let { s -> acts.marks[s.videoId]?.takeIf { abs(it) >= s.at } }
        // Taken off "Continue watching" here, and nobody has watched on since.
        val putAwayHere = acts.away > 0 && (said?.at ?: 0) <= acts.away && myTime <= acts.away
        val watchedNow = if (look) seen else seenHere
        /** Where that is from now on, for everyone. */
        var at = said; var mineCounts = false; var nowhere = false
        when {
            putAwayHere -> if (my != null && my.at > (said?.at ?: 0) + SAME_MS) { at = my.copy(positionMs = 0); mineCounts = true } else at = said?.copy(positionMs = 0)
            my != null && (said == null || myTime > said.at + SAME_MS) -> { at = my; mineCounts = true }
            // Put back there: the account has the same place, as one that was taken off.
            my != null && said != null && acts.back > 0 && abs(myTime - said.at) <= SAME_MS -> { at = my; mineCounts = true }
            // The one they're in was marked by hand here since: that's as good as watching it to the end, or as never opening it.
            marked != null -> if (marked > 0) at = said.copy(positionMs = 0)
                else valid.maxByOrNull { it.updatedAt }.let { e -> if (e == null) nowhere = true else { at = if (e.videoId == my?.videoId) my else Spot(e.videoId, if (e.finished) 0 else e.positionMs, e.durationMs, e.updatedAt); mineCounts = true } }
        }
        // An episode's end is where the next one begins, also when that has been watched meanwhile. (Stremio's own apps have
        // that one under "Continue watching" then. Without the list it can't be told, which is no reason not to go on.)
        if (at != null && !putAwayHere && !alone && type != "movie" && at.positionMs < 1_000 && at.videoId in watchedNow) {
            list = list ?: runCatching { Episodes.of(episodes, type, id, null) }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }.getOrNull()
            at = list?.after(at.videoId, watchedNow, now)?.let { at!!.copy(videoId = it, positionMs = 1) } ?: at.copy(positionMs = 0)
        }

        // --- Here.
        // (Done while we were asking: that's for the next time.)
        val since = synchronized(noted) { noted[id] }?.marks.orEmpty().filter { (v, t) -> fresh?.marks?.get(v) != t }.keys
        val came = mutableListOf<WatchEntry>()
        if (look) {
            var n = 0; val base = at?.at?.takeIf { it > 1 } ?: newest
            val lastOne = at?.let { t -> if (t.positionMs == 0L) t.videoId else if (t.upNext) ids.take(ids.indexOf(t.videoId).coerceAtLeast(0)).lastOrNull { it in seen } else null }
            for (v in ids.asReversed()) if (v in seen) {
                val old = byVideo[v]
                val then = if (v == lastOne) base else base - 3_600_000L * ++n
                // (Older versions put the time of the sync on marks, which hid where you really were.)
                val stale = anew && v !in acts.marks && old != null && old.markOnly && old.updatedAt > newest + SAME_MS
                // (Nobody has been anywhere in it: then it was marked by hand.)
                if (v !in since && (v !in had || stale)) came += WatchEntry(v, id, type, name, poster, list?.label(v), 1, 1, if (old != null && done(old)) maxOf(then, old.updatedAt) else then, byHand = said == null)
            }
        }
        // It's news here when somebody was there later than you were here; or as of the same time it's somewhere else: another
        // device knew this place, and marked it, or took it off "Continue watching". (Or what's after your own is just being told.)
        val here = valid.maxByOrNull { it.updatedAt }
        val take = at?.takeIf { t ->
            val same = here != null && here.videoId == t.videoId && t.at <= here.updatedAt + SAME_MS && (if (here.finished) t.positionMs == 0L else here.upNext && t.upNext || abs(here.positionMs - t.positionMs) < SAME_MS && !t.upNext)
            !nowhere && !same && (mineCounts || my == null || t.at > myTime + SAME_MS ||
                // (What was sent just before the app closed can still be noted here, though the account has it.)
                maxOf(fresh?.moved ?: 0, fresh?.back ?: 0) <= (said?.at ?: 0) + SAME_MS && (t.videoId != my.videoId || abs(t.positionMs - my.positionMs) > SAME_MS))
        }?.let { t ->
            // (A moment after what it comes after.)
            val then = if (here != null && t.at <= here.updatedAt + SAME_MS) maxOf(t.at, here.updatedAt + 1_000) else t.at
            t.copy(at = if (t.upNext) maxOf(then, t.at + 1_000) else then)
        }
        fun entry(t: Spot, positionMs: Long, durationMs: Long) = WatchEntry(t.videoId, id, type, name, poster, list?.label(t.videoId), positionMs, durationMs, t.at)
        val place = take?.let { t ->
            when {
                t.positionMs >= 1_000 -> entry(t, t.positionMs, t.durationMs).takeIf { t.durationMs > 1 }
                t.videoId in watchedNow -> entry(t, 1, 1) // to its end, once more perhaps
                alone -> null
                else -> entry(t, 1, maxOf(t.durationMs, 600_000)) // the next one, or taken off "Continue watching": from its beginning
            }
        }
        val putAway = take?.takeIf { it.positionMs == 0L && it.videoId !in watchedNow }?.at?.plus(SAME_MS)
        if (began != era) throw IOException("Somebody else signed in meanwhile")
        val news = history.fromElsewhere(id, came, gone - since, place, putAway, asOf = account.toHere(version))

        // --- There.
        val out = there?.let { JSONObject(it.toString()) }
            ?: account.newLibraryItem(LibraryItem(id, type, name.ifEmpty { item?.name.orEmpty() }, poster ?: item?.poster, now)).put("removed", true).put("temp", true) // like Stremio: watched, but not in your library
        val s = out.optJSONObject("state") ?: JSONObject().also { out.put("state", it) }
        var differs = false
        if (look && alone && seen != seenThere) {
            s.put("timesWatched", if (id in seen) maxOf(1, s.optInt("timesWatched")) else 0).put("flaggedWatched", if (id in seen) 1 else 0); differs = true
        } else if (look && !alone && seen != seenThere.orEmpty() && (!unreadable || acts.marks.isNotEmpty())) {
            s.put("watched", WatchedBitfield.encode(seen, ids)); differs = true
        }
        if (nowhere && (!alone || (said?.positionMs ?: 0) > 0)) {
            s.put("timeOffset", 0); if (!alone) s.put("video_id", JSONObject.NULL).put("season", JSONObject.NULL).put("episode", JSONObject.NULL)
            differs = true
        } else at?.let { to ->
            if (said == null || wrongTime || to.videoId != said.videoId || to.positionMs != said.positionMs || abs(to.at - said.at) > SAME_MS) {
                s.put("video_id", to.videoId).put("timeOffset", to.positionMs).put("lastWatched", Instant.ofEpochMilli(account.toThere(to.at)).toString())
                if (to.durationMs > 1) s.put("duration", to.durationMs)
                // (Its desktop app starts from the beginning when these don't fit.)
                (list?.numbers(to.videoId) ?: byVideo[to.videoId]?.label?.let(NUMBERS::find)?.let { it.groupValues[1].toInt() to it.groupValues[2].toInt() })
                    ?.let { (season, episode) -> s.put("season", season).put("episode", episode) }
                if (out.optBoolean("removed") && to.positionMs > 0) out.put("temp", true)
                differs = true
            }
        }
        return Outcome(news, out.takeIf { differs }, again = unreadable) { written ->
            val e = prefs.edit().putBoolean("synced:$id", true)
            if (!unreadable) e.putLong("marks:$id", fingerprint(s.optStr("watched")))
            e.apply()
            if (differs && !acts.nothing) sent[id] = Sent(acts, written, 1 + (lost?.times ?: 0)) else if (sent[id]?.version != version) sent.remove(id)
            told(id, fresh)
        }
    }

    /** A title's episodes, and which of them the account has as watched (null: it can't be told). */
    private class Episodes(private val all: List<Video>, packed: String?) {
        val order: List<String> = WatchedBitfield.stremioOrder(all)
        val watched: Set<String>? = if (packed == null) emptySet() else WatchedBitfield.decode(packed, order)
        private val byId = all.associateBy { it.id }

        fun label(v: String) = byId[v]?.let { e -> listOfNotNull(numbers(v)?.let { (s, n) -> "S${s}E$n" }, e.title.ifBlank { null }).joinToString(" · ") }
        fun numbers(v: String): Pair<Int, Int>? = byId[v]?.let { e -> e.season?.let { s -> e.episode?.let { s to it } } }

        /** The next episode after [v] that's out and that you haven't watched. */
        fun after(v: String, seen: Set<String>, now: Long): String? {
            val inOrder = all.filter { (it.season ?: 0) > 0 }.sortedWith(compareBy({ it.season }, { it.episode }))
            val i = inOrder.indexOfFirst { it.id == v }
            return if (i < 0) null else inOrder.drop(i + 1).firstOrNull { it.id !in seen && (it.releasedAt ?: 0) <= now }?.id
        }

        companion object {
            suspend fun of(ask: suspend (String, String, Boolean) -> List<Video>?, type: String, id: String, packed: String?): Episodes? {
                val kept = ask(type, id, false) ?: return null
                if (kept.isEmpty() && type == "series") return null // (its page came without them)
                val e = Episodes(kept, packed)
                if (e.watched != null || e.order.isEmpty()) return e
                // It has an episode this device hasn't heard of yet: a new one, most likely.
                return ask(type, id, true)?.takeIf { it.isNotEmpty() }?.let { Episodes(it, packed) } ?: e
            }
        }
    }

    private fun fingerprint(packed: String?): Long = packed?.hashCode()?.toLong() ?: 0L

    /** Where the account says you are. */
    private fun spotIn(st: JSONObject, otherwise: String?): Spot? {
        val at = StremioAccount.timeIn(st, "lastWatched").takeIf { it > 0 } ?: return null
        return Spot(st.optStr("video_id") ?: otherwise ?: return null, st.optLong("timeOffset"), st.optLong("duration"), account.toHere(at))
    }

    companion object {
        /** Two times this close are the same one: clocks and the way there take a moment. */
        private const val SAME_MS = 5_000L
        /** Two versions of a title from within this time: whoever wrote the second didn't know the first. */
        private const val AT_THE_SAME_TIME_MS = 30_000L
        private val NUMBERS = Regex("""^S(\d+)E(\d+)""")
    }
}
