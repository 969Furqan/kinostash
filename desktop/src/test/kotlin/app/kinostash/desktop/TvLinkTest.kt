package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.data.RelayRoom
import app.kinostash.android.data.TvLink
import app.kinostash.android.data.TvNowPlaying
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.player.PlayRequest
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Base64

/** Signing in a TV with a code, Play on TV and the remote, through a real relay (relay/server.mjs). */
class TvLinkTest {
    companion object {
        private var relay: Process? = null
        private const val PORT = 18801
        private val dataDir by lazy { Files.createTempDirectory("relay").toString() }

        fun runRelay() {
            relay = ProcessBuilder("node", "server.mjs").directory(File("../relay").canonicalFile)
                .apply { environment()["PORT"] = "$PORT"; environment()["DATA_DIR"] = dataDir }
                .redirectErrorStream(true).start()
            Thread.sleep(800)
        }

        @BeforeClass @JvmStatic fun startRelay() {
            val dir = File("../relay").canonicalFile
            val node = runCatching { ProcessBuilder("node", "--version").start().waitFor() == 0 }.getOrDefault(false)
            assumeTrue("needs Node and relay/node_modules", node && File(dir, "node_modules/ws").exists())
            runRelay()
            runCatching { Core.init(TestPlatform("tvlink")) } // (another test may have set Core up already)
            Core.settings.relayUrl = "http://127.0.0.1:$PORT"
            runCatching { OfflineDownloads.init() }
        }

        @AfterClass @JvmStatic fun stop() { relay?.destroy() }
    }

    private fun waitFor(ms: Long = 8_000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!cond()) { check(System.currentTimeMillis() < end) { "timed out" }; Thread.sleep(50) }
    }

    @Test fun codes() {
        repeat(20) { val c = TvLink.newCode(); assertEquals(8, c.length); assertEquals(c, TvLink.clean(TvLink.pretty(c).lowercase())) }
        assertEquals(null, TvLink.clean("ABC-123"))
        // The same code always opens the same room; different codes, different rooms.
        assertEquals(TvLink.pairingRoom("K7QP4XMA").first, TvLink.pairingRoom("K7QP4XMA").first)
        assertTrue(TvLink.pairingRoom("K7QP4XMA").first != TvLink.pairingRoom("K7QP4XMB").first)
    }

    @Test fun signInPlayAndRemote() = runBlocking {
        // The TV shows a code…
        TvLink.startTvPairing()
        waitFor { TvLink.tvPairing.value is TvLink.TvPairing.Waiting }
        val code = (TvLink.tvPairing.value as TvLink.TvPairing.Waiting).code
        Thread.sleep(500)
        // …a wrong code finds no TV…
        val wrong = runCatching { TvLink.signInTv("ZZZZZZZZ") }
        assertTrue(wrong.exceptionOrNull()?.message.orEmpty().contains("No TV"))
        // …and the phone types the right one.
        val msg = TvLink.signInTv(TvLink.pretty(code))
        assertTrue(msg, msg.contains("linked"))
        waitFor { TvLink.tvPairing.value is TvLink.TvPairing.Done }
        val tv = TvLink.links.value.single()

        // A stand-in for the TV app in the link's room: answers Play on TV and reports what's playing.
        val got = java.util.concurrent.LinkedBlockingQueue<JSONObject>()
        var fakeTv: RelayRoom? = null
        fakeTv = RelayRoom(tv.id, Base64.getUrlDecoder().decode(tv.key), tv.token, onMessage = { m ->
            got += m
            if (m.optString("type") == "play") fakeTv!!.message(JSONObject().put("type", "ack").put("ref", m.optString("ref")))
        })
        fakeTv.open()
        Thread.sleep(800)

        val req = PlayRequest(null, "Film", "movie", "tt1", "tt1", "Film", null, null)
        assertTrue(TvLink.playOnTv(tv, req, resumeMs = 60_000))
        val play = got.first { it.optString("type") == "play" }
        assertEquals("tt1", play.getJSONObject("req").getString("videoId"))
        assertEquals(60_000L, play.getLong("resume"))

        // The TV says what's on; the phone's remote sees it.
        fakeTv.message(JSONObject().put("type", "now").put("title", "Film").put("pos", 61_000).put("dur", 6_000_000).put("playing", true).put("next", false))
        waitFor { TvLink.nowPlaying.value[tv.id]?.positionMs == 61_000L }
        // Remote buttons arrive at the TV.
        TvLink.command(tv, "seek", 10_000)
        waitFor { got.any { it.optString("type") == "cmd" && it.optString("cmd") == "seek" && it.optLong("value") == 10_000L } }

        // A TV that doesn't answer (Kinostash closed) is reported as such.
        fakeTv.close()
        Thread.sleep(300)
        assertFalse(TvLink.playOnTv(tv, req.copy(videoId = "tt2")))
        TvLink.forget(tv)
        assertTrue(TvLink.links.value.isEmpty())
        Unit
    }

    @Test fun survivesTheRelayRestarting() = runBlocking {
        TvLink.startTvPairing()
        waitFor { TvLink.tvPairing.value is TvLink.TvPairing.Waiting }
        Thread.sleep(500)
        TvLink.signInTv((TvLink.tvPairing.value as TvLink.TvPairing.Waiting).code)
        val tv = TvLink.links.value.last()
        val got = java.util.concurrent.LinkedBlockingQueue<JSONObject>()
        var fakeTv: RelayRoom? = null
        fakeTv = RelayRoom(tv.id, Base64.getUrlDecoder().decode(tv.key), tv.token, onMessage = { m ->
            got += m
            if (m.optString("type") == "play") fakeTv!!.message(JSONObject().put("type", "ack").put("ref", m.optString("ref")))
        })
        fakeTv.open()
        Thread.sleep(800)
        // The relay goes away (a deploy, a crash) and comes back: both ends reconnect by themselves.
        relay!!.destroy(); relay!!.waitFor()
        Thread.sleep(1_500)
        runRelay()
        val req = PlayRequest(null, "Film", "movie", "tt9", "tt9", "Film", null, null)
        var ok = false
        val end = System.currentTimeMillis() + 40_000
        while (!ok && System.currentTimeMillis() < end) ok = TvLink.playOnTv(tv, req)
        assertTrue("Play on TV works again after the relay restarted", ok)
        fakeTv.close()
        TvLink.forget(tv)
    }
}
