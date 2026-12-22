package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.player.MakeWay
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class MakeWayTest {
    @Before fun setUp() { Core.init(TestPlatform("makeway")); OfflineDownloads.init() }

    @Test fun downloadsMakeWayWhileYouWatch() {
        var t = 5_000L
        val first = MakeWay("first") { t }; val next = MakeWay("next") { t }
        val aside = { OfflineDownloads.streaming.value }
        assertFalse(aside())
        first.update(streams = true, wantsPlay = true); assertTrue(aside())
        // The next episode opens before the last one's player is gone.
        next.update(streams = true, wantsPlay = true); first.end(); assertTrue(aside())
        // A short pause changes nothing. In a long one they go on, until you do.
        next.update(streams = true, wantsPlay = false); t += 50_000
        next.update(streams = true, wantsPlay = false); assertTrue(aside()); t += 20_000
        next.update(streams = true, wantsPlay = false); assertFalse(aside())
        next.update(streams = true, wantsPlay = true); assertTrue(aside())
        // Left open in the background.
        next.update(streams = true, wantsPlay = false, here = false); assertFalse(aside())
        next.update(streams = true, wantsPlay = true); assertTrue(aside())
        // Another copy, which is a downloaded file, needs no connection.
        next.update(streams = false, wantsPlay = true); assertFalse(aside())
        next.update(streams = true, wantsPlay = true); next.end(); assertFalse(aside())
    }
}
