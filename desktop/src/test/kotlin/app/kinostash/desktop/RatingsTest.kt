package app.kinostash.desktop

import app.kinostash.android.data.ListImport
import app.kinostash.android.data.Ratings
import app.kinostash.android.ui.RatingTap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RatingsTest {
    @Test fun tapCyclesFullHalfClear() {
        assertEquals(8, RatingTap.next(null, 4))
        assertEquals(7, RatingTap.next(8, 4))
        assertNull(RatingTap.next(7, 4))
        assertEquals(4, RatingTap.next(7, 2))
        assertEquals(10, RatingTap.next(3, 5))
    }

    @Test fun labels() {
        assertNull(Ratings.label(null))
        assertEquals("★ 4", Ratings.label(8))
        assertEquals("★ 3.5", Ratings.label(7))
        assertEquals("★ 0.5", Ratings.label(1))
    }

    @Test fun importReadsImdbRatingsExport() {
        val csv = "Const,Your Rating,Date Rated,Title,Original Title,URL,Title Type,IMDb Rating\n" +
            "tt0111161,10,2024-01-01,The Shawshank Redemption,,https://www.imdb.com/title/tt0111161/,Movie,9.3\n" +
            "tt0903747,9,2024-01-02,Breaking Bad,,https://www.imdb.com/title/tt0903747/,TV Series,9.5\n" +
            "tt0959621,8,2024-01-03,Pilot,,https://www.imdb.com/title/tt0959621/,TV Episode,8.2\n"
        val r = ListImport.parse(csv)
        assertEquals(listOf("tt0111161", "tt0903747"), r.items.map { it.id })
        assertEquals(mapOf("tt0111161" to 10, "tt0903747" to 9), r.ratings)
    }

    @Test fun listWithoutRatingsHasNone() {
        val r = ListImport.parse("Const,Title,Title Type,IMDb Rating\ntt0111161,X,Movie,9.3\n")
        assertEquals(emptyMap<String, Int>(), r.ratings)
    }

    @Test fun exportRoundTripsRatings() {
        val items = listOf(
            app.kinostash.android.data.LibraryItem("tt0111161", "movie", "A, B", null, 2),
            app.kinostash.android.data.LibraryItem("tt0903747", "series", "C", null, 1),
        )
        val csv = ListImport.export(items, mapOf("tt0111161" to 7))
        val back = ListImport.parse(csv)
        assertEquals(mapOf("tt0111161" to 7), back.ratings)
        assertEquals(listOf("A, B", "C"), back.items.map { it.name })
    }
}
