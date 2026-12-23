package app.kinostash.android

import android.app.Application
import android.content.Intent
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import app.kinostash.android.data.GoOn
import app.kinostash.android.data.WatchEntry
import app.kinostash.android.downloads.DownloadItem
import app.kinostash.android.downloads.DownloadService
import app.kinostash.android.downloads.DownloadStatus
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.ui.Incoming
import app.kinostash.android.ui.MainActivity
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream

/** A long press on the app's icon: what you could go on watching is there, and plays. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class PhoneShortcutsTest {
    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val shown get() = app.getSystemService(ShortcutManager::class.java).dynamicShortcuts.sortedBy { it.rank }
    private fun film(n: Int, poster: String? = null) = GoOn("movie", "tt$n", "tt$n", "Film $n", poster, positionMs = 1)
    private fun show(list: List<GoOn>) = runBlocking { PhoneShortcuts.update(app, list) }

    @After fun tearDown() { Incoming.done(); OfflineDownloads.store.items.value.forEach { OfflineDownloads.store.remove(it.id) } }

    @Test fun theLastOnesAndYourDownloads() {
        val server = MockWebServer().apply {
            val png = ByteArrayOutputStream().also { Bitmap.createBitmap(200, 300, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
            repeat(3) { enqueue(MockResponse().setBody(Buffer().write(png)).setHeader("Content-Type", "image/png")) }; start()
        }
        val part = GoOn("series", "tt5", "tt5:1:3", "A show", server.url("/poster.png").toString(), 1, 3, "Three")
        show(listOf(part) + (1..5).map { film(it) })
        assertEquals(listOf("A show", "Film 1", "Film 2"), shown.map { it.shortLabel.toString() }); assertEquals("A show · S1E3", shown.first().longLabel.toString())
        assertEquals("its poster was fetched", 1, server.requestCount)
        // With something to watch offline, the Downloads page is there as well.
        OfflineDownloads.store.add(DownloadItem("d", "Film", "", null, "movie", "tt9", "tt9", "http://x/f", null, null, null, status = DownloadStatus.COMPLETED))
        show(listOf(film(1))); assertEquals(listOf("Film 1", "Downloads"), shown.map { it.shortLabel.toString() })
        assertTrue(shown.last().intent!!.getBooleanExtra(DownloadService.EXTRA_OPEN_DOWNLOADS, false))
        show(emptyList()); assertEquals(0, shown.size)
        server.shutdown()
    }

    /** The app is started, a film left halfway: nothing else is needed. */
    @Test fun theWholeWay() {
        val now = System.currentTimeMillis()
        Core.history.update(WatchEntry("tt77", "tt77", "movie", "Left halfway", null, null, 55_000, 600_000, now), force = true)
        val end = now + 15_000
        while (shown.isEmpty() && System.currentTimeMillis() < end) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle(); Thread.sleep(100) }
        assertEquals(listOf("Left halfway"), shown.map { it.shortLabel.toString() })
    }

    @Test fun aTapGoesOnWithIt() {
        show(listOf(GoOn("series", "tt5", "tt5:1:3", "A show", null, 1, 3)))
        val intent = shown.single().intent!!
        assertNotNull(intent.action) // (Android wants one)
        val c = Robolectric.buildActivity(MainActivity::class.java, Intent(intent)).create()
        val i = Incoming.item!!
        assertEquals("tt5", i.title!!.item.id); assertEquals("tt5:1:3", i.watch); assertTrue(i.goOn)
        // The app is open already: the same, in the page that's there.
        Incoming.done(); c.newIntent(Intent(intent)); assertEquals("tt5:1:3", Incoming.item?.watch)
        c.get().finish()
    }
}
