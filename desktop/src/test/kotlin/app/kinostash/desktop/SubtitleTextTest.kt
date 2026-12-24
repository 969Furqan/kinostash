package app.kinostash.desktop

import app.kinostash.android.Core
import app.kinostash.android.data.SubtitleItem
import app.kinostash.android.player.Cue
import app.kinostash.android.player.SubtitleFiles
import app.kinostash.android.player.SubtitleParser
import app.kinostash.android.player.SubtitleText
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress

/** Addon subtitles read right: the odd shapes real files come in, and whatever text encoding they were made in. */
class SubtitleTextTest {
    private fun texts(s: String) = SubtitleParser.parse(s).map { it.text }

    @Test fun ordinaryFiles() {
        assertEquals(listOf(Cue(1_000, 2_500, "Hello,\nyou"), Cue(3_000, 4_000, "Bye")),
            SubtitleParser.parse("1\r\n00:00:01,000 --> 00:00:02,500\r\n<i>Hello,</i>\r\nyou\r\n\r\n2\r\n00:00:03,000 --> 00:00:04,000\r\n{\\an8}Bye\r\n"))
        assertEquals(listOf(Cue(111_822, 113_790, "Hi"), Cue(3_723_004, 3_725_000, "Later")),
            SubtitleParser.parse("WEBVTT\n\nNOTE made by hand\n\nintro\n01:51.822 --> 01:53.790 align:middle line:90%\n<v Bob>Hi\n\nNOTE\nto do\n\n1:02:03.004 --> 1:02:05.000\nLater\n"))
    }

    @Test fun aBlankLineBeforeTheWordsLosesNothing() {
        assertEquals(listOf("Žarnų kirminas?", "Antra\neilutė"),
            texts("12\n00:02:53,756 --> 00:02:55,507\n\nŽarnų kirminas?\n\n13\n00:02:56,000 --> 00:02:58,000\n\nAntra\n\neilutė\n\n"))
        // Line ends doubled by a bad conversion.
        assertEquals(listOf("One\nTwo", "Three"), texts("1\r\r\n00:00:01,000 --> 00:00:02,000\r\r\nOne\r\r\nTwo\r\r\n\r\r\n2\r\r\n00:00:03,000 --> 00:00:04,000\r\r\nThree\r\r\n"))
    }

    @Test fun missingBlankLinesDontShowNumbersAndTimes() {
        assertEquals(listOf("deres underbevissthet.", "Hvordan kan jeg"),
            texts("252\n00:26:50,000 --> 00:26:54,000\nderes underbevissthet.\n253\n00:26:54,673 --> 00:26:59,886\nHvordan kan jeg\n\n"))
        assertEquals(listOf("What?!"), texts("247\n00:00:00,000 --> 00:00:00,000\n00:20:11,180 --> 00:20:12,360\nWhat?!\n"))
        // A mistyped arrow still starts a new line.
        assertEquals(listOf("Before", "<SPEAKING IN JAPANESE>"), texts("1\n00:01:20,000 --> 00:01:22,000\nBefore\n\n2\n00:01:25,464 <-> 00:01:26,841\n<SPEAKING IN JAPANESE>\n"))
    }

    @Test fun numbersThatAreDialogueStay() {
        assertEquals(listOf("How many?", "42"), texts("1\n00:00:01,000 --> 00:00:02,000\nHow many?\n\n2\n00:00:03,000 --> 00:00:04,000\n42"))
        assertEquals(listOf("How many?", "42", "Really"), texts("1\n00:00:01,000 --> 00:00:02,000\nHow many?\n\n2\n00:00:03,000 --> 00:00:04,000\n42\n\n3\n00:00:05,000 --> 00:00:06,000\nReally\n"))
        // Without cue numbers in the file, a number is always something said.
        assertEquals(listOf("1984", "Orwell"), texts("00:00:01,000 --> 00:00:02,000\n1984\n\n00:00:03,000 --> 00:00:04,000\nOrwell\n"))
    }

