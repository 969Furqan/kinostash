package app.kinostash.android

import android.graphics.SurfaceTexture
import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaFormat
import android.view.Surface
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import app.kinostash.android.downloads.DownloadItem
import app.kinostash.android.downloads.DownloadRepairs
import app.kinostash.android.downloads.DownloadStatus
import app.kinostash.android.downloads.OfflineDownloads
import app.kinostash.android.downloads.PhoneDownloader
import app.kinostash.android.player.OverDamage
import app.kinostash.android.player.PlayRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.robolectric.shadows.MediaCodecInfoBuilder
import org.robolectric.shadows.ShadowMediaCodec
import org.robolectric.shadows.ShadowMediaCodecList
import java.io.File

/** A film with a damaged place in it plays on behind that, and a download is put right. */
class PlayerDamageTest : PlayerRig() {
    /** A phone that has a decoder for the pictures: whatever goes in comes out. */
    @Before fun decoder() {
        ShadowMediaCodecList.reset(); MediaCodecUtil.clearDecoderInfoCache()
        val can = MediaCodecInfoBuilder.CodecCapabilitiesBuilder.newBuilder().setMediaFormat(MediaFormat.createVideoFormat(MimeTypes.VIDEO_H264, 1920, 1088))
            .setProfileLevels(arrayOf(CodecProfileLevel().apply { profile = CodecProfileLevel.AVCProfileHigh; level = CodecProfileLevel.AVCLevel41 })).setColorFormats(intArrayOf(0x7F420888)).build()
        ShadowMediaCodecList.addCodec(MediaCodecInfoBuilder.newBuilder().setName("test.avc").setCapabilities(can).build())
        ShadowMediaCodec.addDecoder("test.avc", ShadowMediaCodec.CodecConfig(300_000, 300_000) { from, to -> to.put(from) })
    }
    @After fun forget() { ShadowMediaCodecList.reset(); ShadowMediaCodec.clearCodecs(); MediaCodecUtil.clearDecoderInfoCache() }

    /** A minute of film with real pictures in it. */
    private fun made(kind: String): ByteArray {
        assumeTrue(runCatching { ProcessBuilder("ffmpeg", "-version").redirectErrorStream(true).start().run { inputStream.readBytes(); waitFor() } == 0 }.getOrDefault(false))
        val f = File(dir, "made.$kind"); val more = if (kind == "mp4") listOf("-movflags", "+faststart") else listOf("-cluster_time_limit", "2000")
        check(ProcessBuilder(listOf("ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", "testsrc2=size=320x180:rate=24", "-t", "60", "-c:v", "libx264", "-b:v", "600k", "-g", "48") + more + f.path).inheritIO().start().waitFor() == 0)
        return f.readBytes().also { f.delete() }
    }

    private val dir by lazy { File(app.cacheDir, "damaged-$title").apply { mkdirs() } }

    /** A download of [film], with something else in it at each of [places] (in shares of it). */
    private fun download(film: ByteArray, vararg places: Double, name: String = "film.mkv", torrent: Boolean = true): DownloadItem {
        val r = java.util.Random(5); val f = File(dir, name).apply { writeBytes(film.copyOf().also { b -> places.forEach { p -> ByteArray(16_384).also(r::nextBytes).copyInto(b, (b.size * p).toInt()) } }) }
        val d = DownloadItem("d$title", "Film", "", null, "movie", title, title, if (torrent) "http://127.0.0.1:11470/${"ab".repeat(20)}/0" else "http://x/film.mkv", "ab".repeat(20).takeIf { torrent }, 0, name, status = DownloadStatus.COMPLETED, filePath = f.path, bytesDone = f.length(), bytesTotal = f.length())
        OfflineDownloads.store.add(d); return d
    }
    private fun play(d: DownloadItem, from: Long = 0) {
        if (from > 0) OfflineDownloads.savePosition(d.id, from)
        hand(PlayRequest(null, d.title, "movie", title, title, "Film", null, null, filePath = d.filePath, downloadId = d.id)); open(null)
        seen()
    }
    private fun seen() {
        player.player!!.setVideoSurface(Surface(SurfaceTexture(0)))
        // (Nothing is ever drawn in here, and after eight seconds without a picture the player looks for another copy. On a phone there's one once it plays.)
        player.player!!.addListener(object : Player.Listener { override fun onIsPlayingChanged(on: Boolean) { if (on) player.pictured = true } })
    }

