package app.kinostash.android

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Looper
import android.provider.Settings
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import app.kinostash.android.data.AddonClient
import app.kinostash.android.data.EpisodeRelease
import app.kinostash.android.data.LibraryItem
import app.kinostash.android.data.Notice
import app.kinostash.android.data.WaitingList
import app.kinostash.android.downloads.DownloadItem
import app.kinostash.android.downloads.DownloadService
import app.kinostash.android.downloads.DownloadStatus
import app.kinostash.android.downloads.Mend
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.downloads.PhoneDownloader
import app.kinostash.android.player.PlayerActivity
import app.kinostash.android.ui.HomeTabs
import app.kinostash.android.ui.Incoming
import app.kinostash.android.ui.MainActivity
import app.kinostash.android.ui.ProfileGate
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/** The phone's notifications: what's on them, what their buttons do, and when Android is asked whether they may be shown. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class NoticesTest {
    @get:Rule(order = -2) val settled = Settled()
    @get:Rule val rule = appScreens()
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val nm get() = app.getSystemService(NotificationManager::class.java)
    private val addons = FakeAddons()
    private val cine = addons.catalogs("Cine", "series/shows")
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(app, Configuration.Builder().setExecutor(SynchronousExecutor()).setTaskExecutor(SynchronousExecutor()).build())
        HomeTabs.current = ""; Incoming.done(); ProfileGate.show = false
        OfflineDownloads.store.items.value.forEach { OfflineDownloads.store.remove(it.id) }
        addons.install()
        shadowOf(nm).setNotificationsEnabled(false)
    }
    @After fun tearDown() { scenario?.close(); addons.close() }

    private fun until(what: String, ok: () -> Boolean) {
        try { rule.waitUntil(20_000) { rule.waitForIdle(); runCatching(ok).getOrDefault(false) } } catch (e: Throwable) { throw AssertionError("Never: $what", e) }
    }
    private fun start(intent: Intent = Intent(Intent.ACTION_MAIN)) { scenario = ActivityScenario.launch(intent.setClass(app, MainActivity::class.java)); rule.waitForIdle() }
    private fun <T> page(get: (MainActivity) -> T): T { var r: T? = null; scenario!!.onActivity { r = get(it) }; @Suppress("UNCHECKED_CAST") return r as T }
    private fun asked() = page { a -> shadowOf(Looper.getMainLooper()).idle(); shadowOf(a).lastRequestedPermission?.requestedPermissions?.toList() }
    private fun answer(yes: Boolean) = page { a ->
        val q = shadowOf(a).lastRequestedPermission
        // (As Android does it: this question is over, or it takes no other.)
        android.app.Activity::class.java.getDeclaredField("mHasCurrentPermissionsRequest").apply { isAccessible = true }.setBoolean(a, false)
        a.onRequestPermissionsResult(q.requestCode, q.requestedPermissions, intArrayOf(if (yes) PackageManager.PERMISSION_GRANTED else PackageManager.PERMISSION_DENIED))
        shadowOf(Looper.getMainLooper()).idle()
    }
    private fun show(id: String) = LibraryItem(id, "series", "Show", null, System.currentTimeMillis())
    private fun notes(): List<Notification> = shadowOf(nm).allNotifications
    private fun Notification.says() = extras.getString("android.title") + ": " + extras.getCharSequence("android.text")
    private fun Notification.button(name: String) = actions.first { it.title == name }.actionIntent.let { shadowOf(it) }
    private fun episode(id: String, n: Int, done: Boolean = true) = DownloadItem(
        "$id$n", "Show · S1E$n · Part $n", "", null, "series", id, "$id:1:$n", "http://127.0.0.1:9/$id/$n", null, null, null, showName = "Show", season = 1, episode = n, episodeTitle = "Part $n",
        status = if (done) DownloadStatus.COMPLETED else DownloadStatus.QUEUED, filePath = File(app.cacheDir, "$id$n.mkv").apply { writeText("x") }.path,
    ).also { OfflineDownloads.store.add(it) }

    @Test fun androidIsAskedWhenTheresAReasonAndOnceForEach() {
        start()
        assertNull("not at the start: what for?", asked())
        page { Core.library.add(LibraryItem("tt5301", "movie", "Film", null, 1)) }
        assertNull(asked())
        page { Core.library.add(show("tt5302")) }
        assertEquals("new episodes of it", listOf(Manifest.permission.POST_NOTIFICATIONS), asked())
        answer(false)
        scenario!!.recreate()
        page { Core.library.add(show("tt5303")) }
        assertNull("you've answered that", asked())
        page { Core.platform.askToNotify("downloads") }
        assertEquals("how a download is going is another matter", listOf(Manifest.permission.POST_NOTIFICATIONS), asked())
        // Allowed, but only after a short one was done already: it's told all the same. From now on there's nothing to ask any more.
        PhoneNotices.downloaded(app, episode("tt5307", 1))
        assertEquals(0, notes().size)
        shadowOf(nm).setNotificationsEnabled(true); answer(true)
        assertEquals(listOf("Ready to watch: Show: S1E1 Part 1"), notes().map { it.says() })
        scenario!!.recreate()
        page { Core.platform.askToNotify("something else") }
        assertNull(asked())
    }

    /** A download that's checked for damage: the notification says how far that is and how long it takes, and in the end what came of it. */
    @Test fun aDownloadIsChecked() {
        shadowOf(nm).setNotificationsEnabled(true); val e = episode("tt5311", 1); episode("tt5311", 2)
        fun going(m: Mend?, id: String = e.id) = OfflineDownloads.store.update(id) { it.copy(infoHash = "ab".repeat(20), repair = true, mending = m) }
        fun Notification.bar() = Triple(extras.getInt("android.progress"), extras.getInt("android.progressMax"), extras.getBoolean("android.progressIndeterminate"))
        going(Mend.ASKING); PhoneDownloader.progress(emptyList()).build().let { assertEquals("Downloads: Checking Show S1E1", it.says()); assertTrue(it.bar().third) }
        going(Mend(true, 34, 0, 130)); PhoneDownloader.progress(emptyList()).build().let { assertEquals("Downloads: Checking Show S1E1 · 2 min left", it.says()); assertEquals(Triple(34, 100, false), it.bar()) }
        going(null, "tt53112"); going(Mend(false, 45, 12, 200, 1L shl 20)); PhoneDownloader.progress(emptyList()).build().let { assertEquals("Downloads: Repairing Show S1E1 · 3 min left · 1 more after it", it.says()); assertEquals(Triple(45, 100, false), it.bar()) }
        // It waits for something: that's said.
        OfflineDownloads.store.update(e.id) { it.copy(mending = null, error = "Will be repaired once you're on Wi‑Fi") }; assertEquals("Downloads: Will be repaired once you're on Wi‑Fi", PhoneDownloader.progress(emptyList()).build().says())
        // How it turned out, when nobody has the app open: with "Watch", and a tap leads to the downloads.
        Core.platform.tell(Notice.checked(OfflineDownloads.store.get(e.id)!!, "Repaired", "12 damaged parts fetched again")); val n = notes().single()
        assertEquals("Repaired: Show: S1E1: 12 damaged parts fetched again", n.says()); assertEquals("series|tt5311|tt5311:1:1", n.button("Watch").savedIntent.getStringExtra(MainActivity.EXTRA_WATCH))
        assertTrue(shadowOf(n.contentIntent).savedIntent.getBooleanExtra(DownloadService.EXTRA_OPEN_DOWNLOADS, false)); assertEquals("offline_downloads", n.channelId)
    }

    @Test fun allowInTheSettings() {
        start()
        val pm = shadowOf(app.packageManager)
        // Refused once: Android asks once more, and that's that.
        pm.setShouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS, true)
        page { Core.platform.allowNotifications() }
        assertEquals(listOf(Manifest.permission.POST_NOTIFICATIONS), asked())
        pm.setShouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS, false)
        answer(false)
        fun opened() = generateSequence { shadowOf(app).nextStartedActivity }.filter { it.action == Settings.ACTION_APP_NOTIFICATION_SETTINGS }.toList()
        assertEquals(0, opened().size)
        // From then on it says no without a question: its own page for it.
        page { Core.platform.allowNotifications() }; asked(); answer(false)
        assertEquals(app.packageName, opened().single().getStringExtra(Settings.EXTRA_APP_PACKAGE))
    }

    @Test fun whatsReadyIsToldTogetherAndPlays() {
        cine.details("series", "tt5304", "Show", videos = listOf(FakeAddons.episode("tt5304", 1, 1), FakeAddons.episode("tt5304", 1, 2)))
        PhoneNotices.downloaded(app, episode("tt5304", 2))
        assertEquals(listOf("Ready to watch: Show: S1E2 Part 2"), notes().map { it.says() })
        PhoneNotices.downloaded(app, episode("tt5304", 1))
        PhoneNotices.downloaded(app, episode("tt5305", 7))
        assertEquals(setOf("Ready to watch: Show: 2 episodes: S1E1, S1E2", "Ready to watch: Show: S1E7 Part 7"), notes().map { it.says() }.toSet())
        val both = notes().first { "2 episodes" in it.says() }
        assertTrue(shadowOf(both.contentIntent).savedIntent.getBooleanExtra(DownloadService.EXTRA_OPEN_DOWNLOADS, false))
        // "Watch": the show's page, and on it the file that's here.
        start(both.button("Watch S1E1").savedIntent)
        until("the player") { shadowOf(app).peekNextStartedActivity()?.component?.className == PlayerActivity::class.java.name }
        assertEquals("the other show's is still there", listOf("Ready to watch: Show: S1E7 Part 7"), notes().map { it.says() })
        // Played from the app itself: no need to tell you it's ready.
        Core.player.playDownload(OfflineDownloads.store.items.value.first { it.metaId == "tt5305" })
        assertEquals(emptyList<String>(), notes().map { it.says() })
        until("its page") { rule.onAllNodesWithText("Part 1", substring = true).fetchSemanticsNodes().isNotEmpty() || rule.onAllNodesWithText("Episode 1", substring = true).fetchSemanticsNodes().isNotEmpty() }
    }

    /** A kind of its own, that can be turned off apart from the others, with the same buttons. */
    @Test fun whatYouHaveBeenWaitingFor() {
        addons.install()
        fun entry(n: Int) = WaitingList.Entry("series", "tt5307", "tt5307:1:$n", "Show", "S1E$n · Part $n", 0)
        Core.platform.tell(Notice.available(listOf(entry(1))))
        val note = notes().single(); assertEquals("Now available: Show: S1E1 · Part 1", note.says()); assertEquals("available", note.channelId); assertEquals(listOf("Watch", "Download"), note.actions.map { it.title.toString() })
        NoticeReceiver().onReceive(app, note.button("Download").savedIntent); assertEquals("it's seen to", emptyList<String>(), notes().map { it.says() })
        // Two of them; and one that has been downloaded since is only told about as ready.
        Core.platform.tell(Notice.available(listOf(entry(1), entry(2)))); assertEquals(listOf("Watch S1E1", "Download"), notes().single().actions.map { it.title.toString() })
        Core.platform.tell(Notice.available(listOf(entry(3)))); PhoneNotices.downloaded(app, episode("tt5307", 3)); assertEquals(listOf("Ready to watch: Show: S1E3 Part 3"), notes().map { it.says() })
    }

    @Test fun downloadANewEpisodeFromItsNotification() {
        val copies = addons.streams("Copies")
        addons.install()
        cine.details("series", "tt5306", "Show", videos = listOf(FakeAddons.episode("tt5306", 1, 1), FakeAddons.episode("tt5306", 1, 2)))
        fun new(n: Int) = EpisodeRelease("tt5306", "Show", null, "tt5306:1:$n", 1, n, "Part $n", 0)
        Core.platform.tell(Notice.newEpisodes(listOf(new(2)), upTo = new(1)))
        val note = notes().single()
        assertEquals(listOf("Watch S1E1", "Download"), note.actions.map { it.title.toString() })
        val tap = note.button("Download")
        assertTrue(tap.isBroadcast)
        NoticeReceiver().onReceive(app, tap.savedIntent)
        assertEquals("it's seen to", emptyList<String>(), notes().map { it.says() })
        val job = WorkManager.getInstance(app).getWorkInfosByTag(EpisodeDownload::class.java.name).get().single()
        assertEquals(NetworkType.CONNECTED, job.constraints.requiredNetworkType)

        // Only just out, and nobody has it yet: it looks again later, and then it's there.
        val what = androidx.work.Data.Builder().putString(NoticeReceiver.TITLE, "series|tt5306").putStringArray(NoticeReceiver.VIDEOS, arrayOf("tt5306:1:2")).build()
        fun run(attempt: Int) = runBlocking { TestListenableWorkerBuilder.from(app, EpisodeDownload::class.java).setInputData(what).setRunAttemptCount(attempt).build().doWork() }
        assertEquals(ListenableWorker.Result.retry(), run(0))
        assertTrue(OfflineDownloads.store.items.value.isEmpty())
        copies.has("series", "tt5306:1:2", "Show S01E02 1080p" to 50)
        AddonClient.refreshAll()
        assertEquals(ListenableWorker.Result.success(), run(1))
        assertEquals(listOf("tt5306:1:2"), OfflineDownloads.store.items.value.map { it.videoId })
        // You've paused it since: that's how it stays.
        OfflineDownloads.pause(OfflineDownloads.store.items.value.single().id)
        assertEquals(ListenableWorker.Result.success(), run(2))
        assertEquals(DownloadStatus.PAUSED, OfflineDownloads.store.items.value.single().status)
        assertFalse("nothing that never ends", run(99) == ListenableWorker.Result.retry())

        // Told as new, and then it's here: only that is left. With another new one, both stay.
        Core.platform.tell(Notice.newEpisodes(listOf(new(2))))
        PhoneNotices.downloaded(app, episode("tt5306", 2))
        assertEquals(listOf("Ready to watch: Show: S1E2 Part 2"), notes().map { it.says() })
        Core.platform.tell(Notice.newEpisodes(listOf(new(1), new(2))))
        PhoneNotices.downloaded(app, episode("tt5306", 1))
        assertEquals(2, notes().size)
    }
}
