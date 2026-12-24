package app.kinostash.desktop

import app.kinostash.android.data.StremioAccount
import app.kinostash.android.data.StremioSync
import app.kinostash.android.data.Video
import kotlinx.coroutines.cancel
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class StremioSyncTest {
    @Test fun onlyChangedAndNewItemsAreFetched() {
        val meta = mapOf("tt1" to 100L, "tt2" to 200L, "tt3" to 300L)
        val known = mapOf("tt1" to 100L, "tt2" to 150L, "tt9" to 1L)
        assertEquals(setOf("tt2", "tt3"), StremioSync.changedIds(meta, known).toSet())
    }

    @Test fun firstSyncFetchesEverything() {
        assertEquals(3, StremioSync.changedIds(mapOf("a" to 1L, "b" to 2L, "c" to 3L), emptyMap()).size)
    }

    @Test fun snapshotSplitsLibraryRemovedAndWatchedOnly() {
        val acct = StremioAccount(TestPlatform("snap"))
        val objs = listOf(
            JSONObject("""{"_id":"tt1","type":"movie","name":"A","removed":false,"temp":false}"""),
            JSONObject("""{"_id":"tt2","type":"series","name":"B","removed":true,"temp":false}"""),
            JSONObject("""{"_id":"tt3","type":"movie","name":"C","removed":true,"temp":true}"""),
        )
        val (items, removed) = acct.snapshotOf(objs)
        assertEquals(listOf("tt1"), items.map { it.id })
        assertEquals("also one that was taken out and watched some more since", setOf("tt2", "tt3"), removed)
    }

    private val list = (1..6).map { Video("s:$it", "Part $it", 1, it, "2025-01-01T00:00:00Z", null) }
    private fun shows(n: Int) = (1..n).map { "tt70$it" }
    private fun episodes(id: String) = list.map { it.copy(id = "$id:1:${it.episode}") }
    private fun seen(o: JSONObject) = app.kinostash.android.data.WatchedBitfield.decode(o.getJSONObject("state").getString("watched"), app.kinostash.android.data.WatchedBitfield.stremioOrder(episodes(o.getString("_id")))).orEmpty().map { it.substringAfterLast(':').toInt() }.toSet()
    private fun there(id: String, vararg watched: Int) = JSONObject().put("_id", id).put("type", "series").put("name", id).put("removed", false).put("temp", false).put("_ctime", "2026-01-01T00:00:00Z").put("_mtime", "2026-01-02T00:00:00Z")
        .put("state", JSONObject().put("watched", app.kinostash.android.data.WatchedBitfield.encode(watched.map { "$id:1:$it" }.toSet(), app.kinostash.android.data.WatchedBitfield.stremioOrder(episodes(id)))))

    /**
     * Somebody else signs in on this device while it's still getting to know the account of the one before, at any moment
     * of that. What's been watched here and what the new one has watched is all still there, on both sides.
     */
    @Test fun somebodyElseSignsInMeanwhile() {
        var most = 0
        for (after in 1..200) {
            val annas = shows(12).associateWith { there(it, 1, 2) }.toMutableMap(); val bos = shows(12).associateWith { there(it, 5) }.toMutableMap()
            val stores = java.util.concurrent.ConcurrentHashMap(mapOf("anna" to java.util.concurrent.ConcurrentHashMap(annas), "bo" to java.util.concurrent.ConcurrentHashMap(bos)))
            val p = TestPlatform("two$after"); val asked = java.util.concurrent.atomic.AtomicInteger(); val now = System.currentTimeMillis()
            lateinit var account: StremioAccount
            account = StremioAccount(p, standIn = { method, body ->
                if (asked.incrementAndGet() == after) account.useSignIn("bo", "bo@example.com")
                kotlinx.coroutines.yield()
                val store = stores.getValue(body.getString("authKey"))
                JSONObject().put("result", when (method) {
                    "datastoreMeta" -> org.json.JSONArray(store.values.map { org.json.JSONArray().put(it.getString("_id")).put(StremioAccount.timeIn(it, "_mtime")) })
                    "datastoreGet" -> org.json.JSONArray((if (body.optBoolean("all")) store.values.toList() else body.getJSONArray("ids").let { a -> (0 until a.length()).mapNotNull { store[a.getString(it)] } }).map { JSONObject(it.toString()) })
                    else -> body.getJSONArray("changes").let { ch -> for (i in 0 until ch.length()) ch.getJSONObject(i).let { store[it.getString("_id")] = JSONObject(it.toString()) }; JSONObject() }
                }) to now
            })
            val history = app.kinostash.android.data.WatchHistory(p); val library = app.kinostash.android.data.Library(p)
            history.setWatched(shows(12).flatMap { id -> listOf(1, 2, 3).map { n -> app.kinostash.android.data.WatchEntry("$id:1:$n", id, "series", id, null, null, 1, 1, now) } }, true)
            val watch = app.kinostash.android.data.WatchSync(p, history, account, { _, id, _ -> kotlinx.coroutines.yield(); episodes(id) })
            val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
            val sync = app.kinostash.android.data.StremioSync(p, account, library, watch, history, scope)
            account.useSignIn("anna", "anna@example.com"); account.onAccountChanged = sync::reset; history.onChange = sync::watched
            kotlinx.coroutines.runBlocking { repeat(3) { sync.syncNow() }; if (account.email.value == "bo@example.com") repeat(2) { sync.syncNow() } }
            scope.cancel()
            if (asked.get() < after || account.email.value != "bo@example.com") break // it was over before that
            most = after
            for (id in shows(12)) {
                assertEquals("$id here, somebody else after $after requests", setOf(1, 2, 3, 5), (1..6).filter { history.isWatched("$id:1:$it") }.toSet())
                assertEquals("$id in the account, somebody else after $after requests", setOf(1, 2, 3, 5), seen(stores.getValue("bo").getValue(id)))
            }
        }
        org.junit.Assert.assertTrue("it was tried at $most moments", most >= 15)
    }
}
