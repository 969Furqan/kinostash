package app.kinostash.desktop

import app.kinostash.android.data.Debrid
import app.kinostash.android.data.DebridService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

class DebridTest {
    @Test fun torrentioKeepsOtherOptions() {
        val url = "https://torrentio.strem.fun/providers=yts,eztv|sort=qualitysize|alldebrid=OLD/manifest.json"
        assertEquals(
            "https://torrentio.strem.fun/providers=yts,eztv|sort=qualitysize|realdebrid=NEWKEY|debridoptions=nodownloadlinks/manifest.json",
            Debrid.torrentioUrl(url, DebridService.REAL_DEBRID, " NEWKEY "),
        )
        assertEquals("https://torrentio.strem.fun/providers=yts,eztv|sort=qualitysize/manifest.json", Debrid.torrentioUrl(url, null, null))
    }

    @Test fun plainTorrentio() {
        assertEquals("https://torrentio.strem.fun/torbox=K/manifest.json".replace("torbox=K", "torbox=K|debridoptions=nodownloadlinks"),
            Debrid.torrentioUrl("https://torrentio.strem.fun/manifest.json", DebridService.TORBOX, "K"))
        assertEquals("https://torrentio.strem.fun/manifest.json", Debrid.torrentioUrl(null, null, null))
        // An encoded configuration (as Torrentio's configure page writes it) reads the same.
        assertEquals(listOf("sort" to "size", "realdebrid" to "A"), Debrid.options("https://torrentio.strem.fun/sort=size%7Crealdebrid=A/manifest.json"))
    }

    @Test fun accounts() {
        val now = 1_800_000_000_000L
        val rd = Debrid.parse(DebridService.REAL_DEBRID, 200, """{"username":"amy","type":"premium","premium":86400,"expiration":"2027-03-03T10:00:00.000Z"}""", now)
        assertEquals("amy", rd.user); assertTrue(rd.premium)
        val ad = Debrid.parse(DebridService.ALL_DEBRID, 200, """{"status":"success","data":{"user":{"username":"bo","isPremium":false,"premiumUntil":0}}}""", now)
        assertFalse(ad.premium); assertTrue(ad.statusLine(now).startsWith("No premium"))
        val pm = Debrid.parse(DebridService.PREMIUMIZE, 200, """{"status":"success","customer_id":"123","premium_until":1900000000}""", now)
        assertTrue(pm.premium)
        val tb = Debrid.parse(DebridService.TORBOX, 200, """{"success":true,"data":{"email":"c@d","plan":2,"premium_expires_at":"2027-01-01T00:00:00Z"}}""", now)
        assertTrue(tb.premium); assertEquals("c@d", tb.user)
    }

    @Test fun badKeysSayWhere() {
        val cases = listOf(
            DebridService.REAL_DEBRID to (401 to """{"error":"bad_token","error_code":8}"""),
            DebridService.ALL_DEBRID to (200 to """{"status":"error","error":{"code":"AUTH_BAD_APIKEY"}}"""),
            DebridService.PREMIUMIZE to (200 to """{"status":"error","message":"Not logged in."}"""),
            DebridService.TORBOX to (401 to """{"success":false,"error":"BAD_TOKEN"}"""),
        )
        for ((s, r) in cases) {
            try { Debrid.parse(s, r.first, r.second); fail("$s accepted a bad key") }
            catch (e: IOException) { assertTrue(e.message!!, e.message!!.contains("didn't accept")) }
        }
    }
}
