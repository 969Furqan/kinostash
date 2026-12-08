package app.kinostash.desktop

import app.kinostash.android.ui.ShareTitle
import org.junit.Test
import org.junit.Assert.assertEquals

class ShareTitleTest {
    @Test fun imdbKitsuAndOther() {
        assertEquals("Inception (2010)\nhttps://www.imdb.com/title/tt1375666/", ShareTitle.text("Inception", "2010", "tt1375666"))
        assertEquals("https://www.imdb.com/title/tt0903747/", ShareTitle.link("tt0903747:1:2"))
        assertEquals("Frieren\nhttps://kitsu.app/anime/46474", ShareTitle.text("Frieren", null, "kitsu:46474"))
        assertEquals("Local thing (2024)", ShareTitle.text("Local thing", "2024", "local:abc"))
    }
}
