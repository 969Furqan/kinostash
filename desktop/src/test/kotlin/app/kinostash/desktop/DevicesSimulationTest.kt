package app.kinostash.desktop

import app.kinostash.android.data.Library
import app.kinostash.android.data.LibraryItem
import app.kinostash.android.data.StremioAccount
import app.kinostash.android.data.StremioSync
import app.kinostash.android.data.Video
import app.kinostash.android.data.WatchEntry
import app.kinostash.android.data.WatchHistory
import app.kinostash.android.data.WatchSync
import app.kinostash.android.data.WatchedBitfield
import app.kinostash.android.data.current
import app.kinostash.android.data.nextIn
import app.kinostash.android.platform.Platform
import app.kinostash.android.platform.Prefs
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Delay
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.PriorityQueue
import kotlin.coroutines.CoroutineContext
import kotlin.math.abs
import kotlin.random.Random

/**
 * Two or three devices with the real thing on them, one account, and days nobody thought of: people watch, look into
 * something for a moment, mark, change their mind, tidy up; devices are offline, closed at the wrong moment, set to the wrong
 * time; an addon is down; one of Stremio's own apps is in between. In the end everybody says the same, and nothing
 * anybody watched is lost.
 */
class DevicesSimulationTest {
    /** Everything happens on this clock, one thing at a time. */
    @OptIn(InternalCoroutinesApi::class)
    private class Clockwork(var now: Long) : CoroutineDispatcher(), Delay {
        private class Thing(val at: Long, val n: Long, val what: Runnable) : Comparable<Thing> { override fun compareTo(other: Thing) = compareValuesBy(this, other, { it.at }, { it.n }) }
        private val queue = PriorityQueue<Thing>(); private var n = 0L
        private fun add(at: Long, what: Runnable) = Thing(at, n++, what).also(queue::add)
        override fun dispatch(context: CoroutineContext, block: Runnable) { add(now, block) }
        override fun scheduleResumeAfterDelay(timeMillis: Long, continuation: CancellableContinuation<Unit>) {
            val t = add(now + timeMillis) { with(continuation) { resumeUndispatched(Unit) } }
            continuation.invokeOnCancellation { queue.remove(t) }
        }
        override fun invokeOnTimeout(timeMillis: Long, block: Runnable, context: CoroutineContext): DisposableHandle = add(now + timeMillis, block).let { t -> DisposableHandle { queue.remove(t) } }
        fun pass(ms: Long) { val end = now + ms; while (queue.isNotEmpty() && queue.peek().at <= end) { val t = queue.poll(); now = maxOf(now, t.at); t.what.run() }; now = end }
    }

    private class Kept(name: String) : Platform {
        private val root = File(if (File("/dev/shm").isDirectory) "/dev/shm" else System.getProperty("java.io.tmpdir"), "ks-sim-$name-${System.nanoTime()}").apply { mkdirs() }
        override val filesDir = File(root, "files").apply { mkdirs() }
        override val cacheDir = File(root, "cache").apply { mkdirs() }
        override val downloadsDir = File(root, "dl")
        override val appVersion = "test"
        private val stores = mutableMapOf<String, MemPrefs>()
        override fun prefs(name: String): Prefs = stores.getOrPut(name) { MemPrefs() }
        override fun toast(message: String, long: Boolean) {}
        override fun openUrl(url: String) {}
        override fun shareText(title: String, text: String) {}
        override fun isOnline() = true
        override fun isUnmetered() = true
        override fun startDownloads() {}
        fun gone() { root.deleteRecursively() }
    }

    /** Somebody watched [video] up to [pos] (null: to the end). */
    private class Last(val at: Long, val who: Char, val video: String, val pos: Long?)

    private class Title(val id: String, val type: String, val videos: List<Video>, val minutes: Int)

