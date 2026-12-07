package app.kinostash.desktop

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
}
