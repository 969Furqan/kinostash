package app.kinostash.desktop

import app.kinostash.android.ui.LibraryViewPrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LibraryViewPrefsTest {
    @Test fun savedChoiceKeptOnlyWhileStillOffered() {
        assertEquals("series", LibraryViewPrefs.stillValid("series", listOf("movie", "series")))
        assertNull(LibraryViewPrefs.stillValid("anime", listOf("movie", "series")))
        assertNull(LibraryViewPrefs.stillValid(null as String?, listOf("movie")))
    }
}
