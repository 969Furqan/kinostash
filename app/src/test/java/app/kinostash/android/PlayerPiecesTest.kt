package app.kinostash.android

import app.kinostash.android.data.StreamItem
import app.kinostash.android.data.SubtitleItem
import android.os.SystemClock
import app.kinostash.android.player.PlayerActivity
import okhttp3.mockwebserver.MockResponse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Copies that come in pieces: a list (HLS, usually ".m3u8") that names them. Live channels are always like that. */
class PlayerPiecesTest : PlayerRig() {
    private val opened = SystemClock.elapsedRealtime()
    private val list = PlayerPiecesTest::class.java.getResourceAsStream("/player/film.m3u8")!!.use { it.readBytes().decodeToString() }

    /** What a channel's list says right now: its last four pieces of two seconds each. */
    private fun channel(): String {
        val on = ((SystemClock.elapsedRealtime() - opened) / 2_000).toInt() + 4
        return "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:2\n#EXT-X-MEDIA-SEQUENCE:${on - 4}\n#EXT-X-DISCONTINUITY-SEQUENCE:${on - 4}\n" +
            (on - 4 until on).joinToString("") { "#EXT-X-DISCONTINUITY\n#EXTINF:2.0,\npart${it % 4}.ts\n" }
    }

    override fun film(file: String, range: String?): MockResponse = when (file) {
        "watch" -> reply(list)
        "channel.m3u8" -> reply(channel())
        "a-file.m3u8" -> video("own-subtitles.mkv", range)
        "a-page.m3u8" -> reply("<html>Not here any more</html>")
        else -> video(file, range)
    }

    private fun plays() = until("that it plays") { player.isPlaying.value }
    private fun hasItsLength() = until("its length") { player.durationMs.longValue in 7_700..8_300 }

    @Test fun aFilmInPiecesPlays() {
        play("film.m3u8"); plays()
        hasItsLength()
        assertFalse(player.live.value)
        player.seekTo(5_000); until("that it's there") { player.positionMs.longValue in 5_000..7_000 && player.isPlaying.value }
        player.pause(); controller!!.pause().stop()
        assertTrue("its place is kept", Core.history.positionFor(title) in 5_000..8_000)
    }

    @Test fun itsAddressNeedntSaySo() {
        play("watch"); plays()
        hasItsLength()
    }

    @Test fun orItsAddressIsWrongAboutIt() {
        play("a-file.m3u8"); plays()
        assertNull(player.error.value)
    }

    @Test fun whatCantBePlayedIsSaid() {
        play("a-page.m3u8")
        until("what's wrong") { player.error.value != null }
        assertEquals("This file is damaged or isn't a video", player.error.value)
    }

    @Test fun aKindOfAddressNothingHereKnows() {
        play("film.ism/Manifest")
        until("what's wrong") { player.error.value != null }
        assertEquals("This file type isn't supported here", player.error.value)
    }

    @Test fun aChannelIsLive() {
        play("channel.m3u8"); plays()
        until("that it's live") { player.live.value }
        assertEquals("no length", 0, player.durationMs.longValue)
        pass(6_000)
        assertTrue(player.isPlaying.value); assertEquals(0, player.durationMs.longValue)
        // Paused for so long that what comes next is gone: it goes on with what's on now.
        player.pause(); pass(40_000); player.play(); plays()
        assertNull(player.error.value); assertTrue(player.live.value)
        controller!!.pause().stop()
        assertEquals("nothing to come back to", emptyList<String>(), Core.history.entries.value.filter { it.videoId == title }.map { it.name })
    }

    /** A site that hands out nothing without the right "Referer", and a subtitle that comes with the copy. */
    @Test fun aLinkThatWantsHeadersAndBringsItsSubtitles() {
        Core.settings.subtitleLanguage = "fr"
        val site = okhttp3.mockwebserver.MockWebServer().apply {
            dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                    val path = request.path.orEmpty()
                    if (path.endsWith(".srt")) return reply("1\n00:00:00,000 --> 00:01:00,000\nSOUS-TITRE\n")
                    if (request.getHeader("Referer") != "https://site.example/") return MockResponse().setResponseCode(403)
                    return video(path.substringAfterLast('/').substringBefore('?'), request.getHeader("Range"))
                }
            }
            start()
        }
        val at = site.url("").toString().trimEnd('/')
        for (file in listOf("spanish-only.mkv", "film.m3u8")) {
            val copy = StreamItem("Test", file, "", null, null, "$at/$file?t=1", emptyList(), null,
                headers = mapOf("Referer" to "https://site.example/"), subtitles = listOf(SubtitleItem("1", "$at/fr.srt", "fre")))
            hand(request(file, "$title$file").copy(stream = copy)); open(null)
            until("$file plays") { player.isPlaying.value && player.positionMs.longValue > 500 }
            until("its subtitles") { "SOUS-TITRE" in shown() }
            controller!!.pause().stop().destroy()
        }
        site.shutdown()
    }
}
