package app.kinostash.android

import android.app.Application
import android.app.Notification
import android.app.Service
import android.content.Intent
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
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowService
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

/** The downloads' foreground service: there while there's something to download, not longer. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [DownloadServiceTest.StrictAndroid::class])
class DownloadServiceTest {
    /** Android can refuse the service, and doesn't stop one that was started again meanwhile. */
    @Implements(Service::class)
    class StrictAndroid : ShadowService() {
        @Implementation public override fun startForeground(id: Int, notification: Notification?, type: Int) {
            if (refuses) throw IllegalStateException("Time limit already exhausted for foreground service type dataSync")
            super.startForeground(id, notification, type)
        }
        @Implementation public override fun stopSelfResult(startId: Int): Boolean = startId >= lastStart && super.stopSelfResult(startId)
        companion object { @Volatile var refuses = false; @Volatile var lastStart = 0 }
    }

    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val service = Robolectric.buildService(DownloadService::class.java)

    @Before fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().setExecutor(SynchronousExecutor()).setTaskExecutor(SynchronousExecutor()).build())
        PhoneDownloader.appOpened()
        StrictAndroid.refuses = false; StrictAndroid.lastStart = 0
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
    /** It's waiting, and has had a moment to notice since when. */
    private fun waitsForWifi() { until("waiting for Wi-Fi") { item.status == DownloadStatus.WAITING_FOR_WIFI }; Thread.sleep(1_500) }
    private val stopped get() = shadowOf(service.get()).isStoppedBySelf
    private fun until(what: String, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!ok()) { if (System.currentTimeMillis() > end) throw AssertionError("Never: $what"); Thread.sleep(20) }
    }

    @Test fun withNothingItCanDownloadItLetsGoAfterAWhile() {
        add()
        service.create().startCommand(0, 1)
        waitsForWifi()
        assertTrue(PhoneDownloader.running); assertFalse(stopped)
        assertEquals("if Android stops the app: picked up in the background", 20.0, planned()!!.initialDelayMillis / 60_000.0, 0.1)
        ShadowSystemClock.advanceBy(Duration.ofMinutes(9)); Thread.sleep(2_500)
        assertFalse(stopped)
        ShadowSystemClock.advanceBy(Duration.ofMinutes(2))
        until("let go") { stopped }
        assertEquals(DownloadStatus.WAITING_FOR_WIFI, item.status)
        planned()!!.let { assertEquals("goes on once there's Wi-Fi", NetworkType.UNMETERED, it.constraints.requiredNetworkType); assertEquals(0, it.initialDelayMillis) }
    }

    @Test fun startedAgainJustAsItLetsGoItStays() {
        add()
        service.create().startCommand(0, 1)
        waitsForWifi()
        StrictAndroid.lastStart = 2 // you added another one: that start is on its way
        ShadowSystemClock.advanceBy(Duration.ofMinutes(11)); Thread.sleep(2_500)
        assertFalse("stopped now, Android would close the app", stopped)
        service.startCommand(0, 2)
        Thread.sleep(1_500)
        assertTrue(PhoneDownloader.running); assertFalse("waits another ten minutes", stopped)
        ShadowSystemClock.advanceBy(Duration.ofMinutes(11))
        until("let go") { stopped }
        until("goes on once it can") { planned()?.initialDelayMillis == 0L }
    }

    @Test fun refusedByAndroidAJobGoesOnRightAway() {
        add()
        StrictAndroid.refuses = true // its hours are used up, or the phone has only just started
        service.create()
        assertFalse("not before it's known what it was started for", stopped)
        service.startCommand(0, 1)
        assertTrue(stopped); assertFalse(PhoneDownloader.running)
        assertEquals("now, not in 20 minutes", 0, planned()!!.initialDelayMillis)
        assertFalse("the job does it itself for now", PhoneDownloader.startService(app))
    }

    @Test fun afterAndroidStoppedTheAppItGoesOnRightAway() {
        add()
        assertEquals("Android starts it again by itself", Service.START_STICKY, service.create().get().onStartCommand(Intent(), 0, 1))
        waitsForWifi()
        service.destroy(); until("let go") { !PhoneDownloader.running }
        // The app was stopped, and Android starts the service again, without saying what for. Kinostash
        // isn't open, so it doesn't let it into the foreground.
        StrictAndroid.refuses = true
        val again = Robolectric.buildService(DownloadService::class.java).create()
        assertEquals("not over and over", Service.START_NOT_STICKY, again.get().onStartCommand(null, 0, 2))
        assertTrue(shadowOf(again.get()).isStoppedBySelf)
        assertEquals("a job goes on now, not in 20 minutes", 0, planned()!!.initialDelayMillis)
    }

    @Test fun nothingLeftToDoAndItsGone() {
        add()
        service.create().startCommand(0, 1)
        waitsForWifi()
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
