package app.kinostash.desktop

import app.kinostash.android.downloads.DownloadFilter
import app.kinostash.android.downloads.DownloadItem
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
}

private val DOWNLOAD_TEMPLATE = DownloadItem("x", "T", "", null, "movie", "tt1", "tt1", "http://x", null, null, null)
