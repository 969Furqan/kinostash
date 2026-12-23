package app.kinostash.android

import app.kinostash.android.data.StreamItem
import app.kinostash.android.player.PlayRequest
import app.kinostash.android.player.PlaybackRecovery
import app.kinostash.android.server.ServerUrls
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/** A torrent that nobody sends: the next copy gets ready after some seconds, and plays. */
class PlayerSlowStartTest : PlayerRig() {
    private val addons = FakeAddons()
    private val asked = CopyOnWriteArrayList<String>()
    private val nobody = "aa".repeat(20); private val everybody = "bb".repeat(20)

    @After fun tearDown() { ServerUrls.base = ServerUrls.BASE_URL; addons.close() }

    override fun answer(path: String): MockResponse? {
        if (path.startsWith("/silent/")) return MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE).also { asked += path }
        if (!path.startsWith("/torrents/")) return null
        asked += path.removePrefix("/torrents/")
        return when {
            "/stats.json" in path -> reply(if (nobody in path) """{"peers":0,"downloadSpeed":0}""" else """{"peers":9,"downloadSpeed":900000}""")
            path.endsWith("/remove") -> reply("{}")
            nobody in path -> MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
            else -> null
        }
    }
    override fun film(file: String, range: String?) = video(file, range)

    /** A link whose host never answers: it's asked again itself, and then the next one plays. */
    @Test fun aSilentLink() {
        addons.streams("Test").answer("/stream/movie/$title.json", """{"streams":[{"name":"Silent 1080p","title":"x","url":"$base/silent/a.mkv"},{"name":"Everybody 1080p","title":"x","url":"$base/video/own-subtitles.mkv"}]}""")
        addons.install()
        hand(PlayRequest(StreamItem("Test", "Silent 1080p", "x", null, null, "$base/silent/a.mkv", emptyList(), null), "Film", "movie", title, title, "Film", null, null)); open(null)
        val start = System.currentTimeMillis()
        while (!(player.source.value?.name == "Everybody 1080p" && player.isPlaying.value)) { assertTrue("Never (${player.status.value}, ${player.error.value}, ${player.source.value?.name})", System.currentTimeMillis() - start < 25_000); pass(100) }
        println("plays after ${System.currentTimeMillis() - start} ms")
        assertTrue("the player and the question: $asked", asked.count { it.startsWith("/silent/") } >= 2)
        assertTrue(player.status.value != PlaybackRecovery.ALONGSIDE_NOTE)
    }

    @Test fun theNextOnePlays() {
        Core.server = FakeServer(); ServerUrls.base = "$base/torrents"
        // (The second one is a link: the same rules, and it plays in this rig.)
        addons.streams("Test").answer("/stream/movie/$title.json", """{"streams":[{"name":"Nobody 1080p","title":"👤 6","infoHash":"$nobody","fileIdx":0},{"name":"Everybody 1080p","title":"x","url":"$base/video/own-subtitles.mkv"}]}""")
        addons.install()
        hand(PlayRequest(StreamItem("Test", "Nobody 1080p", "👤 6", nobody, 0, null, emptyList(), null), "Film", "movie", title, title, "Film", null, null)); open(null)
        val start = System.currentTimeMillis()
        fun wait(what: String, ok: () -> Boolean) { while (!ok()) { assertTrue("Never: $what (${player.status.value}, ${player.error.value}, ${player.source.value?.name})", System.currentTimeMillis() - start < 40_000); pass(50) } }
        wait("it says what it's doing") { player.status.value == PlaybackRecovery.ALONGSIDE_NOTE || player.source.value?.name == "Everybody 1080p" }
        wait("the other one plays") { player.source.value?.name == "Everybody 1080p" && player.isPlaying.value }
        println("plays after ${System.currentTimeMillis() - start} ms")
        wait("the first is let go") { "$nobody/remove" in asked }
        assertEquals(1, asked.count { it.endsWith("/remove") })
    }
}