    private inner class World(val seed: Int) {
        val r = Random(seed); val clock = Clockwork(START); val log = mutableListOf<String>()
        val store = LinkedHashMap<String, String>(); var puts = 0
        val withStremio = seed % 3 == 0
        /** Nobody takes a mark back: then nothing that was watched may be missing. */
        val onlyForward = seed % 2 == 0
        val titles = listOf(
            Title("tt1", "movie", emptyList(), 100), Title("tt2", "movie", emptyList(), 80),
            show("tt3", 6, 0), show("tt4", 9, 3),
        )
        private fun show(id: String, n: Int, later: Int) = Title(id, "series", (1..n).map { e -> Video("$id:1:$e", "Part $e", 1, e, Instant.ofEpochMilli(if (e > n - later) START + (e - n + later) * 2 * DAY else START - 100 * DAY).toString(), null) }, 40)
        val devices = (0 until if (r.nextInt(3) == 0) 3 else 2).map { Device("ABC"[it], when (r.nextInt(5)) { 0 -> r.nextLong(-120, 120) * 1_000; 1 -> r.nextLong(-12, 12) * HOUR; else -> 0 }) }
        val stremio = if (withStremio) StremioApp() else null
        /** Videos somebody watched to the end or marked, and those somebody took back. */
        val watched = mutableSetOf<String>(); val takenBack = mutableSetOf<String>()
        val last = mutableMapOf<String, MutableList<Last>>(); val touched = mutableSetOf<String>()

        fun note(who: Any, what: String) { log += "${stamp(clock.now)} $who: $what" }
        private fun stamp(t: Long) = ((t - START) / 1000).let { "%dd %02d:%02d:%02d".format(it / 86400, it / 3600 % 24, it / 60 % 60, it % 60) }

        /** Stremio's server. */
        private fun short(o: JSONObject) = o.getJSONObject("state").let { s ->
            val seen = if (o.getString("type") == "movie") s.optInt("timesWatched").toString() else s.optString("watched").takeIf { it.length > 4 }?.let { w -> WatchedBitfield.decode(w, WatchedBitfield.stremioOrder(titles.first { it.id == o.getString("_id") }.videos))?.map { it.substringAfterLast(':') } }.toString()
            "${o.getString("_id")} watched $seen, at ${s.opt("video_id")} ${s.optLong("timeOffset") / 1000.0} s as of ${s.optStr("lastWatched")?.let { stamp(Instant.parse(it).toEpochMilli()) }}, ${if (o.optBoolean("removed")) "out" else "in"}${if (o.optBoolean("temp")) " temp" else ""}"
        }
        private fun JSONObject.optStr(k: String) = optString(k).takeIf { it.isNotBlank() && it != "null" }
        fun answer(who: Any, method: String, body: JSONObject): JSONObject = JSONObject().put("result", when (method) {
            "datastoreGet" -> JSONArray((if (body.optBoolean("all")) store.values.toList() else body.getJSONArray("ids").let { a -> (0 until a.length()).mapNotNull { store[a.getString(it)] } }).map(::JSONObject))
            "datastoreMeta" -> JSONArray(store.map { (id, o) -> JSONArray().put(id).put(StremioAccount.timeIn(JSONObject(o), "_mtime")) })
            "datastorePut" -> { val c = body.getJSONArray("changes"); for (i in 0 until c.length()) c.getJSONObject(i).let { store[it.getString("_id")] = it.toString(); puts++; note(who, "    sends ${short(it)}") }; JSONObject().put("success", true) }
            else -> JSONObject()
        })

        inner class Device(val name: Char, val off: Long) {
            val kept = Kept("$seed$name")
            var online = true; var addon = true; var listFrom = START
            private var scope = CoroutineScope(clock + SupervisorJob())
            lateinit var history: WatchHistory; lateinit var library: Library; lateinit var account: StremioAccount; lateinit var sync: StremioSync
            var open = false
            override fun toString() = name.toString()

            private suspend fun ask(method: String, body: JSONObject): Pair<JSONObject, Long> {
                val sent = JSONObject(body.toString())
                delay(r.nextLong(20, 900)); if (!online) throw IOException("offline")
                val said = answer(this, method, sent); val then = clock.now
                if (System.getenv("KS_SEED") != null) note(this, "    asks $method ${sent.optJSONArray("ids") ?: ""} -> ${said.opt("result").toString().let { if (method == "datastoreGet") JSONArray(it).let { a -> (0 until a.length()).map { i -> short(a.getJSONObject(i)) } }.toString() else it.take(200) }}")
                delay(r.nextLong(20, 900)); if (!online) throw IOException("offline")
                return said to then / 1000 * 1000
            }

            fun open() {
                if (open) return
                open = true; scope = CoroutineScope(clock + SupervisorJob())
                val time = { clock.now + off }
                history = WatchHistory(kept, time); library = Library(kept)
                account = StremioAccount(kept, time, ::ask, r)
                if (!account.isSignedIn) account.useSignIn("key", "me@example.com")
                val watch = WatchSync(kept, history, account, { _, id, fresh ->
                    delay(r.nextLong(10, 500)); if (!addon || !online) null else {
                        if (fresh || clock.now - listFrom > DAY) listFrom = clock.now // (its list is up to a day old)
                        titles.first { it.id == id }.videos.filter { (it.releasedAt ?: 0) <= listFrom + 3 * DAY }
                    }
                }, time)
                sync = StremioSync(kept, account, library, watch, history, scope, time)
                history.onChange = sync::watched; library.onChange = sync::libraryChanged
                sync.start()
            }
            /** Closed, or [killed]: then nothing gets to finish what it was at. */
            fun close(killed: Boolean = false) {
                if (!open) return
                val files = listOf("watch_history.json", "watching.json").map { File(kept.profileDir, it) }.associateWith { if (it.exists()) it.readText() else null }
                open = false; scope.cancel(); clock.pass(0)
                if (killed) files.forEach { (f, text) -> if (text == null) f.delete() else f.writeText(text) }
            }

            /**
             * What a press on the title would play: (episode, minute if you're in the middle of it), or null when there's nothing.
             * (The account knows one place in a title. That this episode was left halfway before that, only a device that was there knows.)
             */
            fun offer(t: Title): Pair<String, Long?>? {
                history.of(t.id).current()?.let { return it.videoId to it.positionMs / 60_000 }
                if (t.type == "movie") return if (history.isWatched(t.id)) null else t.id to null
                val out = t.videos.filter { (it.releasedAt ?: 0) <= clock.now }
                return (history.of(t.id).nextIn(out.map { it.id }) ?: out.firstOrNull()?.id?.takeIf { seen(t).isEmpty() })?.let { it to null }
            }
            fun seen(t: Title) = (if (t.type == "movie") listOf(t.id) else t.videos.map { it.id }).filter { history.isWatched(it) }.toSet()

            private fun entry(t: Title, video: String, pos: Long) = WatchEntry(video, t.id, t.type, "Title ${t.id}", null, video.split(':').takeIf { it.size == 3 }?.let { "S${it[1]}E${it[2]}" }, pos, t.minutes * MIN, clock.now + off)

            fun play(t: Title, video: String, minutes: Double) {
                val dur = t.minutes * MIN; var pos = history.positionFor(video)
                val to = minOf(dur, pos + (minutes * MIN).toLong())
                note(this, "watches $video from ${pos / 1000} s to ${to / 1000} s${if (!online) " (offline)" else ""}")
                while (pos < to) { val step = minOf(5 * MIN, to - pos); clock.pass(step); pos += step; history.update(entry(t, video, pos)) }
                history.update(entry(t, video, to), force = true); been(t, video)
            }
            private fun been(t: Title, video: String) {
                val e = history.entries.value.first { it.videoId == video }
                if (e.finished) watched += video
                if (e.begun || e.finished) last.getOrPut(t.id) { mutableListOf() } += Last(clock.now, name, video, if (e.finished) null else e.positionMs)
            }

            fun act() {
                val t = titles.random(r)
                val videos = if (t.type == "movie") listOf(t.id) else t.videos.filter { (it.releasedAt ?: 0) <= clock.now }.map { it.id }
                fun mark(ids: List<String>, on: Boolean) {
                    note(this, "${if (on) "marks" else "UNMARKS"} $ids${if (!online) " (offline)" else ""}")
                    history.setWatched(ids.map { entry(t, it, 1) }, on); if (on) watched += ids else takenBack += ids; touched += t.id
                }
                when (r.nextInt(if (onlyForward) 88 else 100)) {
                    in 0..44 -> { // Goes on with something, or picks an episode.
                        if (r.nextBoolean()) { sync.look(t.id); clock.pass(2_500) }
                        val v = offer(t)?.first?.takeIf { r.nextInt(5) > 0 } ?: videos.random(r)
                        play(t, v, if (r.nextInt(3) == 0) 500.0 else r.nextDouble(0.7, t.minutes * 1.0))
                    }
                    in 45..54 -> { val v = videos.random(r); note(this, "looks into $v"); clock.pass(10_000); history.update(entry(t, v, minOf(t.minutes * MIN, history.positionFor(v) + 10_000)), force = true); been(t, v) }
                    in 55..64 -> mark(if (r.nextBoolean()) listOf(videos.random(r)) else videos.take(r.nextInt(1, videos.size + 1)), true)
                    in 65..72 -> {
                        if (history.of(t.id).current() == null) return
                        val gone = history.dismissContinue(t.id)
                        touched += t.id; note(this, "takes ${t.id} off")
                        if (r.nextBoolean()) { clock.pass(r.nextLong(500, 9_000)); history.restore(gone); note(this, "puts ${t.id} back") }
                    }
                    in 73..80 -> { library.add(LibraryItem(t.id, t.type, "Title ${t.id}", null, clock.now + off)); note(this, "adds ${t.id}${if (!online) " (offline)" else ""}") }
                    in 81..87 -> { library.remove(t.id); note(this, "removes ${t.id}${if (!online) " (offline)" else ""}") }
                    else -> { val on = videos.filter { history.isWatched(it) }; if (on.isNotEmpty()) mark(if (r.nextInt(4) == 0) on else listOf(on.random(r)), false) }
                }
            }
        }

        /** One of Stremio's own apps, as its desktop app works: it has its own copies, and of two versions the later one counts. */
        inner class StremioApp {
            private val mine = LinkedHashMap<String, JSONObject>()
            private fun time(o: JSONObject) = StremioAccount.timeIn(o, "_mtime")
            fun sync() {
                for (id in (mine.keys + store.keys).toSet()) {
                    val a = mine[id]; val b = store[id]?.let(::JSONObject)
                    if (a == null || b != null && time(b) > time(a)) mine[id] = b!! else if (b == null || time(a) > time(b)) { store[id] = a.toString(); note("Stremio", "    sends ${short(a)}") }
                }
            }
            fun act() {
                sync()
                val t = titles.random(r)
                val o = mine.getOrPut(t.id) { JSONObject().put("_id", t.id).put("type", t.type).put("name", "Title ${t.id}").put("removed", true).put("temp", true).put("_ctime", Instant.ofEpochMilli(clock.now).toString()).put("state", JSONObject().put("timeOffset", 0).put("timesWatched", 0).put("flaggedWatched", 0).put("duration", 0)) }
                val s = o.getJSONObject("state"); val out = t.videos.filter { (it.releasedAt ?: 0) <= clock.now }.map { it.id }
                val v = if (t.type == "movie") t.id else s.optString("video_id").takeIf { it in out && r.nextInt(3) > 0 } ?: out.random(r)
                val from = if (s.optString("video_id") == v) s.optLong("timeOffset") else 0; val dur = t.minutes * MIN
                val to = if (r.nextInt(3) == 0) dur else minOf(dur * 9 / 10, from + r.nextLong(MIN, dur / 2))
                if (to <= from) return
                clock.pass(to - from); note("Stremio", "watches $v to ${to / 1000} s")
                s.put("video_id", v).put("lastWatched", Instant.ofEpochMilli(clock.now).toString()).put("duration", dur).put("timeOffset", to)
                if (to == dur) {
                    s.put("timeOffset", 0); watched += v
                    if (t.type == "movie") s.put("timesWatched", s.optInt("timesWatched") + 1).put("flaggedWatched", 1)
                    else {
                        val order = WatchedBitfield.stremioOrder(t.videos)
                        s.put("watched", WatchedBitfield.encode((s.optString("watched").takeIf { it.isNotBlank() }?.let { WatchedBitfield.decode(it, order) } ?: emptySet()) + v, order))
                        out.getOrNull(out.indexOf(v) + 1)?.let { s.put("video_id", it).put("timeOffset", 1) }
                    }
                }
                last.getOrPut(t.id) { mutableListOf() } += Last(clock.now, 'S', v, to.takeIf { it < dur })
                if (o.optBoolean("removed")) o.put("temp", true)
                o.put("_mtime", Instant.ofEpochMilli(maxOf(clock.now, time(o) + 1)).toString()); sync()
            }
        }

        fun run(): String? {
            try {
                repeat(r.nextInt(8, 45)) {
                    if (stremio != null && r.nextInt(4) == 0) stremio.act() else {
                        val d = devices.random(r)
                        if (r.nextInt(6) == 0) d.online = !d.online
                        if (r.nextInt(12) == 0) d.addon = !d.addon
                        if (!d.open) { d.open(); clock.pass(r.nextLong(200, 9_000)) }
                        repeat(r.nextInt(1, 4)) { d.act(); clock.pass(r.nextLong(100, 8_000)) }
                        if (r.nextInt(3) > 0) d.close(killed = r.nextInt(3) == 0)
                    }
                    clock.pass(when (r.nextInt(4)) { 0 -> r.nextLong(1_000, 40_000); 1 -> r.nextLong(MIN, 50 * MIN); else -> r.nextLong(HOUR, 20 * HOUR) })
                }
                note("everyone", "is online"); devices.forEach { it.online = true; it.addon = true; it.open() }
                clock.pass(65 * MIN); stremio?.sync()
                // Until nobody has anything to say any more.
                var quiet = 0; var n = 0
                while (quiet < 3) {
                    val before = puts; clock.pass(12 * MIN); if (puts == before) quiet++ else quiet = 0
                    if (++n > 60) return "they never come to rest: ${log.filter { "sends" in it }.takeLast(4)}"
                }
                return judge()
            } catch (e: Throwable) {
                return "threw $e ${e.stackTrace.take(6)}"
            } finally { devices.forEach { it.close(); it.kept.gone() } }
        }

        private fun judge(): String? {
            devices.firstOrNull { it.sync.waiting.isNotEmpty() }?.let { return "$it still has to send ${it.sync.waiting}" }
            for (t in titles) {
                val seen = devices.map { it.seen(t) }
                if (seen.toSet().size > 1) return "${t.id} watched: ${devices.zip(seen)}"
                val st = store[t.id]?.let { JSONObject(it).getJSONObject("state") }
                val there = if (st == null) emptySet() else if (t.type == "movie") (if (st.optInt("timesWatched") > 0) setOf(t.id) else emptySet())
                    else st.optString("watched").takeIf { it.isNotBlank() && it != "null" }?.let { WatchedBitfield.decode(it, WatchedBitfield.stremioOrder(t.videos)) } ?: emptySet()
                if (there != seen[0]) return "${t.id} watched: the account says $there, the devices ${seen[0]}"
                val all = if (t.type == "movie") listOf(t.id) else t.videos.map { it.id }
                // (Stremio's own app writes what it knew when it began to play: what others did meanwhile is gone. Nobody can help that.)
                if (stremio == null) (all.toSet() intersect watched - takenBack).firstOrNull { it !in seen[0] }?.let { return "$it was watched, and is lost" }
                val offers = devices.map { it.offer(t) }
                // (The next one can have been begun before, here and there: only who did knows how far.)
                val inside = (st?.optLong("timeOffset") ?: 0) >= 1_000
                if (seen[0].isEmpty() && !inside) continue // (nobody has seen any of it: then there's nothing to agree on)
                if (offers.map { it?.first }.toSet().size > 1 || inside && offers.mapNotNull { it?.second }.toSet().size > 1) return "${t.id} goes on at: ${devices.zip(offers)}"
                // Where the last one left off is where everyone goes on (unless somebody tidied up).
                val l = last[t.id].orEmpty().sortedBy { it.at }
                val end = l.lastOrNull()
                if (end?.pos != null && end.pos > 30_000 && t.id !in touched && (l.size < 2 || l[l.size - 2].who == end.who || end.at - l[l.size - 2].at > 15_000) && offers[0] != end.video to end.pos / 60_000)
                    return "${t.id}: ${end.who} was last at ${end.video} ${end.pos / 60_000} min, everyone goes on at ${offers[0]}"
            }
            val libs = devices.map { d -> d.library.items.value.map { it.id }.toSet() }
            if (libs.toSet().size > 1) return "the library: ${devices.zip(libs)}"
            val there = store.values.map(::JSONObject).filter { !it.optBoolean("removed") && !it.optBoolean("temp") }.map { it.getString("_id") }.toSet()
            if (there != libs[0]) return "the library: the account says $there, the devices ${libs[0]}"
            return null
        }
    }

