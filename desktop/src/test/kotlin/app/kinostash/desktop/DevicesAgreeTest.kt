package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.data.StremioAccount
import app.kinostash.android.data.WatchEntry
import app.kinostash.android.data.WatchedBitfield
import app.kinostash.android.data.Video
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import java.net.InetSocketAddress
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

/**
 * This device, and what another one has done meanwhile (which is what the account says): neither loses anything.
 * [DevicesSimulationTest] has several real ones, on evenings nobody thought of.
 */
class DevicesAgreeTest {
    companion object {
        private lateinit var server: HttpServer
        private val store = ConcurrentHashMap<String, JSONObject>()
        private const val HOUR = 3_600_000L
        private const val MIN = 60_000L

        @BeforeClass @JvmStatic fun start() {
            server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
            server.createContext("/") { x ->
                val path = x.requestURI.path; val sent = x.requestBody.readBytes().decodeToString()
                val said = when {
                    path == "/manifest.json" -> """{"id":"devices.test","name":"Shows","version":"1","resources":["meta"],"types":["series"],"idPrefixes":["dev"],"catalogs":[]}"""
                    path.startsWith("/meta/series/") -> path.substringAfterLast('/').removeSuffix(".json").let { id ->
                        JSONObject().put("meta", JSONObject().put("id", id).put("type", "series").put("name", "Show $id").put("videos", JSONArray((1..10).map { n -> JSONObject().put("id", "$id:1:$n").put("season", 1).put("episode", n).put("title", "Part $n").put("released", "2025-01-%02dT00:00:00Z".format(n)) }))).toString()
                    }
                    else -> {
                        val body = JSONObject(sent)
                        JSONObject().put("result", when (path.substringAfterLast('/')) {
                            "datastoreGet" -> {
                                val ids = body.optJSONArray("ids")?.let { a -> (0 until a.length()).map(a::getString) }.orEmpty()
                                JSONArray(if (body.optBoolean("all")) store.values.toList() else ids.mapNotNull { store[it] })
                            }
                            "datastorePut" -> body.getJSONArray("changes").let { ch -> for (i in 0 until ch.length()) ch.getJSONObject(i).let { store[it.getString("_id")] = it }; JSONObject().put("success", true) }
                            "datastoreMeta" -> JSONArray(store.values.map { JSONArray().put(it.getString("_id")).put(Instant.parse(it.getString("_mtime")).toEpochMilli()) })
                            else -> JSONObject()
                        }).toString()
                    }
                }.toByteArray()
                x.sendResponseHeaders(200, said.size.toLong()); x.responseBody.use { it.write(said) }
            }
            server.start()
            val base = "http://127.0.0.1:${server.address.port}"
            StremioAccount.API = "$base/api"
            Core.init(TestPlatform("devicesAgree"))
            runBlocking { Core.addons.install("$base/manifest.json") }
            Core.account.useSignIn("key", "me@example.com")
        }

        @AfterClass @JvmStatic fun stop() { server.stop(0); Core.account.logout(); StremioAccount.API = "https://api.strem.io/api" }
    }

    private val now = System.currentTimeMillis()
    private fun episodes(id: String) = (1..10).map { Video("$id:1:$it", "Part $it", 1, it, null, null, null) }
    private fun order(id: String) = (1..10).map { "$id:1:$it" }

    /** Another device has watched these episodes, and is at [at] minutes of [video] (an hour long) as of [hoursAgo]. */
    private fun elsewhere(id: String, watched: Set<Int>, video: Int, at: Long, hoursAgo: Double, changedAt: Long = now) {
        val before = store[id]
        val state = (before?.optJSONObject("state") ?: JSONObject()).put("watched", WatchedBitfield.encode(watched.map { "$id:1:$it" }.toSet(), order(id))).put("timesWatched", 0).put("flaggedWatched", 0)
            .put("video_id", "$id:1:$video").put("timeOffset", at * MIN).put("duration", 60 * MIN).put("lastWatched", Instant.ofEpochMilli(now - (hoursAgo * HOUR).toLong()).toString())
        store[id] = (before ?: JSONObject().put("_id", id).put("type", "series").put("name", "Show $id").put("removed", true).put("temp", true)).put("state", state).put("_mtime", Instant.ofEpochMilli(changedAt).toString())
    }
    /** Watched here, up to [at] minutes of that episode. */
    private fun here(id: String, episode: Int, at: Long, hoursAgo: Double) =
        Core.history.update(WatchEntry("$id:1:$episode", id, "series", "Show $id", null, "S1E$episode", at * MIN, 60 * MIN, now - (hoursAgo * HOUR).toLong()), force = true)
    private fun sync() = runBlocking { Core.stremioSync.syncNow() }
    private fun seenHere(id: String) = (1..10).filter { Core.history.isWatched("$id:1:$it") }.toSet()
    private fun seenThere(id: String) = WatchedBitfield.decode(store[id]!!.getJSONObject("state").getString("watched"), order(id))!!.map { it.substringAfterLast(':').toInt() }.toSet()
    private fun placeHere(id: String) = Core.history.continueWatching().firstOrNull { it.metaId == id }?.let { it.videoId.substringAfterLast(':').toInt() to it.positionMs / MIN }
    private fun placeThere(id: String) = store[id]!!.getJSONObject("state").let { s -> s.getString("video_id").substringAfterLast(':').toInt() to s.getLong("timeOffset") / MIN }