    @Test fun htmlCodesAreCharacters() {
        assertEquals(listOf("Tom & Jerry <3"), texts("1\n00:00:01,000 --> 00:00:02,000\n&nbsp;Tom &amp; Jerry &lt;3&#8203;\n\n2\n00:00:02,000 --> 00:00:03,000\n&nbsp;\n"))
        assertEquals(listOf("It's 5 > 3"), texts("1\n00:00:01,000 --> 00:00:02,000\nIt&#39;s 5 &gt; 3\n"))
    }

    @Test fun brokenTimesStillShow() {
        // An end before the start: shown as long as it takes to read, or until the next line.
        val c = SubtitleParser.parse("1\n00:36:25,917 --> 00:31:26,734\nThis does not seem to you huh?\n\n2\n00:36:27,000 --> 00:36:28,000\nNo\n\n3\n00:04:54,906 --> 00:0\nCut short\n")
        assertEquals(listOf("Cut short", "This does not seem to you huh?", "No"), c.map { it.text })
        assertTrue(c.all { it.endMs > it.startMs })
        assertEquals(2_187_000L, c[1].endMs)
        assertEquals(listOf(Cue(500, 2_000, "Credits"), Cue(370_100, 373_665, "Spaces")),
            SubtitleParser.parse("1\n00:00:0,500 --> 00:00:2,00\nCredits\n\n2\n00: 06: 10,100 --> 00: 06: 13,665\nSpaces\n"))
        assertEquals(emptyList<Cue>(), SubtitleParser.parse("1\n00:5 --> 00:59:48,025\nNo idea when\n"))
    }

    @Test fun assSubtitles() {
        val ass = """
            [Script Info]
            Title: Test
            [V4+ Styles]
            Format: Name, Fontname
            Style: Default,Arial
            [Events]
            Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
            Comment: 0,0:00:00.00,0:00:01.00,Default,,0,0,0,,not shown
            Dialogue: 0,0:00:01.50,0:00:03.00,Default,,0,0,0,,{\i1}Well, hello{\i0}\Nthere
            Dialogue: 1,0:00:01.50,0:00:03.00,Default,,0,0,0,,Well, hello\Nthere
            Dialogue: 0,0:00:02.00,0:00:03.00,Signs,,0,0,0,,{\p1}m 0 0 l 100 0 100 100{\p0}
            Dialogue: 0,0:00:02.00,0:00:03.00,OP,,0,0,0,fx,{\k20}ka
            Dialogue: 0,1:00:04.00,1:00:05.25,Default,,0,0,0,,Bye
        """.trimIndent()
        val cues = SubtitleParser.parse(ass)
        assertEquals(listOf(Cue(1_500, 3_000, "Well, hello\nthere"), Cue(3_604_000, 3_605_250, "Bye")), cues)
        assertEquals(cues, SubtitleParser.parse(SubtitleParser.toSrt(cues)))
    }

    private fun srt(line: String) = "1\r\n00:00:01,000 --> 00:00:02,000\r\n$line\r\n"
    private fun read(bytes: ByteArray, lang: String? = null) = texts(SubtitleText.decode(bytes, lang)).single()

