package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.data.StreamItem
import app.kinostash.android.player.PlayRequest
import app.kinostash.android.player.SkipSegment
import app.kinostash.android.player.SkipSession
import app.kinostash.android.player.TrackMemory
import app.kinostash.android.player.UpNext
import app.kinostash.android.player.pressedNext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class PlayRequestTest {
    @Before fun setUp() = Core.init(TestPlatform("request"))

    private val torrent = StreamItem("Torrentio", "1080p", "👤 5", "0123456789abcdef0123456789abcdef01234567", 3, null, listOf("udp://t:1"), "e1.mkv")
    private val episode = PlayRequest(torrent, "Show · S1E1 “Pilot”", "series", "tt1", "tt1:1:1", "Show", "https://x/p.jpg", "S1E1 · Pilot")

    /** Android closed the app while you were away: what was playing comes back as it was. */
    @Test fun survivesBeingWrittenDown() {
        fun again(r: PlayRequest) = PlayRequest.fromJson(JSONObject(r.toJson().toString()))
        assertEquals(episode, again(episode))
        val downloaded = PlayRequest(null, "Film", "movie", "tt2", "tt2", "Film", null, null, filePath = "/data/Film é.mkv", downloadId = "d1")
        assertEquals(downloaded, again(downloaded))
        assertNull(again(downloaded).stream)
    }

    @Test fun nextOnHeadphones() {
        val scope = CoroutineScope(Dispatchers.Default)
        val done = mutableListOf<String>()
        val up = UpNext(episode, scope); val skip = SkipSession("tt1", "tt1:1:1", scope)
        skip.segments.value = listOf(SkipSegment(SkipSegment.Kind.INTRO, 60_000, 90_000))
        fun next(at: Long) { done.clear(); pressedNext(up, skip, at, 1_500_000, { done += "to $it" }, { done += "forward" }) }
        next(30_000); assertEquals(listOf("forward"), done)
        next(65_000); assertEquals("past the intro", listOf("to 90000"), done)
        up.countdown.value = 7
        next(1_480_000); assertEquals("the next episode is offered: not a jump", emptyList<String>(), done)
    }

    @Test fun thePictureFitsAsYouLeftItForEachShow() {
        assertNull(TrackMemory.fit("fit1"))
        TrackMemory.rememberFit("fit1", TrackMemory.CROP)
        assertEquals(TrackMemory.CROP, TrackMemory.fit("fit1")); assertNull(TrackMemory.fit("fit2"))
        TrackMemory.rememberFit("fit1", TrackMemory.STRETCH); assertEquals(TrackMemory.STRETCH, TrackMemory.fit("fit1"))
        TrackMemory.rememberFit("fit1", null); assertNull(TrackMemory.fit("fit1"))
        TrackMemory.rememberFit("fit1", TrackMemory.CROP); TrackMemory.forgetAll(); assertNull(TrackMemory.fit("fit1"))
    }
}
