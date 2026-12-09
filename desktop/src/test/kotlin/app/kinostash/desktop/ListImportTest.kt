package app.kinostash.desktop

import app.kinostash.android.data.ListImport
import org.junit.Assert.assertEquals
import org.junit.Test

class ListImportTest {
    @Test fun imdbExport() {
        val csv = "﻿Position,Const,Created,Modified,Description,Title,Original Title,URL,Title Type,IMDb Rating\r\n" +
            "1,tt0903747,2024-01-01,2024-01-01,,Breaking Bad,Breaking Bad,https://www.imdb.com/title/tt0903747/,TV Series,9.5\r\n" +
            "2,tt0111161,2024-01-02,2024-01-02,\"Hope, friendship\",\"The Shawshank Redemption\",x,https://www.imdb.com/title/tt0111161/,Movie,9.3\r\n" +
            "3,tt0959621,2024-01-03,2024-01-03,,Pilot,Pilot,https://www.imdb.com/title/tt0959621/,TV Episode,9.0\r\n" +
            "4,tt0111161,2024-01-04,2024-01-04,,Dupe,Dupe,x,Movie,9.3\r\n"
        val r = ListImport.parse(csv, now = 1000)
        assertEquals(listOf("tt0903747" to "series", "tt0111161" to "movie"), r.items.map { it.id to it.type })
        assertEquals("The Shawshank Redemption", r.items[1].name)
        assertEquals(1, r.skipped)
        assertEquals(listOf(1000L, 999L), r.items.map { it.addedAt })
    }

    @Test fun anyTextWithIds() {
        val r = ListImport.parse("my list\nhttps://www.imdb.com/title/tt1375666/\ntt0468569 dark knight\n")
        assertEquals(listOf("tt1375666", "tt0468569"), r.items.map { it.id })
    }

    @Test fun quotedLineBreaks() {
        assertEquals(listOf(listOf("a", "b\nc"), listOf("d", "e")), ListImport.csvRows("a,\"b\nc\"\nd,e"))
    }

    @Test fun exportReadsBack() {
        val items = listOf(
            app.kinostash.android.data.LibraryItem("tt0903747", "series", "Breaking Bad", null, 2),
            app.kinostash.android.data.LibraryItem("tt0111161", "movie", "Hope, \"Redemption\"", null, 1),
            app.kinostash.android.data.LibraryItem("kitsu:1", "series", "Not IMDb", null, 0),
        )
        val back = ListImport.parse(ListImport.export(items))
        assertEquals(listOf("tt0903747" to "series", "tt0111161" to "movie"), back.items.map { it.id to it.type })
        assertEquals("Hope, \"Redemption\"", back.items[1].name)
    }
}