    @Test fun marksFromBothSidesStay() {
        elsewhere("dev1", setOf(1, 2, 3), 3, 0, 48.0, now - 40 * HOUR); sync()
        assertEquals(setOf(1, 2, 3), seenHere("dev1"))
        // On a train, without internet: episode 5. Meanwhile someone watches episode 4 on the TV.
        here("dev1", 5, 60, 5.0)
        elsewhere("dev1", setOf(1, 2, 3, 4), 4, 0, 3.0)
        sync()
        assertEquals("on the account", setOf(1, 2, 3, 4, 5), seenThere("dev1"))
        assertEquals("and here", setOf(1, 2, 3, 4, 5), seenHere("dev1"))
    }

    @Test fun theLaterPlaceWins() {
        elsewhere("dev2", setOf(1), 1, 0, 48.0, now - 40 * HOUR); sync()
        here("dev2", 2, 20, 12.0)                  // the phone, at noon, without internet
        elsewhere("dev2", setOf(1), 2, 45, 3.0)    // the TV, in the evening
        sync()
        assertEquals("on the account", 2 to 45L, placeThere("dev2"))
        assertEquals("and here", 2 to 45L, placeHere("dev2"))
        // And the other way round.
        here("dev2", 2, 55, 1.0); sync()
        assertEquals(2 to 55L, placeThere("dev2"))
    }

    @Test fun openingAWatchedEpisodeAgainKeepsItsMark() {
        elsewhere("dev3", setOf(1, 2, 3), 3, 0, 48.0, now - 40 * HOUR); sync()
        Core.history.update(WatchEntry("dev3:1:2", "dev3", "series", "Show dev3", null, "S1E2", 10_000, 60 * MIN, now), force = true)
        assertEquals("ten seconds of it", setOf(1, 2, 3), seenHere("dev3"))
        sync()
        assertEquals(setOf(1, 2, 3), seenThere("dev3"))
        here("dev3", 2, 20, 0.0)
        assertEquals("watching it once more", 2 to 20L, placeHere("dev3"))
        assertEquals(setOf(1, 2, 3), seenHere("dev3"))
    }

    @Test fun takenOffContinueWatching() {
        elsewhere("dev4", setOf(1), 2, 30, 5.0, now - 4 * HOUR); sync()
        assertEquals(2 to 30L, placeHere("dev4"))
        val gone = Core.history.dismissContinue("dev4"); sync()
        assertEquals("nothing to go on with on the other devices", 2 to 0L, placeThere("dev4"))
        elsewhere("dev4", setOf(1), 2, 0, 5.0); sync()
        assertEquals("and it doesn't come back", null, placeHere("dev4"))
        Core.history.restore(gone); sync()
        assertEquals("undone", 2 to 30L, placeThere("dev4"))
        // Taken off on another device.
        elsewhere("dev4", setOf(1), 2, 0, 5.0, now + 120_000); sync()
        assertEquals(null, placeHere("dev4"))
    }

    /** For Stremio's own apps the later time counts: with a clock that's behind, what's done here would be thrown away. */
    @Test fun aChangeIsAlwaysNewerThanTheOneBefore() {
        elsewhere("dev5", setOf(1), 1, 0, 1.0, changedAt = now + 3 * HOUR); sync()
        here("dev5", 2, 60, 0.0); sync()
        assertEquals(setOf(1, 2), seenThere("dev5"))
        assertTrue(store["dev5"]!!.getString("_mtime"), Instant.parse(store["dev5"]!!.getString("_mtime")).toEpochMilli() > now + 3 * HOUR)
    }

    @Test fun filesOnThisComputerStayHere() {
        Core.history.update(WatchEntry("file:/home/me/private.mkv", "file:/home/me/private.mkv", "movie", "private", null, null, 20 * MIN, 60 * MIN, now), force = true)
        Core.stremioSync.sendNow(); sync()
        assertFalse(store.keys.toString(), store.keys.any { "private" in it })
    }

    @Test fun marksKeepTheirTime() {
        elsewhere("dev6", setOf(1, 2, 3), 3, 0, 72.0); sync()
        val e = Core.history.entries.value.filter { it.metaId == "dev6" }.associateBy { it.videoId.last().digitToInt() }
        assertEquals("the last one was watched then", now - 72 * HOUR, e.getValue(3).updatedAt)
        assertTrue("and the others before it", e.getValue(1).updatedAt < e.getValue(2).updatedAt && e.getValue(2).updatedAt < e.getValue(3).updatedAt)
    }

