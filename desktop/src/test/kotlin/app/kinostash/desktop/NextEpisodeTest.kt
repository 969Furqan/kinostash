package app.kinostash.desktop

import app.kinostash.android.arrives
import app.kinostash.android.data.MetaDetail
import app.kinostash.android.data.Video
import app.kinostash.android.ui.TitleActions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NextEpisodeTest {
    private fun v(s: Int, e: Int, released: String = "2020-01-01T00:00:00.000Z") = Video("tt1:$s:$e", "Ep $e", s, e, released, null)

    private fun meta(vararg videos: Video) = MetaDetail(
        id = "tt1", type = "series", name = "Show", poster = null, background = null, logo = null, description = null,
        releaseInfo = null, runtime = null, genres = emptyList(), imdbRating = null, videos = videos.toList(),
    )

    @Test fun nextInSeasonThenAcrossSeasonsSkippingSpecials() {
        val m = meta(v(2, 1), v(1, 2), v(0, 1), v(1, 1))
        assertEquals("tt1:1:2", TitleActions.nextEpisode(m, "tt1:1:1")?.id)
        assertEquals("tt1:2:1", TitleActions.nextEpisode(m, "tt1:1:2")?.id)
        assertNull(TitleActions.nextEpisode(m, "tt1:2:1"))
    }

    @Test fun unreleasedEpisodeIsNotOffered() {
        val m = meta(v(1, 1), v(1, 2, released = "2999-01-01T00:00:00.000Z"))
        assertNull(TitleActions.nextEpisode(m, "tt1:1:1"))
    }

    @Test fun smartDownloadsPickTheNextAiredEpisodes() {
        val m = meta(v(1, 1), v(1, 2), v(0, 1), v(1, 3), v(2, 1), v(2, 2, released = "2999-01-01T00:00:00.000Z"))
        val next = app.kinostash.android.downloads.SmartDownloads.nextEpisodes(m, "tt1:1:2", 3).map { it.id }
        assertEquals(listOf("tt1:1:3", "tt1:2:1"), next) // specials and unaired episodes left out
        assertEquals(emptyList<String>(), app.kinostash.android.downloads.SmartDownloads.nextEpisodes(m, "tt1:1:2", 0).map { it.id })
    }

    @Test fun finishHookFiresOnceAndNotForSyncedHistory() {
        val h = app.kinostash.android.data.WatchHistory(TestPlatform("smart-hook"))
        val fired = mutableListOf<String>()
        h.onFinished = { fired += it.videoId }
        fun e(id: String, pos: Long) = app.kinostash.android.data.WatchEntry(id, "tt1", "series", "Show", null, null, pos, 2_400_000, System.currentTimeMillis())
        h.arrives(e("tt1:1:1", 600_000))
        h.update(e("tt1:1:1", 2_390_000)) // watched to the end
        h.update(e("tt1:1:1", 2_395_000)) // still finished: no second call
        h.arrives(e("tt1:1:2", 2_399_000)) // synced: no call
        assertEquals(listOf("tt1:1:1"), fired)
    }
}
