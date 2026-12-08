package app.kinostash.desktop

import app.kinostash.android.data.StreamItem
import app.kinostash.android.data.StreamLinks
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull

class StreamLinksTest {
    @Test fun magnetHasHashNameAndTrackersOnly() {
        val s = StreamItem("Torrentio", "1080p", "Movie.2010.1080p.mkv\n👤 50", "ABCDEF", 0, null,
            listOf("tracker:udp://t.example:80/announce", "dht:ABCDEF", "tracker:udp://t.example:80/announce"), null)
        assertEquals("magnet:?xt=urn:btih:abcdef&dn=Movie.2010.1080p.mkv&tr=udp%3A%2F%2Ft.example%3A80%2Fannounce", StreamLinks.magnet(s))
    }

    @Test fun directLinksCopyTheirUrl() {
        val s = StreamItem("Debrid", "1080p", "x", null, null, "https://cdn.example/v.mp4", emptyList(), null)
        assertNull(StreamLinks.magnet(s))
        assertEquals("https://cdn.example/v.mp4", StreamLinks.copyable(s))
    }
}
