package app.kinostash.android

import android.app.Application
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.TestListenableWorkerBuilder
import app.kinostash.android.data.EpisodeNotifier
import app.kinostash.android.data.LibraryItem
import app.kinostash.android.downloads.DownloadService
import app.kinostash.android.ui.MainActivity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Instant

/** The "New episode" notification, as the background job shows it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EpisodeNotifierTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val addons = FakeAddons()
    private val nm get() = app.getSystemService(NotificationManager::class.java)
    @After fun tearDown() = addons.close()

    private fun run() = runBlocking { TestListenableWorkerBuilder.from(app, EpisodeNotifier::class.java).build().doWork() }
    private fun shown() = shadowOf(nm).allNotifications.map { it.extras.getString("android.title") + ": " + it.extras.getCharSequence("android.text") }

    @Test fun eachNewEpisodeOnce() {
        val now = System.currentTimeMillis(); val hour = 3_600_000L
        fun iso(h: Int) = Instant.ofEpochMilli(now + h * hour).toString()
        addons.catalogs("Details").details("series", "tt960", "Show", videos = listOf(
            FakeAddons.episode("tt960", 1, 1, released = iso(-300)), FakeAddons.episode("tt960", 1, 2, released = iso(-3)), FakeAddons.episode("tt960", 1, 3, released = iso(100)),
        ))
        addons.install()
        Core.library.add(LibraryItem("tt960", "series", "Show", null, now - 900 * hour))
        run()
        assertEquals(listOf("New episode: Show: S1E2 Episode 2"), shown())
        // A tap opens the show, whatever other notifications came since.
        MainActivity.pending(app, DownloadService.EXTRA_OPEN_DOWNLOADS); MainActivity.pending(app, MainActivity.EXTRA_OPEN_TITLE, "series|tt961")
        val tap = shadowOf(shadowOf(nm).allNotifications.single().contentIntent).savedIntent
        assertEquals("series|tt960", tap.getStringExtra(MainActivity.EXTRA_OPEN_TITLE))
        assertFalse(tap.hasExtra(DownloadService.EXTRA_OPEN_DOWNLOADS))
        nm.cancelAll(); run()
        assertEquals("told once", emptyList<String>(), shown())
    }
}
