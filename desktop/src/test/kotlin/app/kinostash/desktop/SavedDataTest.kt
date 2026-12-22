package app.kinostash.desktop

import app.kinostash.android.data.LastStreams
import app.kinostash.android.data.Library
import app.kinostash.android.data.LibraryItem
import app.kinostash.android.data.Ratings
import app.kinostash.android.data.SearchHistory
import app.kinostash.android.data.WatchEntry
import app.kinostash.android.data.WatchHistory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** What you've saved (history, library, lists, ratings) survives a damaged entry or a damaged file. */
class SavedDataTest {
    private fun entry(id: String) = WatchEntry(id, id, "movie", id, null, null, 6_000_000, 6_000_000, 5)

    @Test fun oneDamagedEntryKeepsTheRestOfTheHistory() {
        val p = TestPlatform("history")
        File(p.filesDir, "watch_history.json").writeText(
            """[{"videoId":"tt1","metaId":"tt1","type":"movie","name":"One","positionMs":1,"durationMs":1,"updatedAt":1},
               {"videoId":"tt2","metaId":"tt2","type":"movie"}, null, 7,
               {"videoId":"tt3","metaId":"tt3","type":"movie","name":"Three","positionMs":1,"durationMs":1,"updatedAt":2}]""",
        )
        assertEquals(setOf("tt1", "tt3"), WatchHistory(p).entries.value.map { it.videoId }.toSet())
    }

    @Test fun oneDamagedEntryKeepsTheRestOfTheLibrary() {
        val p = TestPlatform("library")
        File(p.filesDir, "library.json").writeText("""[{"id":"tt1","type":"movie","name":"One","addedAt":1},{"id":"tt2"},null,{"id":"tt3","type":"series","name":"Three","addedAt":2}]""")
        File(p.filesDir, "library_categories.json").writeText("""{"Anime":["tt1",null,5,"tt3"],"Broken":7,"Later":["tt3"]}""")
        File(p.filesDir, "search_history.json").writeText("""["dune",null,{"a":1},"arcane"]""")
        File(p.filesDir, "last_streams.json").writeText("""{"tt1":"abc","tt2":null,"tt3":"def"}""")
        val lib = Library(p)
        assertEquals(listOf("tt1", "tt3"), lib.items.value.map { it.id })
        assertTrue(lib.categories.value["Anime"].orEmpty().containsAll(setOf("tt1", "tt3")))
        assertEquals(setOf("tt3"), lib.categories.value["Later"])
        assertTrue(SearchHistory(p).items.value.containsAll(listOf("dune", "arcane")))
        assertEquals("def", LastStreams(p).byVideo.value["tt3"])
    }

    @Test fun anUnreadableFileIsKeptNotOverwritten() {
        val p = TestPlatform("unreadable")
        for (name in listOf("library.json", "library_categories.json", "watch_history.json", "ratings.json")) File(p.filesDir, name).writeText("""[{"id":"tt1", half of a file from $name""")
        Library(p).apply { add(LibraryItem("tt9", "movie", "Nine", null, 1)); createCategory("New") }
        WatchHistory(p).update(entry("tt9"), force = true)
        Ratings(p).set("tt9", 8)
        for (name in listOf("library.json", "library_categories.json", "watch_history.json", "ratings.json"))
            assertTrue("$name was lost", File(p.filesDir, "$name.unreadable").let { it.isFile && name in it.readText() })
    }

    @Test fun anUnreadableFileFallsBackToItsLastGoodCopy() {
        val p = TestPlatform("copy")
        Library(p).add(LibraryItem("tt1", "movie", "One", null, 1))
        Library(p) // the next time it opens, a copy is kept
        val copy = File(p.filesDir, "library.json.good")
        for (i in 0 until 100) if (copy.isFile) break else Thread.sleep(50)
        Library(p).add(LibraryItem("tt2", "movie", "Two", null, 2))
        File(p.filesDir, "library.json").writeBytes(ByteArray(300)) // all zeros, as a power cut can leave a file
        val lib = Library(p)
        assertEquals(listOf("tt1"), lib.items.value.map { it.id })
        lib.add(LibraryItem("tt3", "movie", "Three", null, 3))
        assertEquals(setOf("tt1", "tt3"), Library(p).items.value.map { it.id }.toSet())
    }

    /** A library emptied on purpose stays empty: the copy is only for files that can't be read. */
    @Test fun anEmptyListStaysEmpty() {
        val p = TestPlatform("empty")
        Library(p).add(LibraryItem("tt1", "movie", "One", null, 1))
        Library(p).remove("tt1")
        assertTrue(Library(p).items.value.isEmpty())
        assertTrue(WatchHistory(p).entries.value.isEmpty()) // never saved
        assertTrue(!File(p.filesDir, "watch_history.json.unreadable").exists())
    }
}
