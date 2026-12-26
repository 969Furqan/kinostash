package app.kinostash.android

import app.kinostash.android.data.StreamItem
import app.kinostash.android.player.PlayRequest
import app.kinostash.android.server.ServerUrls
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** The loading ring and what it says are there while the film waits, and only then. */
class PlayerRingTest : PlayerRig() {
    private val hash = "cc".repeat(20)
    /** The film comes in, and the streaming server says how it's going, once these are open. */
    private val film = CountDownLatch(1); private val said = CountDownLatch(1)
    private val asked = AtomicInteger()

    @After fun tearDown() { film.countDown(); said.countDown(); ServerUrls.base = ServerUrls.BASE_URL }

    override fun answer(path: String): MockResponse? = when {
        "/stats.json" in path -> { asked.incrementAndGet(); said.await(20, TimeUnit.SECONDS); reply("""{"peers":47,"downloadSpeed":1048576}""") }
        path.startsWith("/torrents/$hash/") && !path.endsWith("/remove") && !path.endsWith("/create") -> { film.await(20, TimeUnit.SECONDS); null }
        else -> reply("{}")
    } ?: video("own-subtitles.mkv", range)
    @Volatile private var range: String? = null

    @Test fun aLateAnswerDoesntBringItBack() {
        Core.server = FakeServer(); ServerUrls.base = "$base/torrents"
        hand(PlayRequest(StreamItem("Test", "A 1080p", "👤 47", hash, 0, null, emptyList(), null), "Film", "movie", title, title, "Film", null, null)); open(null)
        until("the streaming server is asked how it's going") { asked.get() > 0 }
        assertTrue(player.isBuffering.value)
        film.countDown()
        until("it plays") { player.isPlaying.value }
        assertEquals(null, player.status.value)
        // Its answer comes now that the film plays.
        said.countDown(); pass(3_000)
        assertTrue("it plays", player.isPlaying.value); assertFalse(player.isBuffering.value)
        assertEquals("nothing to say any more", null, player.status.value)
    }
}
