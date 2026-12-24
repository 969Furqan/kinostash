package app.kinostash.android

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import app.kinostash.android.cast.CastService
import app.kinostash.android.cast.HomeTvs
import app.kinostash.android.cast.Renderers
import app.kinostash.android.player.PlayRequest
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.net.InetAddress
import java.time.Duration

/** While a film's on a TV at home, the phone shows it like a player of its own: what's on, and the buttons for it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CastServiceTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private val home = InetAddress.getByName("127.0.0.1")
    private val tv = PretendTv("Living Room")
    private val film = File.createTempFile("cast", ".mkv").apply { deleteOnExit(); writeBytes(byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte()) + ByteArray(100_000)) }

    @Before fun setUp() { runBlocking { HomeTvs.forget() }; HomeTvs.pace = 60; HomeTvs.finder = { _, found -> Renderers.look(400, listOf(home), tv.port, listOf(null to home), found) } }
    @After fun tearDown() { org.robolectric.shadows.ShadowAudioTrack.removeAudioDataListener(listening); runBlocking { HomeTvs.forget() }; tv.close(); HomeTvs.finder = { _, _ -> } }

    private fun until(what: String, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + 12_000
        while (!ok()) { assertTrue("Never: $what", System.currentTimeMillis() < end); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20)); Thread.sleep(10) }
    }
    private fun shown(): Notification? = app.getSystemService(NotificationManager::class.java).activeNotifications.firstOrNull { it.id == 7303 }?.notification
    private fun says(n: Notification?) = n?.extras?.let { "${it.getCharSequence(Notification.EXTRA_TITLE)} | ${it.getCharSequence(Notification.EXTRA_TEXT)}" }
    private fun buttons() = shown()?.actions?.map { it.title.toString() }.orEmpty()

    /** What this phone plays itself, meanwhile: only the silence that brings the buttons on headphones to the TV. */
    private val heard = java.util.Collections.synchronizedList(ArrayList<ByteArray>())
    private val listening = org.robolectric.shadows.ShadowAudioTrack.OnAudioDataWrittenListener { _, data, _ -> heard += data }

    @Test fun whatsOnTheTvIsOnThePhoneToo() {
        org.robolectric.shadows.ShadowAudioTrack.addAudioDataListener(listening)
        HomeTvs.look(); until("it's found") { HomeTvs.found.value.size == 1 && !HomeTvs.looking.value }
        val r = PlayRequest(null, "The Film", "movie", "tt5", "tt5", "The Film", null, null, filePath = film.path)
        assertTrue(HomeTvs.play(HomeTvs.found.value.single(), r, 60_000))
        // The app asks Android for the service; it's there at once.
        val asked = shadowOf(app).nextStartedService; assertEquals(CastService::class.java.name, asked.component?.className)
        val service = Robolectric.buildService(CastService::class.java, asked).create().startCommand(0, 1)
        assertNotNull(shown()); until("what's on") { says(shown()) == "The Film | On Living Room" && buttons() == listOf("Pause", "Stop") }
        assertTrue(shown()!!.flags and Notification.FLAG_ONGOING_EVENT != 0)
        // Android gives those buttons to whoever made the last sound on the phone. This one can't be heard.
        until("the buttons on headphones are the TV's") { heard.isNotEmpty() }; assertTrue(heard.single().let { s -> s.isNotEmpty() && s.all { it.toInt() == 0 } })
        fun press(name: String) { val i = shadowOf(shown()!!.actions.first { it.title == name }.actionIntent).savedIntent; assertEquals(CastService::class.java.name, i.component?.className); service.get().onStartCommand(i, 0, 2) }
        press("Pause"); until("paused") { tv.state == "PAUSED_PLAYBACK" && buttons() == listOf("Play", "Stop") }
        press("Play"); until("on again") { tv.state == "PLAYING" && buttons().first() == "Pause" }
        press("Stop"); until("over") { HomeTvs.on.value == null && shadowOf(service.get()).isStoppedBySelf }; until("the TV, too") { tv.state == "STOPPED" }
        service.destroy(); assertTrue(Core.history.positionFor("tt5") >= 59_000)
        // Left behind, or started for nothing: it ends by itself.
        val late = Robolectric.buildService(CastService::class.java, Intent(app, CastService::class.java)).create().startCommand(0, 1); assertTrue(shadowOf(late.get()).isStoppedBySelf); late.destroy()
    }
}