    /** As it was: opened in the middle, right where something's wrong. */
    @Test fun goingOnWhereItsDamaged() {
        val d = download(made("mkv"), 0.5, 0.52, 0.55)
        play(d, from = 30_000)
        until("on and on") { player.isPlaying.value && player.positionMs.longValue > 35_500 }
        assertNull(player.error.value); assertEquals("without beginning again", 0, reloads)
        val now = OfflineDownloads.store.get(d.id)!!
        assertTrue("it's to be repaired", now.repair); assertTrue(now.damaged > 0)
    }

    /** Not a .mkv: its reader stops at a damaged place, and the player begins again behind that. */
    @Test fun anotherKindOfFile() {
        val d = download(made("mp4"), 0.5, 0.7, name = "film.mp4", torrent = false)
        play(d, from = 20_000); until("past both") { player.positionMs.longValue > 50_000 }
        assertNull(player.error.value); assertTrue("$reloads", reloads in 2..8); assertEquals(1, OfflineDownloads.store.get(d.id)!!.damaged); assertFalse("nothing to compare it with", OfflineDownloads.store.get(d.id)!!.repair)
    }

    /** Nothing but rubbish from the middle on: that isn't the end of the film, and the next episode isn't due. */
    @Test fun itBreaksOff() {
        // (Its index comes first: without one nobody could go to the middle of it.)
        val d = download(Mkv.series(180, 20_000).first); val f = File(d.filePath!!); val all = f.readBytes()
        f.writeBytes(all.copyOf(all.size / 2) + ByteArray(all.size - all.size / 2).also(java.util.Random(1)::nextBytes))
        play(d, from = 85_000); until("it says so") { player.error.value != null }
        assertFalse("the player stays", player.isFinishing); assertTrue("${player.positionMs.longValue}", player.positionMs.longValue in 86_000..95_000)
        assertEquals("This download is damaged", player.error.value); assertTrue(OfflineDownloads.store.get(d.id)!!.repair)
    }

    /** What's wrong inside a picture only looks broken, and nobody says so. A download from before they were compared with their checksums is compared once it's on; one that's known to be right isn't. */
    @Test fun anOlderOneIsCompared() = compared(0, 1)
    @Test fun oneThatsRightIsNotComparedAgain() = compared(DownloadRepairs.AS_SHARED, 0)
    private fun compared(damaged: Int, times: Int) {
        var started = 0; val asAndroidDoes = PhoneDownloader.startForeground; PhoneDownloader.startForeground = { started++ }
        try {
            val d = download(made("mkv")); OfflineDownloads.store.update(d.id) { it.copy(damaged = damaged) }
            play(d); until("it's on") { player.positionMs.longValue > 1_500 }; assertEquals("the film comes first", 0, started)
            pass(7_000); assertEquals(times, started); assertNull(player.error.value); assertFalse(OfflineDownloads.store.get(d.id)!!.repair)
            // (The downloader starts a moment later: it has to find that there.)
            assertEquals(times > 0, d.id in DownloadRepairs.quietly)
        } finally { PhoneDownloader.startForeground = asAndroidDoes; DownloadRepairs.quietly.clear() }
    }