    @Test fun textEncodings() {
        assertEquals("Café über", read(srt("Café über").toByteArray()))
        assertEquals("Café über", read(byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + srt("Café über").toByteArray(Charsets.UTF_16LE)))
        assertEquals("Café über", read(byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + srt("Café über").toByteArray(Charsets.UTF_16BE)))
        assertEquals("Café über", read(srt("Café über").toByteArray(Charsets.UTF_16LE))) // no mark
        for ((page, lang, line) in listOf(
            Triple("windows-1252", "fre", "Où êtes-vous, garçon ?"), Triple("windows-1250", "pol", "Zażółć gęślą jaźń"), Triple("windows-1251", "rus", "Где ты был вчера?"),
            Triple("windows-1253", "ell", "Πού είσαι;"), Triple("windows-1254", "tr", "Günaydın, şöyle"), Triple("windows-1256", "ara", "أين كنت أمس"),
            Triple("windows-31j", "jpn", "どこにいたの"), Triple("GB18030", "zho", "你昨天在哪里"), Triple("Big5", "zht", "你昨天在哪裡"), Triple("x-windows-949", "kor", "어제 어디 있었어"),
        )) assertEquals(line, read(srt(line).toByteArray(charset(page)), lang))
        // One broken letter in a UTF-8 file doesn't turn the rest into another alphabet.
        assertEquals("Где ты был вчер\uFFFD?", read(srt("Где ты был вчерX?").toByteArray().map { if (it == 'X'.code.toByte()) 0xFF.toByte() else it }.toByteArray(), "rus"))
        val zipped = java.io.ByteArrayOutputStream().also { o -> java.util.zip.GZIPOutputStream(o).use { it.write(srt("Packed").toByteArray()) } }.toByteArray()
        assertEquals("Packed", read(zipped))
    }

    @Test fun anErrorPageIsntKept() = runBlocking {
        Core.init(TestPlatform("subs"))
        var answer = "<html>Too many requests</html>".toByteArray()
        var asked = 0
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/a.srt") { x -> asked++; x.sendResponseHeaders(200, answer.size.toLong()); x.responseBody.use { it.write(answer) } }
            createContext("/film.mkv") { x -> x.sendResponseHeaders(200, 50L * 1024 * 1024); runCatching { x.responseBody.use { o -> repeat(50) { o.write(ByteArray(1024 * 1024)) } } } }
            start()
        }
        try {
            val sub = SubtitleItem("a", "http://127.0.0.1:${server.address.port}/a.srt", "eng")
            assertNull(SubtitleFiles.cues(sub))
            answer = srt("Now it works").toByteArray()
            assertEquals("Now it works", SubtitleFiles.cues(sub)!!.single().text)
            assertEquals(2, asked)
            assertEquals("Now it works", SubtitleFiles.cues(sub)!!.single().text)
            assertEquals(2, asked) // kept once it was good
            assertNull(SubtitleFiles.cues(SubtitleItem("b", "http://127.0.0.1:${server.address.port}/film.mkv", "eng")))
        } finally { server.stop(0) }
    }

    @Test fun whichFilesHaveALookOfTheirOwn() {
        fun ass(vararg lines: String) = "[Script Info]\n[V4+ Styles]\nFormat: Name, Fontname\nStyle: Default,Arial\n[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n" + lines.joinToString("\n")
        fun line(words: String, style: String = "Default") = "Dialogue: 0,0:00:01.00,0:00:02.00,$style,,0,0,0,,$words"
        val own = SubtitleParser::hasOwnLook
        for (words in listOf("{\\pos(10,20)}Sign", "{\\an8\\fad(200,200)}Hi", "{\\k20}Ka{\\k30}ra", "{\\c&H00FF00&}Green", "{\\1c&HFF&}Red", "{\\fnImpact}Loud", "{\\p1}m 0 0 l 5 5", "{\\t(\\frz360)}Turns", "{\\blur3}Soft", "{\\bord0}Bare", "{\\move(1,2,3,4)}Moves"))
            assertTrue(words, own(ass(line("Hello"), line(words))))
        for (words in listOf("Hello", "{\\i1}Hello{\\i0}", "{\\an8}At the top", "{\\b1}Bold", "{a note by the translator}Hello", "{\\q2}Hello", "50 \\pos of it"))
            assertFalse(words, own(ass(line(words), line("Bye"))))
        assertTrue("two styles", own(ass(line("Hello"), line("Later that day", "Sign"))))
        assertFalse("only the names differ in the list of styles", own(ass(line("Hello"), line("Bye")).replace("Style: Default,Arial", "Style: Default,Arial\nStyle: Sign,Arial")))
        assertFalse(own("1\n00:00:01,000 --> 00:00:02,000\n{\\pos(1,2)}Hi\n"))
        assertFalse(own(""))
    }
}
