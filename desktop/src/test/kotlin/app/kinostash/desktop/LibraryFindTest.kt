package app.kinostash.desktop

import app.kinostash.android.data.LibraryFind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryFindTest {
    @Test fun accentsAndCaseIgnored() {
        assertTrue(LibraryFind.matches("Amélie", "amelie"))
        assertTrue(LibraryFind.matches("PÓKEMON", "pokemon"))
    }

    @Test fun everyWordMustStartATitleWord() {
        assertTrue(LibraryFind.matches("Spider-Man: Across the Spider-Verse", "spider verse"))
        assertTrue(LibraryFind.matches("The Dark Knight", "dark kni"))
        assertFalse(LibraryFind.matches("The Dark Knight", "dark nite"))
        assertFalse(LibraryFind.matches("Lobby", "bb"))
    }

    @Test fun longerWordsMatchInside() {
        assertTrue(LibraryFind.matches("Spiderverse", "verse"))
        assertFalse(LibraryFind.matches("Spiderverse", "ve"))
    }

    @Test fun blankQueryKeepsAll() {
        val l = listOf("A", "B")
        assertEquals(l, LibraryFind.filter(l, "  ") { it })
        assertEquals(listOf("B"), LibraryFind.filter(l, "b") { it })
    }
}
