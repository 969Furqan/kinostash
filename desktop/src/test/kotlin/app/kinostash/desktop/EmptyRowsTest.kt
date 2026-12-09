package app.kinostash.desktop

import app.kinostash.android.ui.HomeRows
import org.junit.Assert.assertEquals
import org.junit.Test

class EmptyRowsTest {
    private fun row(k: String) = HomeRows.Row("t-$k", HomeRows.Kind.CATALOG, "movie", k, "x")

    @Test fun emptyRowsLeaveHomeUntilRetryOrRefresh() {
        val rows = listOf(row("a"), row("b"), row("c"))
        HomeRows.markEmpty("", "t-b", now = 1_000)
        assertEquals(listOf("t-a", "t-c"), HomeRows.shown(rows, "", now = 2_000).map { it.key })
        // Only on that tab.
        assertEquals(3, HomeRows.shown(rows, "movie", now = 2_000).size)
        // Asked again after a while.
        assertEquals(3, HomeRows.shown(rows, "", now = 1_000 + 10 * 60_000).size)
        HomeRows.markFilled("", "t-b")
        assertEquals(3, HomeRows.shown(rows, "", now = 2_000).size)
    }
}
