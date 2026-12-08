package app.kinostash.desktop

import app.kinostash.android.data.CatalogPick
import app.kinostash.android.data.MetaPreview
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogPickTest {
    private fun m(id: String, rating: String?, type: String = "movie") =
        MetaPreview(id = id, type = type, name = id, poster = null, releaseInfo = null, imdbRating = rating)

    @Test fun skipsWatchedMoviesAndTheLastPick() {
        val items = listOf(m("a", "8"), m("b", "8"), m("c", "8"))
        repeat(50) { assertEquals("c", CatalogPick.pick(items, setOf("a"), last = "b")?.id) }
    }

    @Test fun prefersWellRatedWhenThereAreEnough() {
        val items = (1..5).map { m("good$it", "7.5") } + (1..20).map { m("meh$it", "4.0") }
        repeat(50) { assertTrue(CatalogPick.pick(items, emptySet(), null)!!.id.startsWith("good")) }
    }

    @Test fun nothingLeft() {
        assertNull(CatalogPick.pick(listOf(m("a", "8")), setOf("a"), null))
    }
}
