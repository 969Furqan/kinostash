package app.kinostash.android.player

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import app.kinostash.android.data.Look
import app.kinostash.android.data.Look.Codec
import app.kinostash.android.data.VideoQuality

/** What this device's own decoders can show, asked the way the player does. */
@UnstableApi
object Decoders {
    /** The device says what it can decode. (One that doesn't even name H.264 leaves something out.) */
    val told: Boolean get() = of(MimeTypes.VIDEO_H264).isNotEmpty()

    /** One of its decoders knows this kind of format, and hasn't failed at it. (Whether it's fast enough, or has the "level" the file claims, is another matter: most play far more than they say.) */
    fun may(context: Context, f: Format): Boolean =
        f.sampleMimeType?.let(::of).orEmpty().any { it.isFormatFunctionallySupported(context, f) } && look(f)?.let(app.kinostash.android.data.DeviceFormats::hasFailed) != true

    fun shows(context: Context, l: Look): Boolean {
        val codec = l.codec ?: return true
        if (!told) return true
        val (w, h) = when (l.quality) {
            VideoQuality.P2160 -> 3840 to 2160
            VideoQuality.P1440 -> 2560 to 1440
            VideoQuality.P720 -> 1280 to 720
            VideoQuality.P480 -> 854 to 480
            else -> 1920 to 1080
        }
        val f = Format.Builder().setSampleMimeType(mime(codec)).setCodecs(codecs(codec, l.deep == true, h)).setWidth(w).setHeight(h).setFrameRate(24f).build()
        return of(mime(codec)).any { d -> if (d.hardwareAccelerated) d.isFormatFunctionallySupported(context, f) && fits(d, w, h) else d.isFormatSupported(context, f) }
    }

    /** (A chip says how big a picture may be. How much of it it does in a second it says as well, and that's often too modest.) */
    private fun fits(d: MediaCodecInfo, w: Int, h: Int): Boolean {
        val v = d.capabilities?.videoCapabilities ?: return true
        // (What a film's called 4K for can be 3840 x 1600, too.)
        return v.isSizeSupported(w, h) || v.isSizeSupported(w, h - h % 32) || v.supportedWidths.upper >= w && v.supportedHeights.upper >= h * 3 / 4
    }

    private fun of(mime: String): List<MediaCodecInfo> = runCatching { MediaCodecUtil.getDecoderInfos(mime, false, false) }.getOrDefault(emptyList())

    private fun mime(c: Codec) = when (c) {
        Codec.AVC -> MimeTypes.VIDEO_H264; Codec.HEVC -> MimeTypes.VIDEO_H265; Codec.AV1 -> MimeTypes.VIDEO_AV1; Codec.VP9 -> MimeTypes.VIDEO_VP9
    }

    /** The format's name with the lowest level a film of that height needs. */
    private fun codecs(c: Codec, deep: Boolean, h: Int): String = when (c) {
        Codec.AVC -> (if (deep) "avc1.6E00" else "avc1.6400") + if (h > 1088) "33" else if (h > 720) "28" else "1F"
        Codec.HEVC -> (if (deep) "hvc1.2.4.L" else "hvc1.1.6.L") + (if (h > 1088) "150" else if (h > 720) "120" else "93") + ".B0"
        Codec.AV1 -> "av01.0." + (if (h > 1088) "12M." else if (h > 720) "08M." else "05M.") + if (deep) "10" else "08"
        Codec.VP9 -> (if (deep) "vp09.02." else "vp09.00.") + (if (h > 1088) "50." else if (h > 720) "40." else "31.") + if (deep) "10" else "08"
    }

    /** What [f] is, whatever the copy's name says; null when it's something else altogether. */
    fun look(f: Format): Look? {
        val codec = when (f.sampleMimeType) {
            MimeTypes.VIDEO_H264 -> Codec.AVC; MimeTypes.VIDEO_H265, MimeTypes.VIDEO_DOLBY_VISION -> Codec.HEVC; MimeTypes.VIDEO_AV1 -> Codec.AV1; MimeTypes.VIDEO_VP9 -> Codec.VP9
            else -> return null
        }
        val said = f.codecs.orEmpty()
        val deep = (f.colorInfo?.lumaBitdepth ?: 0) == 10 || C.COLOR_TRANSFER_ST2084 == f.colorInfo?.colorTransfer || C.COLOR_TRANSFER_HLG == f.colorInfo?.colorTransfer ||
            Regex("""hvc1\.2|hev1\.2|avc[13]\.6[eE]|av01\.\d+\.\w+\.10|vp09\.0[23]""").containsMatchIn(said) || f.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION
        return Look(codec, deep, when { f.height > 1440 || f.width > 2560 -> VideoQuality.P2160; f.height > 1088 || f.width > 1920 -> VideoQuality.P1440; f.height > 720 || f.width > 1280 -> VideoQuality.P1080; f.height > 480 -> VideoQuality.P720; f.height > 0 -> VideoQuality.P480; else -> null })
    }
}
