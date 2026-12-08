package app.kinostash.desktop

import app.kinostash.android.downloads.DownloadFilter
import app.kinostash.android.downloads.DownloadItem
import app.kinostash.android.downloads.DownloadSort
import app.kinostash.android.downloads.DownloadStatus
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

class DownloadFilterTest {
    private fun g(vararg st: DownloadStatus): List<DownloadItem> = st.map { s -> DOWNLOAD_TEMPLATE.copy(id = s.name + Math.random(), status = s) }

    @Test fun chipsOnlyWhenTheyNarrowALongList() {
        assertTrue(DownloadFilter.available(listOf(g(DownloadStatus.COMPLETED), g(DownloadStatus.COMPLETED))).isEmpty())
        assertTrue(DownloadFilter.available(List(5) { g(DownloadStatus.COMPLETED) }).isEmpty())
        val mixed = listOf(g(DownloadStatus.COMPLETED), g(DownloadStatus.COMPLETED), g(DownloadStatus.DOWNLOADING), g(DownloadStatus.FAILED, DownloadStatus.COMPLETED))
        assertEquals(
            listOf(DownloadFilter.ALL to 4, DownloadFilter.ACTIVE to 1, DownloadFilter.READY to 3, DownloadFilter.PROBLEMS to 1),
            DownloadFilter.available(mixed),
        )
    }

    @Test fun sortOrders() {
        fun t(title: String, size: Long, at: Long, st: DownloadStatus = DownloadStatus.COMPLETED) =
            listOf(DOWNLOAD_TEMPLATE.copy(id = title, title = title, bytesTotal = size, addedAt = at, status = st))
        val a = t("The Abyss", 5, 1); val b = t("Brazil", 9, 3); val c = t("Cube", 1, 2, DownloadStatus.DOWNLOADING)
        val all = listOf(a, b, c)
        fun names(l: List<List<DownloadItem>>) = l.map { it.first().title }
        assertEquals(listOf("The Abyss", "Brazil", "Cube"), names(DownloadSort.NAME.sort(all)))
        assertEquals(listOf("Brazil", "The Abyss", "Cube"), names(DownloadSort.SIZE.sort(all)))
        assertEquals(listOf("Brazil", "Cube", "The Abyss"), names(DownloadSort.NEWEST.sort(all)))
        assertEquals(listOf("Cube", "Brazil", "The Abyss"), names(DownloadSort.SMART.sort(all)))
        val d = t("Dune", 3, 9, DownloadStatus.PAUSED); val e = t("Eden", 3, 8, DownloadStatus.FAILED)
        assertEquals(listOf("Cube", "Brazil", "The Abyss", "Dune", "Eden"), names(DownloadSort.SMART.sort(all + listOf(d, e))))
        assertEquals(DownloadSort.Section.UNFINISHED, DownloadSort.section(d))
        assertEquals(DownloadSort.Section.FAILED, DownloadSort.section(e))
    }
}

private val DOWNLOAD_TEMPLATE = DownloadItem("x", "T", "", null, "movie", "tt1", "tt1", "http://x", null, null, null)
