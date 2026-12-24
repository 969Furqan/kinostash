package app.kinostash.desktop

import app.kinostash.android.data.StremioSync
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
        val acct = app.kinostash.android.Core.account
        val objs = listOf(
            JSONObject("""{"_id":"tt1","type":"movie","name":"A","removed":false,"temp":false}"""),
            JSONObject("""{"_id":"tt2","type":"series","name":"B","removed":true,"temp":false}"""),
            JSONObject("""{"_id":"tt3","type":"movie","name":"C","removed":true,"temp":true}"""),
        )
        val (items, removed) = acct.snapshotOf(objs)
        assertEquals(listOf("tt1"), items.map { it.id })
        assertEquals("also one that was taken out and watched some more since", setOf("tt2", "tt3"), removed)
    }
}