    /** It was put right before the film got there: it just goes on. */
    @Test fun itsRightByTheTimeItGetsThere() {
        val whole = Mkv.series(180, 20_000).first; val d = download(whole); val f = File(d.filePath!!)
        f.writeBytes(whole.copyOf(whole.size / 2) + ByteArray(whole.size - whole.size / 2))
        play(d, from = 80_000); until("the damage is found") { OfflineDownloads.store.get(d.id)!!.repair }
        f.writeBytes(whole); OfflineDownloads.store.update(d.id) { it.copy(repair = false, damaged = DownloadRepairs.AS_SHARED) }
        until("it goes on") { player.positionMs.longValue > 95_000 && player.player!!.isLoading.not() && player.error.value == null }
        assertTrue("$reloads", reloads == 1); assertFalse(player.isFinishing)
    }

    /** The same from a link: nobody can put that right, and it's another copy's turn. (Here there's none, so it says what's wrong.) */
    @Test fun aLinkThatBreaksOff() {
        val whole = Mkv.series(120, 20_000).first; served = whole.copyOf(whole.size / 10) + ByteArray(whole.size - whole.size / 10).also(java.util.Random(1)::nextBytes)
        play("breaks.mkv"); seen(); until("it says so") { player.error.value != null }
        assertFalse(player.isFinishing); assertTrue("${player.positionMs.longValue}", player.positionMs.longValue in 9_000..14_000); assertEquals("This copy is incomplete", player.error.value)
    }
    private var served = ByteArray(0)
    override fun film(file: String, range: String?) = if (served.isNotEmpty()) part(served, range) else super.film(file, range)

    /** Where nothing more can be read isn't always the end of the film. */
    @Test fun whereItBreaksOff() {
        fun off(at: Int, length: Int) = OverDamage.breaksOff(at * 1_000L, length * 1_000L)
        assertTrue(off(0, 3_000)); assertTrue(off(2_600, 2_700)); assertFalse("the credits are over", off(2_650, 2_700)); assertFalse(off(2_700, 2_700)); assertFalse("it says it's longer than it is", off(7_100, 7_300)); assertFalse("nobody knows how long it is", off(500, 0))
    }

    /** Whatever is wrong with it, it's what everybody has: nothing to repair. */
    @Test fun aReleaseThatsLikeThat() {
        val d = download(made("mkv"), 0.2).also { OfflineDownloads.store.update(it.id) { x -> x.copy(damaged = DownloadRepairs.AS_SHARED) } }
        play(d, from = 9_000); until("past it") { player.positionMs.longValue > 14_500 }
        assertFalse(OfflineDownloads.store.get(d.id)!!.repair)
    }

    /** A place that can't be got over by reading on: the player goes a bit further each time. */
    @Test fun furtherAndFurther() {
        var t = 0L; val o = OverDamage { t }
        assertEquals(listOf(12_000L, 15_000, 20_000, 30_000, 50_000, 100_000, null), listOf(10_000L, 12_000, 15_300, 20_000, 30_100, 50_000, 100_000).map { o.next(it, again = false, most = 4) })
        assertEquals("another place", 202_000L, o.next(200_000, again = false, most = 4)); assertEquals("a torrent: once more the same", 300_000L, o.next(300_000, again = true, most = 4)); assertEquals(302_000L, o.next(300_200, again = true, most = 4))
        assertEquals(402_000L, o.next(400_000, again = false, most = 4)); assertNull("one after the other: it's the copy", o.next(500_000, again = false, most = 4))
        t += 11 * 60_000; assertEquals("a while later", 602_000L, o.next(600_000, again = false, most = 4))
        o.reset(); assertEquals(602_000L, o.next(600_000, again = false, most = 1))
    }

    @Test fun whatIsSaid() {
        val d = download(ByteArray(100), name = "a.mkv")
        assertTrue("fetched again" in OfflineDownloads.damageNote(d)); assertTrue("Downloading it again" in OfflineDownloads.damageNote(d.copy(infoHash = null)))
        assertTrue("Another copy" in OfflineDownloads.damageNote(d.copy(damaged = DownloadRepairs.AS_SHARED))); assertTrue("left out" in OfflineDownloads.damageNote(null))
    }
}
