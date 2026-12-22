package app.kinostash.android

import android.app.Application
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import app.kinostash.android.downloads.BootReceiver
import app.kinostash.android.downloads.DownloadItem
import app.kinostash.android.downloads.DownloadStatus
import app.kinostash.android.downloads.DownloadWorker
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.downloads.PhoneDownloader
import app.kinostash.android.downloads.SmartDownloads
import app.kinostash.android.downloads.SmartDownloadsWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.io.File
import java.time.LocalTime
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/** Downloads go on while Kinostash isn't open, when and as far as Android lets them. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackgroundDownloadsTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val work get() = WorkManager.getInstance(app)
    private val bytes = Random(5).nextBytes(6 * 1024 * 1024)
    /** How fast the host sends: bytes per 100 ms (0: as fast as it goes). */
    @Volatile private var pace = 0L
    private val server = MockWebServer()
    private val asAndroidDoes = PhoneDownloader.startForeground

    @Before fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().setExecutor(SynchronousExecutor()).setTaskExecutor(SynchronousExecutor()).build())
        PhoneDownloader.appOpened()
        PhoneDownloader.startForeground = { throw IllegalStateException("not while the app is in the background") }
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val range = request.getHeader("Range")!!.removePrefix("bytes=")
                val from = range.substringBefore('-').toInt(); val to = range.substringAfter('-').toIntOrNull() ?: (bytes.size - 1)
                return MockResponse().setResponseCode(206).addHeader("Content-Range", "bytes $from-$to/${bytes.size}")
                    .setBody(Buffer().write(bytes, from, to - from + 1)).apply { if (pace > 0) throttleBody(pace, 100, TimeUnit.MILLISECONDS) }
            }
        }
        server.start()
        wifi(true)
        OfflineDownloads.store.items.value.forEach { OfflineDownloads.store.remove(it.id) }
        Core.settings.downloadWindowOn = false; Core.settings.downloadWhileCharging = false
    }

    @After fun tearDown() {
        PhoneDownloader.startForeground = asAndroidDoes
        runCatching { server.shutdown() }
        OfflineDownloads.setWifiOnly(true)
    }

    private fun wifi(on: Boolean) {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val caps = ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET); shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        if (on) shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, caps)
    }

    private fun add(id: String = "b1") = OfflineDownloads.store.add(DownloadItem(id, "Show · S1E2", "", null, "series", "tt1", "tt1:1:2", server.url("/$id.mkv").toString(), null, null, "$id.mkv"))
    private fun item(id: String = "b1") = OfflineDownloads.store.get(id)!!
    private fun worker() = TestListenableWorkerBuilder.from(app, DownloadWorker::class.java).build()
    /** What Android is asked to run: at most one of a kind. */
    private fun planned(name: String): WorkInfo? = work.getWorkInfosForUniqueWork(name).get().filter { !it.state.isFinished }.also { assertTrue("$it", it.size <= 1) }.firstOrNull()
    private fun until(what: String, ms: Long = 20_000, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!ok()) { if (System.currentTimeMillis() > end) throw AssertionError("Never: $what ${OfflineDownloads.store.items.value}"); Thread.sleep(20) }
    }

    @Test fun aDownloadAddedInTheBackgroundIsDoneByAJob() {
        add()
        OfflineDownloads.kick()
        val job = planned("downloads")!!
        assertEquals("Wi-Fi only", NetworkType.UNMETERED, job.constraints.requiredNetworkType); assertEquals(0, job.initialDelayMillis)
        assertFalse(job.constraints.requiresCharging())
        assertEquals(ListenableWorker.Result.success(), runBlocking { worker().doWork() })
        assertEquals("(${item().error})", DownloadStatus.COMPLETED, item().status)
        assertArrayEquals(bytes, File(item().filePath!!).readBytes())
        assertFalse(PhoneDownloader.running)
        // Anything else to do is a job of its own; nothing: no job.
        work.cancelUniqueWork("downloads")
        runBlocking { worker().doWork() }; assertNull(planned("downloads"))
    }

    @Test fun theJobWaitsForWhatYourSettingsAskFor() {
        add()
        OfflineDownloads.setWifiOnly(false); Core.settings.downloadWhileCharging = true
        OfflineDownloads.kick()
        planned("downloads")!!.constraints.let { assertEquals(NetworkType.CONNECTED, it.requiredNetworkType); assertTrue(it.requiresCharging()) }
        // Download hours: it starts when they do.
        val h = LocalTime.now().hour
        Core.settings.downloadWhileCharging = false
        Core.settings.downloadWindowOn = true; Core.settings.downloadFrom = (h + 3) % 24; Core.settings.downloadUntil = (h + 5) % 24
        work.cancelUniqueWork("downloads")
        runBlocking { worker().doWork() }
        assertEquals("nothing downloaded", 0, server.requestCount)
        val wait = planned("downloads")!!.initialDelayMillis / 3_600_000.0
        assertTrue("in $wait h", wait in 1.95..3.1)
    }

    @Test fun openingTheAppTakesOverWithoutInterruptingIt() {
        pace = 40_000
        add()
        var idle = false
        val service = object : PhoneDownloader.Host {
            override fun onActive(active: List<DownloadItem>) {}
            override fun onIdle(): Boolean { idle = true; return true }
        }
        runBlocking {
            val job = async(Dispatchers.Default) { worker().doWork() }
            until("downloading") { item().bytesDone > 100_000 }
            val asked = server.requestCount
            PhoneDownloader.start(service)
            job.await()
            assertTrue("still going", PhoneDownloader.isHost(service)); assertEquals(DownloadStatus.DOWNLOADING, item().status)
            assertEquals("in case the app gets cut off", 20.0, planned("downloads")!!.initialDelayMillis / 60_000.0, 0.1)
            pace = 0
            Thread.sleep(300); assertEquals("not started over", asked, server.requestCount)
            PhoneDownloader.stop(service)
            assertEquals(DownloadStatus.QUEUED, item().status); assertNull(item().error); assertFalse(PhoneDownloader.running)
            PhoneDownloader.start(service)
            until("done") { item().status == DownloadStatus.COMPLETED }; until("let go") { idle && !PhoneDownloader.running }
        }
        assertArrayEquals(bytes, File(item().filePath!!).readBytes())
    }

    @Test fun androidCanTakeItsTimeBackHalfway() {
        pace = 40_000
        add()
        runBlocking {
            val job = launch(Dispatchers.Default) { worker().doWork() }
            until("downloading") { item().bytesDone > 100_000 }
            job.cancelAndJoin()
        }
        assertEquals(DownloadStatus.QUEUED, item().status); assertNull(item().error); assertFalse(PhoneDownloader.running)
        val had = item().bytesDone
        pace = 0
        val before = server.requestCount
        runBlocking { worker().doWork() }
        assertEquals(DownloadStatus.COMPLETED, item().status)
        assertTrue(had > 0 && server.requestCount > before)
        assertArrayEquals(bytes, File(item().filePath!!).readBytes())
    }

    @Test fun whereItMayTheAppsOwnServiceDoesIt() {
        var started = 0
        PhoneDownloader.startForeground = { started++ }
        add(); OfflineDownloads.kick()
        assertEquals(1, started); assertNull("no job needed", planned("downloads"))
        runBlocking { worker().doWork() }
        assertEquals(2, started); assertEquals(0, server.requestCount)
        // Android 15 says no more today: a job, until the app is opened again.
        PhoneDownloader.serviceRefused()
        OfflineDownloads.kick(); assertEquals(2, started); assertEquals(0, planned("downloads")!!.initialDelayMillis)
        PhoneDownloader.appOpened()
        OfflineDownloads.kick(); assertEquals(3, started)
    }

    @Test fun afterARestartTheyCarryOnByThemselves() {
        val restarted = Intent(Intent.ACTION_BOOT_COMPLETED)
        BootReceiver().onReceive(app, restarted); assertNull(planned("downloads"))
        add()
        BootReceiver().onReceive(app, restarted); assertEquals(0, planned("downloads")!!.initialDelayMillis)
    }

    @Test fun aNewEpisodeIsThereWithoutOpeningTheApp() {
        val hour = 3_600_000L; val now = System.currentTimeMillis()
        fun iso(at: Long) = java.time.Instant.ofEpochMilli(at).toString()
        FakeAddons().use { addons ->
            addons.catalogs("Details").details("series", "tt950", "Show", videos = listOf(
                FakeAddons.episode("tt950", 1, 1), FakeAddons.episode("tt950", 1, 2, released = iso(now - 2 * hour)), FakeAddons.episode("tt950", 1, 3, released = iso(now + 166 * hour)),
            ))
            addons.streams("Copies").answer("/stream/series/tt950:1:2.json", """{"streams":[{"name":"Fast 1080p","title":"Show.S01E02.1080p.mkv","url":"${server.url("/new.mkv")}"}]}""")
            addons.install()
            // Asked for on its page; you've seen the first one.
            SmartDownloads.followed.follow("tt950", "series", "Show", "tt950:1:1", now - 9 * 24 * hour)
            SmartDownloads.followed.update("tt950") { it.copy(checkAt = now - 1) }
            assertEquals(ListenableWorker.Result.success(), runBlocking { TestListenableWorkerBuilder.from(app, SmartDownloadsWorker::class.java).build().doWork() })
        }
        assertEquals("(looks again within a day)", 24.0, (planned("smart-downloads")!!.nextScheduleTimeMillis - now) / hour.toDouble(), 0.1)
        assertEquals("the download is a job of its own", 0, planned("downloads")!!.initialDelayMillis)
        runBlocking { worker().doWork() }
        val new = OfflineDownloads.store.items.value.single()
        assertEquals("tt950:1:2", new.videoId); assertEquals("(${new.error})", DownloadStatus.COMPLETED, new.status)
        assertArrayEquals(bytes, File(new.filePath!!).readBytes())
        val told = shadowOf(app.getSystemService(android.app.NotificationManager::class.java)).allNotifications.map { it.extras.getString("android.title") to it.extras.getString("android.text") }
        assertTrue("$told", "Download complete" to "Show · S1E2 · Episode 2" in told)
    }

    @Test fun aLookForNewEpisodesIsPlannedForWhenOneIsDue() {
        val at = System.currentTimeMillis() + 5 * 3_600_000L
        Core.platform.lookForEpisodesAt(at)
        planned("smart-downloads")!!.let {
            assertEquals(at, it.nextScheduleTimeMillis); assertEquals(NetworkType.UNMETERED, it.constraints.requiredNetworkType)
        }
        Core.platform.lookForEpisodesAt(at + 60_000); assertEquals(at + 60_000, planned("smart-downloads")!!.nextScheduleTimeMillis)
        Core.platform.lookForEpisodesAt(null); assertNull(planned("smart-downloads"))
        SmartDownloadsWorker.schedule(app, 0) // overdue: soon, not at once over and over
        assertEquals(15.0, (planned("smart-downloads")!!.nextScheduleTimeMillis - System.currentTimeMillis()) / 60_000.0, 0.1)
    }
}
