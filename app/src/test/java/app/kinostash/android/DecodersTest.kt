package app.kinostash.android

import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaFormat
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.test.core.app.ApplicationProvider
import app.kinostash.android.data.DeviceFormats
import app.kinostash.android.data.Look
import app.kinostash.android.data.VideoQuality
import app.kinostash.android.player.Decoders
import app.kinostash.android.player.KinostashRenderers
import app.kinostash.android.player.own.OwnPicture
import app.kinostash.android.player.styled.StyledSubtitles
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.MediaCodecInfoBuilder
import org.robolectric.shadows.ShadowMediaCodecList

/** What a phone says its chip can do, and who gets to decode a film then: the chip, or the app itself. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DecodersTest {
    private val context get() = ApplicationProvider.getApplicationContext<android.app.Application>()

    private fun decoder(name: String, mime: String, w: Int, h: Int, vararg profiles: Pair<Int, Int>) = MediaCodecInfoBuilder.newBuilder().setName(name).setIsHardwareAccelerated(true).setIsVendor(true).setCapabilities(
        MediaCodecInfoBuilder.CodecCapabilitiesBuilder.newBuilder().setMediaFormat(MediaFormat.createVideoFormat(mime, w, h))
            .setProfileLevels(profiles.map { (p, l) -> CodecProfileLevel().apply { profile = p; level = l } }.toTypedArray()).setColorFormats(intArrayOf(0x7F420888)).build(),
    ).build().let(ShadowMediaCodecList::addCodec)

    /** A modest phone: H.264 up to full HD, HEVC with eight bits only. */
    @Before fun phone() {
        ShadowMediaCodecList.reset(); MediaCodecUtil.clearDecoderInfoCache()
        decoder("c2.vendor.avc.decoder", MimeTypes.VIDEO_H264, 1920, 1088, CodecProfileLevel.AVCProfileHigh to CodecProfileLevel.AVCLevel41)
        decoder("c2.vendor.hevc.decoder", MimeTypes.VIDEO_H265, 1920, 1088, CodecProfileLevel.HEVCProfileMain to CodecProfileLevel.HEVCMainTierLevel41)
    }
    @After fun tearDown() { ShadowMediaCodecList.reset(); MediaCodecUtil.clearDecoderInfoCache(); DeviceFormats.decoders = null; DeviceFormats.own = null; DeviceFormats.forget() }

    private fun video(mime: String, codecs: String, w: Int = 1920, h: Int = 1080) = Format.Builder().setSampleMimeType(mime).setCodecs(codecs).setWidth(w).setHeight(h).setFrameRate(24f).build()

    @Test fun whatItSays() {
        fun shows(c: Look.Codec, deep: Boolean?, q: String) = Decoders.shows(context, Look(c, deep, VideoQuality.of(q)))
        assertTrue(Decoders.told)
        assertTrue(shows(Look.Codec.AVC, null, "1080p")); assertTrue(shows(Look.Codec.HEVC, null, "1080p")); assertTrue(shows(Look.Codec.HEVC, false, "720p"))
        assertFalse("ten bits", shows(Look.Codec.HEVC, true, "1080p")); assertFalse(shows(Look.Codec.AVC, true, "720p")); assertFalse("it has none", shows(Look.Codec.AV1, null, "1080p")); assertFalse("too big", shows(Look.Codec.HEVC, false, "2160p"))
    }

    @Test fun howItKeepsUp() {
        fun pace(vararg seconds: Pair<Int, Int>): OwnPicture.Pace { var now = 1_000L; val p = OwnPicture.Pace(); for ((n, share) in seconds) repeat(n * 24) { i -> now += 1000 / 24; p.add(1, if (i % 100 < share) 1 else 0, now) }; return p }
        assertEquals("all of them in time", 0, pace(60 to 100).hurry); assertEquals("one hiccup is none", 0, pace(20 to 100, 1 to 95, 30 to 100).hurry)
        assertTrue("a little too slow: shortcuts, one after the other", pace(6 to 80).hurry in 1..3); assertFalse(pace(60 to 80).hopeless)
        assertEquals("it copes again: without them after a while", 0, pace(6 to 80, 60 to 100).hurry)
        pace(4 to 10).let { assertEquals("far too slow: all of them at once", 3, it.hurry); assertFalse("which may help", it.hopeless) }
        assertTrue("and doesn't", pace(12 to 10).hopeless)
        val p = OwnPicture.Pace(); p.add(100, 0, 1_000); p.add(100, 0, 2_000); p.again(); p.add(5, 0, 3_500); assertEquals("just after a jump", 0, p.hurry)
    }

    @Test fun theChipFirst() {
        val lib = System.getenv("KS_DECODERS"); assumeTrue(lib != null); System.setProperty("kinostash.decoders", lib!!)
        val looper = android.os.Looper.getMainLooper(); val h = android.os.Handler(looper)
        val all = KinostashRenderers(context, StyledSubtitles(context), { }) { 0 }.createRenderers(
            h, object : androidx.media3.exoplayer.video.VideoRendererEventListener {}, object : androidx.media3.exoplayer.audio.AudioRendererEventListener {}, { }, { },
        )
        /** Who gets [f], as the player chooses: the one that can best, of those that can as well the first. */
        fun who(f: Format): String? {
            val can = all.filter { it.trackType == MimeTypes.getTrackType(f.sampleMimeType) }.map { r: Renderer -> r to RendererCapabilities.getFormatSupport(r.capabilities.supportsFormat(f)) }
            return can.maxByOrNull { it.second }?.takeIf { it.second >= C.FORMAT_EXCEEDS_CAPABILITIES }?.first?.name
        }
        val chip = "MediaCodecVideoRenderer"; val app = "OwnPicture"
        assertEquals(chip, who(video(MimeTypes.VIDEO_H264, "avc1.640028"))); assertEquals(chip, who(video(MimeTypes.VIDEO_H265, "hvc1.1.6.L120.90")))
        assertEquals("it claims a higher level than it needs: chips play that", chip, who(video(MimeTypes.VIDEO_H264, "avc1.640033"))); assertEquals(chip, who(video(MimeTypes.VIDEO_H265, "hvc1.1.6.L153.90")))
        assertEquals("ten bits, as donghua", app, who(video(MimeTypes.VIDEO_H265, "hvc1.2.4.L120.90"))); assertEquals("as older anime", app, who(video(MimeTypes.VIDEO_H264, "avc1.6E0028", 1280, 720)))
        assertEquals("nobody here has one for that", app, who(video(MimeTypes.VIDEO_MPEG2, "", 720, 576)))
        // It said it could, and showed nothing.
        assertTrue(DeviceFormats.deviceFails(Look(Look.Codec.HEVC, false, VideoQuality.P1080)))
        assertEquals(app, who(video(MimeTypes.VIDEO_H265, "hvc1.1.6.L120.90"))); assertEquals("smaller ones may do", chip, who(video(MimeTypes.VIDEO_H265, "hvc1.1.6.L93.90", 1280, 720)))
        fun sound(mime: String) = Format.Builder().setSampleMimeType(mime).setChannelCount(6).setSampleRate(48_000).build()
        for (m in listOf(MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC, MimeTypes.AUDIO_AC3, MimeTypes.AUDIO_DTS, MimeTypes.AUDIO_DTS_HD, MimeTypes.AUDIO_TRUEHD)) assertEquals(m, "OwnSound", who(sound(m)))
    }
}
