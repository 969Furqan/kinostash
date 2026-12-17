package app.kinostash.desktop

import app.kinostash.android.player.SubtitleShift
import org.junit.Assert.assertEquals
import org.junit.Test

/** The phone's subtitle delay re-times SRT and WebVTT files, with or without hours. */
class SubtitleShiftTest {
    @Test fun srt() {
        val srt = "1\r\n00:01:51,822 --> 00:01:53,790\r\nMr. Dufresne\r\n"
        assertEquals("1\r\n00:01:52,322 --> 00:01:54,290\r\nMr. Dufresne\r\n", SubtitleShift.shift(srt, 500))
        assertEquals("1\r\n00:01:50,822 --> 00:01:52,790\r\nMr. Dufresne\r\n", SubtitleShift.shift(srt, -1000))
    }

    @Test fun vttWithoutHours() {
        val vtt = "WEBVTT\n\n01:51.822 --> 01:53.790\nHello\n\n1:02:03.004 --> 1:02:05.000\nLater\n"
        val out = SubtitleShift.shift(vtt, 250)
        assertEquals("WEBVTT\n\n00:01:52.072 --> 00:01:54.040\nHello\n\n01:02:03.254 --> 01:02:05.250\nLater\n", out)
    }

    @Test fun neverBeforeZero() {
        assertEquals("00:00:00,000 --> 00:00:00,500", SubtitleShift.shift("00:00:00,200 --> 00:00:01,500", -1000))
    }
}
