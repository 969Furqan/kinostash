package app.kinostash.desktop

import app.kinostash.android.data.AddonRepository.SearchSection
import app.kinostash.android.data.MetaPreview
import app.kinostash.android.data.SearchDedupe
import org.junit.Test
import org.junit.Assert.assertEquals

class SearchDedupeTest {
    private fun m(id: String, name: String, year: String? = null) = MetaPreview(id, "series", name, null, year)
    private fun sec(key: String, title: String, vararg items: MetaPreview) = SearchSection(key, title, items.toList())

    @Test fun sameAddonCatalogsCollapseIntoOneSection() {
        val a = m("kitsu:1", "Captain Tsubasa", "1983"); val b = m("kitsu:2", "Wicked City", "1987")
        val out = SearchDedupe.apply(listOf(
            sec("nami|series|trending", "Kitsu: Trending · Series · Nami", a, b),
            sec("nami|series|popular", "Kitsu: Popular · Series · Nami", a, b),
            sec("nami|series|top", "Kitsu: Top Rated · Series · Nami", b, a),
        ))
        assertEquals(1, out.size)
        assertEquals("Series · Nami", out[0].title)
        assertEquals(listOf(a, b), out[0].items)
    }

    @Test fun laterSectionsKeepOnlyNewTitles() {
        val out = SearchDedupe.apply(listOf(
            sec("cine|movie|top", "Popular · Movie · Cinemeta", m("tt1", "Wicked", "2024")),
            // Same film under another id scheme, plus one new one.
            sec("other|movie|x", "Search · Movie · Other", m("x:9", "Wicked!", "2024-11-22"), m("x:10", "Wicker Man", "1973")),
        ))
        assertEquals(2, out.size)
        assertEquals("Movie · Cinemeta", out[0].title)
        assertEquals(listOf("x:10"), out[1].items.map { it.id })
        assertEquals("Movie · Other", out[1].title)
    }

    @Test fun severalCatalogsOfOneAddonKeepTheirNames() {
        val out = SearchDedupe.apply(listOf(
            sec("a|movie|new", "New · Movies · A", m("tt1", "One", "2020")),
            sec("a|movie|top", "Top · Movies · A", m("tt2", "Two", "2021")),
        ))
        assertEquals(listOf("New · Movies · A", "Top · Movies · A"), out.map { it.title })
    }
}
