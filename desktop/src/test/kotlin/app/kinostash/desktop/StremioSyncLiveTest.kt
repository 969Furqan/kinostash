package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.data.LibraryItem
import app.kinostash.android.data.StremioAccount
import app.kinostash.android.data.WatchEntry
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Sync against a stand-in for Stremio's API: blips and failures never cost the account anything. */
class StremioSyncLiveTest {
    companion object {
        lateinit var server: HttpServer
        val store = ConcurrentHashMap<String, JSONObject>()
        /** The next this many datastoreGet calls fail (a network blip). */
        val failGets = AtomicInteger()
        val puts = AtomicInteger()

        @BeforeClass @JvmStatic fun start() {
            server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
            server.createContext("/api/") { ex ->
                val method = ex.requestURI.path.substringAfterLast('/')
                val body = JSONObject(ex.requestBody.readBytes().toString(Charsets.UTF_8))
                val (code, out) = when (method) {
                    "datastoreGet" -> if (failGets.getAndDecrement() > 0) 500 to "{}" else {
                        val ids = body.optJSONArray("ids")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
                        val list = if (body.optBoolean("all")) store.values.toList() else ids.mapNotNull { store[it] }
                        200 to JSONObject().put("result", JSONArray(list)).toString()
                    }
                    "datastorePut" -> {
                        puts.incrementAndGet()
                        val ch = body.getJSONArray("changes")
                        for (i in 0 until ch.length()) ch.getJSONObject(i).let { store[it.getString("_id")] = it }
                        200 to JSONObject().put("result", JSONObject().put("success", true)).toString()
                    }
                    "datastoreMeta" -> 200 to JSONObject().put("result", JSONArray(store.values.map { JSONArray().put(it.getString("_id")).put(it.optString("_mtime")) })).toString()
                    else -> 200 to JSONObject().put("result", JSONObject()).toString()
                }
                val b = out.toByteArray(); ex.sendResponseHeaders(code, b.size.toLong()); ex.responseBody.use { it.write(b) }
            }
            server.start()
            StremioAccount.API = "http://127.0.0.1:${server.address.port}/api"
            runCatching { Core.init(TestPlatform("syncLive")) }
            Core.account.useSignIn("key", "me@example.com")
        }

        @AfterClass @JvmStatic fun stop() { server.stop(0); StremioAccount.API = "https://api.strem.io/api" }

        fun movie(id: String, watched: Boolean, mtime: String) = JSONObject().put("_id", id).put("type", "movie").put("name", id).put("removed", false).put("temp", false)
            .put("_mtime", mtime).put("state", JSONObject().put("timesWatched", if (watched) 1 else 0).put("flaggedWatched", if (watched) 1 else 0).put("timeOffset", 0))
    }

    @Test fun aBlipNeverOverwritesTheAccountsTitle() = runBlocking {
        store["tt100"] = movie("tt100", true, "2026-01-01T00:00:00Z").put("name", "Kept")
        Core.history.update(WatchEntry("tt100", "tt100", "movie", "Kept", null, null, 6_000_000, 6_000_000, 1), force = true, notify = false)
        failGets.set(1)
        val before = puts.get()
        runCatching { Core.watchSync.push("tt100") }
        assertEquals("nothing written while Stremio couldn't be asked", before, puts.get())
        assertEquals("Kept", store["tt100"]!!.getString("name"))
        assertFalse(store["tt100"]!!.optBoolean("removed"))
    }

    @Test fun aMovieUnmarkedOnStremioArrivesHere() = runBlocking {
        store["tt200"] = movie("tt200", true, "2026-01-01T00:00:00Z")
        Core.stremioSync.syncNow(full = true)
        assertTrue(Core.history.isWatched("tt200"))
        store["tt200"] = movie("tt200", false, "2026-06-01T00:00:00Z")
        Core.stremioSync.syncNow()
        assertFalse("unmarked there, unmarked here", Core.history.isWatched("tt200"))
    }

    @Test fun oneFailingItemDoesntStopTheSync() = runBlocking {
        // A library add that can't be sent (Stremio refuses it) stays queued; changes there still arrive.
        failGets.set(1)
        Core.library.add(LibraryItem("tt300", "movie", "Queued", null, 1))
        Thread.sleep(500)
        store["tt301"] = movie("tt301", true, "2026-07-01T00:00:00Z")
        Core.stremioSync.syncNow()
        assertTrue(Core.history.isWatched("tt301"))
        // …and the queued add goes with a later sync.
        Core.stremioSync.syncNow()
        assertTrue(store.containsKey("tt300"))
    }
}
