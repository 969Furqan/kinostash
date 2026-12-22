package app.kinostash.android

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import app.kinostash.android.downloads.DownloadItem
import app.kinostash.android.downloads.DownloadService
import app.kinostash.android.downloads.DownloadStatus
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.downloads.PhoneDownloader
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

/** The downloads' foreground service: there while there's something to download, not longer. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DownloadServiceTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val service = Robolectric.buildService(DownloadService::class.java)

    @Before fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().setExecutor(SynchronousExecutor()).setTaskExecutor(SynchronousExecutor()).build())
        PhoneDownloader.appOpened()
        // On mobile data, with "Wi-Fi only" on.
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val caps = ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, caps)
        OfflineDownloads.store.items.value.forEach { OfflineDownloads.store.remove(it.id) }
        OfflineDownloads.setWifiOnly(true)
    }
    @After fun tearDown() { runCatching { service.destroy() }; until("let go") { !PhoneDownloader.running } }

    private fun add() = OfflineDownloads.store.add(DownloadItem("s1", "Film", "", null, "movie", "tt1", "tt1", "http://127.0.0.1:1/x.mkv", null, null, "x.mkv"))
    private val item get() = OfflineDownloads.store.get("s1")!!
    private fun planned(): WorkInfo? = WorkManager.getInstance(app).getWorkInfosForUniqueWork("downloads").get().firstOrNull { !it.state.isFinished }
    private val stopped get() = shadowOf(service.get()).isStoppedBySelf
    private fun until(what: String, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!ok()) { if (System.currentTimeMillis() > end) throw AssertionError("Never: $what"); Thread.sleep(20) }
    }

    @Test fun withNothingItCanDownloadItLetsGoAfterAWhile() {
        add()
        service.create().startCommand(0, 1)
        until("waiting for Wi-Fi") { item.status == DownloadStatus.WAITING_FOR_WIFI }
        assertTrue(PhoneDownloader.running); assertFalse(stopped)
        assertEquals("if Android stops the app: picked up in the background", 20.0, planned()!!.initialDelayMillis / 60_000.0, 0.1)
        ShadowSystemClock.advanceBy(Duration.ofMinutes(9)); Thread.sleep(2_500)
        assertFalse(stopped)
        ShadowSystemClock.advanceBy(Duration.ofMinutes(2))
        until("let go") { stopped }
        assertEquals(DownloadStatus.WAITING_FOR_WIFI, item.status)
        planned()!!.let { assertEquals("goes on once there's Wi-Fi", NetworkType.UNMETERED, it.constraints.requiredNetworkType); assertEquals(0, it.initialDelayMillis) }
    }

    @Test fun nothingLeftToDoAndItsGone() {
        add()
        service.create().startCommand(0, 1)
        until("waiting for Wi-Fi") { item.status == DownloadStatus.WAITING_FOR_WIFI }
        OfflineDownloads.store.remove("s1")
        until("gone") { stopped && !PhoneDownloader.running }
        assertNull("no job left either", planned())
    }

    @Test fun whenAndroidTakesItsHoursAwayAJobGoesOn() {
        add()
        service.create().startCommand(0, 1)
        until("going") { PhoneDownloader.running }
        service.get().onTimeout(1, 0)
        assertTrue(stopped); assertEquals(0, planned()!!.initialDelayMillis)
        var asked = 0
        val real = PhoneDownloader.startForeground
        PhoneDownloader.startForeground = { asked++ }
        try {
            assertFalse("not again in the next hour", PhoneDownloader.startService(app)); assertEquals(0, asked)
            PhoneDownloader.appOpened()
            assertTrue(PhoneDownloader.startService(app)); assertEquals(1, asked)
        } finally { PhoneDownloader.startForeground = real }
        assertTrue(SystemClock.elapsedRealtime() > 0)
    }
}
