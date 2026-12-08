package app.kinostash.desktop

import app.kinostash.android.data.LibraryItem
import app.kinostash.android.data.LibraryPick
import app.kinostash.android.data.WatchState
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull

class LibraryPickTest {
    private fun li(id: String) = LibraryItem(id, "movie", id, null, 0)
    private fun ws(w: Boolean) = WatchState(watched = w, started = w, label = null, progress = null)

    @Test fun skipsWatchedAndTheLastPick() {
        val items = listOf(li("a"), li("b"), li("c"))
        val watch = mapOf("a" to ws(true))
        repeat(20) { assertEquals("c", LibraryPick.pick(items, watch, last = "b", random = kotlin.random.Random(it))?.id) }
    }

    @Test fun onlyOneLeftRepeatsAndNoneLeftIsNull() {
        assertEquals("b", LibraryPick.pick(listOf(li("a"), li("b")), mapOf("a" to ws(true)), last = "b")?.id)
        assertNull(LibraryPick.pick(listOf(li("a")), mapOf("a" to ws(true)), last = null))
    }
}