    @Test fun everybodySaysTheSame() {
        val one = System.getenv("KS_SEED")?.toInt()
        val runs = if (one != null) listOf(one) else (0 until 300 * (System.getenv("KS_DEVICES")?.toInt() ?: 1)).toList()
        val began = System.currentTimeMillis(); val bad = mutableListOf<String>()
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
        runs.map { seed ->
            pool.submit {
                val w = World(seed); val why = w.run(); val story = w.log.joinToString("\n")
                if (one != null) println(story)
                val who = w.devices.joinToString { "${it.name} ${it.off / 1000} s off" } + if (w.withStremio) ", and Stremio" else ""
                if (why != null) synchronized(bad) { bad += "seed $seed ($who): $why\n$story" }
            }
        }.forEach { it.get() }
        pool.shutdown()
        println("RESULT ${runs.size} runs in ${System.currentTimeMillis() - began} ms, ${bad.size} went wrong")
        assertEquals(bad.sortedBy { it.length }.take(System.getenv("KS_SHOW")?.toInt() ?: 2).joinToString("\n\n"), 0, bad.size)
    }

    private companion object {
        const val MIN = 60_000L; const val HOUR = 60 * MIN; const val DAY = 24 * HOUR
        const val START = 1_760_000_000_000L
    }
}