    /** Right after signing in: that it didn't work is said, rather than that there was nothing. */
    @Test fun aFirstSyncThatFailsSaysSo() {
        val was = StremioAccount.API; StremioAccount.API = "http://127.0.0.1:1/api"
        try {
            assertTrue(runBlocking { runCatching { Core.stremioSync.sync(full = true) } }.isFailure)
            assertTrue(Core.stremioSync.status.value.error != null && !Core.stremioSync.status.value.syncing)
        } finally { StremioAccount.API = was }
        sync(); assertEquals(null, Core.stremioSync.status.value.error)
    }

    /** Its page is opened: what was watched elsewhere a moment ago is there, without waiting for the next sync. */
    @Test fun openingItsPageAsks() {
        elsewhere("dev8", setOf(1), 2, 10, 5.0, now - 4 * HOUR); sync()
        elsewhere("dev8", setOf(1), 2, 40, 0.1)
        Core.stremioSync.look("dev8")
        val end = System.currentTimeMillis() + 10_000
        while (placeHere("dev8") != 2 to 40L && System.currentTimeMillis() < end) Thread.sleep(20)
        assertEquals(2 to 40L, placeHere("dev8"))
    }

    /** An older version only kept which titles were to be sent. */
    @Test fun whatAnOlderVersionStillHadToSend() {
        val p = TestPlatform("older")
        p.prefs("stremio_sync").edit().putString("out_watch", "[\"dev9\"]").putString("mtimes", "{}").apply(); p.prefs("watch_sync").edit().putBoolean("synced:dev9", true).apply()
        elsewhere("dev9", setOf(1), 1, 0, 9.0)
        java.io.File(p.profileDir, "watch_history.json").writeText(JSONArray(listOf(1 to 60, 2 to 60, 3 to 20).map { (n, at) ->
            JSONObject().put("videoId", "dev9:1:$n").put("metaId", "dev9").put("type", "series").put("name", "Show").put("positionMs", at * MIN).put("durationMs", 60 * MIN).put("updatedAt", now - (4 - n) * HOUR)
        }).toString())
        val history = app.kinostash.android.data.WatchHistory(p); val account = StremioAccount(p).also { it.useSignIn("key", "me@example.com") }
        val watch = app.kinostash.android.data.WatchSync(p, history, account, { type, id, _ -> Core.addons.meta(type, id)?.videos })
        runBlocking { app.kinostash.android.data.StremioSync(p, account, app.kinostash.android.data.Library(p), watch, history, Core.appScope).syncNow() }
        assertEquals(setOf(1, 2), seenThere("dev9")); assertEquals(3 to 20L, placeThere("dev9"))
    }

    /** Older versions told the account about files that only this computer has. */
    @Test fun whatNeverBelongedThereIsTakenBack() {
        val id = "file:C:\\Films\\secret.mkv"
        store[id] = JSONObject().put("_id", id).put("type", "movie").put("name", "secret").put("removed", true).put("temp", true).put("_mtime", Instant.ofEpochMilli(now - HOUR).toString())
            .put("state", JSONObject().put("video_id", id).put("timeOffset", 20 * MIN).put("duration", 60 * MIN).put("lastWatched", Instant.ofEpochMilli(now - HOUR).toString()))
        sync()
        val o = store[id]!!
        assertEquals("", o.getString("name")); assertEquals("not under Continue watching on a TV", 0L, o.getJSONObject("state").getLong("timeOffset")); assertTrue(o.getBoolean("removed") && !o.getBoolean("temp"))
        assertFalse("and nothing of it arrives here", Core.history.entries.value.any { it.metaId == id })
    }

    /** A TV that's set to the wrong time says it was watched hours from now: that mustn't count for good. */
    @Test fun aClockThatWasWrong() {
        elsewhere("dev10", setOf(1), 2, 30, -5.0); sync()
        assertEquals(2 to 30L, placeHere("dev10"))
        assertTrue("the account has a time that makes sense again", Instant.parse(store["dev10"]!!.getJSONObject("state").getString("lastWatched")).toEpochMilli() <= System.currentTimeMillis() + 5_000)
        Core.history.update(WatchEntry("dev10:1:2", "dev10", "series", "Show dev10", null, "S1E2", 50 * MIN, 60 * MIN, System.currentTimeMillis() + 10_000), force = true); sync()
        assertEquals(2 to 50L, placeThere("dev10"))
    }

    @Test fun whatWasWatchedBeforeSigningInGoesToTheAccountToo() {
        Core.account.logout()
        here("dev7", 1, 60, 30.0); here("dev7", 2, 15, 29.0)
        Core.account.useSignIn("key", "me@example.com")
        runBlocking { Core.stremioSync.syncNow(full = true) }
        assertEquals(setOf(1), seenThere("dev7")); assertEquals(2 to 15L, placeThere("dev7"))
    }
}
