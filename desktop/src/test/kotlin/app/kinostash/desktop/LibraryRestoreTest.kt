package app.kinostash.desktop

import app.kinostash.android.data.Library
import app.kinostash.android.data.LibraryItem
import org.junit.Assert.assertEquals
import org.junit.Test

class LibraryRestoreTest {
    @Test fun undoPutsTitleBackInPlaceAndInItsCategories() {
        val lib = Library(TestPlatform("librestore"))
        val a = LibraryItem("tt1", "movie", "A", null, 100)
        val b = LibraryItem("tt2", "movie", "B", null, 200)
        val c = LibraryItem("tt3", "movie", "C", null, 300)
        listOf(a, b, c).forEach(lib::add)
        lib.createCategory("Favourites")
        lib.setCategories(b, setOf("Favourites"))
        val cats = lib.categoriesOf("tt2")
        lib.remove("tt2")
        assertEquals(emptySet<String>(), lib.categoriesOf("tt2"))

        lib.restore(b, cats)
        assertEquals(listOf("tt3", "tt2", "tt1"), lib.items.value.map { it.id })
        assertEquals(setOf("Favourites"), lib.categoriesOf("tt2"))
        lib.restore(b, cats) // twice is harmless
        assertEquals(3, lib.items.value.size)
    }
}
