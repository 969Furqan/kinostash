package app.kinostash.desktop

import app.kinostash.android.server.ServerUrls
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URLDecoder

class ServerUrlsTest {
    private val hash = "C3DA9A3DC2CE14D0D4FC0E87D1B2023502F8DCD6"

    @Test fun streamsWithoutTrackersStillGetTrackersAndDht() {
        val s = ServerUrls.peerSources(hash, emptyList())
        assertTrue("dht:${hash.lowercase()}" in s)
        assertTrue(s.count { it.startsWith("tracker:") } >= 5)
    }

    @Test fun addonSourcesAreKeptAndNormalised() {
        val s = ServerUrls.peerSources(hash, listOf("tracker:udp://a.example:1/announce", "udp://b.example:2/announce", "dht:$hash", ""))
        assertEquals("tracker:udp://a.example:1/announce", s[0])
        assertEquals("tracker:udp://b.example:2/announce", s[1])
        assertEquals(s.distinct(), s)
        assertTrue(s.none { it.isBlank() })
    }

    @Test fun playUrlCarriesTheSources() {
        val url = ServerUrls.torrentUrl(hash, 2, emptyList())
        assertTrue(url.startsWith("${ServerUrls.BASE_URL}/$hash/2?"))
        val tr = url.substringAfter('?').split('&').filter { it.startsWith("tr=") }.map { URLDecoder.decode(it.removePrefix("tr="), "UTF-8") }
        assertEquals(ServerUrls.peerSources(hash, emptyList()), tr)
    }

    @Test fun createBodyHasPeerSearch() {
        val b = org.json.JSONObject(ServerUrls.createBody(hash, emptyList()))
        assertEquals(hash.lowercase(), b.getJSONObject("torrent").getString("infoHash"))
        assertTrue(b.getJSONObject("peerSearch").getJSONArray("sources").length() > 1)
        assertEquals(40, b.getJSONObject("peerSearch").getInt("min"))
        val dl = org.json.JSONObject(ServerUrls.createBody(hash, emptyList(), minPeers = 80, maxPeers = 400)).getJSONObject("peerSearch")
        assertEquals(80, dl.getInt("min")); assertEquals(400, dl.getInt("max"))
    }
}
