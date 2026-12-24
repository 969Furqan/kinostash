package app.kinostash.android.player

import java.nio.charset.Charset

/**
 * Languages with two codes of three letters: subtitle addons, and the tracks of an MKV, mostly say the first
 * one, Java only knows the second. (And a few of OpenSubtitles' own.)
 */
private val OTHER_CODES = mapOf(
    "fre" to "fra", "ger" to "deu", "dut" to "nld", "gre" to "ell", "cze" to "ces", "rum" to "ron", "per" to "fas", "chi" to "zho", "slo" to "slk",
    "alb" to "sqi", "mac" to "mkd", "may" to "msa", "ice" to "isl", "geo" to "kat", "arm" to "hye", "baq" to "eus", "bur" to "mya", "wel" to "cym", "tib" to "bod",
    "scc" to "srp", "scr" to "hrv", "zht" to "zho", "zhe" to "zho", "spl" to "spa", "spn" to "spa", "pob" to "por", "pb" to "por",
)

/** One code for a language, however it's written: "fra" for "fr", "fre", "fra" and "fr-CA". */
fun iso3(code: String): String {
    val c = code.trim().lowercase()
    val own = runCatching { java.util.Locale.forLanguageTag(c).isO3Language }.getOrNull()?.ifBlank { null } ?: c
    return OTHER_CODES[c] ?: OTHER_CODES[own] ?: own
}

/** Languages by their names, in English and in the language itself. */
private val LANGUAGE_NAMES: Map<String, String> by lazy {
    java.util.Locale.getISOLanguages().flatMap { c ->
        val l = java.util.Locale.forLanguageTag(c)
        val code = runCatching { l.isO3Language }.getOrNull()?.ifBlank { null } ?: c
        listOf(l.getDisplayLanguage(java.util.Locale.ENGLISH), l.getDisplayLanguage(l)).map { it.lowercase() to code }
    }.toMap()
}

/** The code of a language some addons write out: "eng" for "English", "English (SDH)" or "english 2". A code, or what's none we know, stays as it is. */
fun languageCode(said: String): String {
    val s = said.trim()
    if (s.length <= 3 || Regex("[A-Za-z]{2,3}([-_][A-Za-z0-9]+)+").matches(s)) return s
    if (s.contains("brazil", ignoreCase = true) || s.contains("brasil", ignoreCase = true)) return "pob"
    val words = s.lowercase().split(Regex("[^\\p{L}\\p{M}]+")).filter { it.isNotEmpty() }
    return LANGUAGE_NAMES[s.lowercase()] ?: words.firstNotNullOfOrNull { LANGUAGE_NAMES[it] } ?: s
}

private val ALL_LANGUAGES: Set<String> by lazy { java.util.Locale.getISOLanguages().mapTo(HashSet(), ::iso3) }

/** [iso3] of a language written any way (a code, or "Japanese"); null for what's no language ("Track 1", "und"). */
fun knownLanguage(said: String?): String? = said?.let { iso3(languageCode(it)) }?.takeIf { it in ALL_LANGUAGES }

/** "eng"/"en" -> "English" (subtitle addons mostly use 3-letter codes). */
fun languageDisplayName(code: String): String {
    val c = code.lowercase()
    when (c) { "pob", "pb" -> return "Portuguese (Brazil)"; "spl" -> return "Spanish (Latin America)"; "zht" -> return "Chinese (traditional)" } // OpenSubtitles' own codes
    val c3 = iso3(c)
    val locale = if (c.length == 3) java.util.Locale.getAvailableLocales().firstOrNull { runCatching { it.isO3Language == c3 }.getOrDefault(false) } else null
    val name = (locale ?: java.util.Locale.forLanguageTag(c)).getDisplayLanguage(java.util.Locale.getDefault())
    return name.takeIf { it.isNotBlank() && it.lowercase() != c }?.replaceFirstChar { it.uppercase() } ?: code
}

/** One subtitle line with its time range. */
data class Cue(val startMs: Long, val endMs: Long, val text: String)

/**
 * Reads SRT, WebVTT and ASS/SSA subtitles, for players that draw subtitles themselves.
 *
 * It goes by the time lines, not by the blank lines between cues: plenty of real files leave those
 * out, or put one between the time and the words, and then lines went missing or the next cue's
 * number and time showed up as dialogue.
 */
object SubtitleParser {
    /** "01:02:03,450", "02:03.450", "1:02:03.45"; also with stray spaces ("00: 06: 10,100"). */
    private val TIME = Regex("""(?:(\d{1,3}):\s?)?(\d{1,2}):\s?(\d{1,2})(?:\s?[,.]\s?(\d{1,3}))?""")
    /** The line with a cue's times, also with a mistyped arrow ("<->", "->"). */
    private val TIMES = Regex("""^\W*(\d[\d:,.\s]*?)\s*<?\s?[-–—=]+\s?[-–—=]*>\s*(.*)$""")
    private val NUMBER = Regex("""\d{1,6}""")

    // Only real formatting tags: "<SPEAKING JAPANESE>" is something to read.
    private val TAG = Regex("""</?[\s\u200B]*(?:i|b|u|s|c|v|font|span|div|p|ruby|rt|lang|em|strong|small|big|center)(?:[\s.=][^<>]*)?[\s\u200B]*/?>""", RegexOption.IGNORE_CASE)
    private val BREAK = Regex("""<[bB][rR]\s*/?>|\\N""")
    private val KARAOKE_TIME = Regex("""<\d[\d:.]*>""")
    private val STYLE = Regex("""\{\\[^}]*\}""")
    private val ASS_CODES = Regex("""\{[^}]*\}""")
    private val ASS_DRAWING = Regex("""\{[^}]*\\p[1-9]""")
    private val ENTITY = Regex("""&(?:#(\d{1,7})|#[xX]([0-9a-fA-F]{1,6})|(nbsp|amp|lt|gt|quot|apos|lrm|rlm));""")

    private class Times(val start: Long?, val end: Long?)
    private class Raw(val start: Long, val end: Long?, val text: String)

    fun parse(text: String): List<Cue> {
        val t = text.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
        val lines = t.split('\n')
        return finish(if ("Dialogue:" in t && t.contains("[Events]", ignoreCase = true)) ass(lines) else timed(lines, vtt = t.trimStart().startsWith("WEBVTT")))
    }

    /** An .ass file with more to it than its words: places, colours, fonts, movement, or lines in several styles. */
    fun hasOwnLook(text: String): Boolean {
        if ("Dialogue:" !in text || !text.contains("[Events]", ignoreCase = true)) return false
        return OWN_LOOK.containsMatchIn(text) || STYLE_OF.findAll(text).map { it.groupValues[1].trim() }.distinct().take(2).count() > 1
    }
    /** (Slanted or bold words, and lines at the top, are in plain ones too.) */
    private val OWN_LOOK = Regex("""\{[^{}]*\\(?:pos|move|org|i?clip|[kK]|p[1-9]|fad|t\(|fr|fn|fs|fa[xy]|[1-4]?c&|[1-4]a&|alpha|blur|be[1-9]|[xy]?bord|[xy]?shad|r[^}\\])""")
    private val STYLE_OF = Regex("""(?m)^\s*Dialogue:(?:[^,\n]*,){3}([^,\n]*),""")

    private fun ms(s: String): Long? {
        val m = TIME.find(s) ?: return null
        val (h, min, sec, frac) = m.destructured
        if (h.isEmpty() && frac.isEmpty()) return null // "00:5" is a time cut short, not five seconds
        return (((h.toLongOrNull() ?: 0) * 60 + min.toLong()) * 60 + sec.toLong()) * 1000 + frac.padEnd(3, '0').toLong()
    }

    private fun times(line: String): Times? {
        if ('>' !in line) return null
        val (from, to) = TIMES.find(line.replace("\u200B", ""))?.destructured ?: return null
        if (':' !in from) return null
        val start = ms(from)
        if (start == null && "-->" !in line) return null
        return Times(start, ms(to))
    }

    /** SRT and WebVTT: what's between one time line and the next, less the next cue's number. */
    private fun timed(lines: List<String>, vtt: Boolean): List<Raw> {
        val at = ArrayList<Int>()
        val times = ArrayList<Times>()
        lines.forEachIndexed { i, l -> times(l)?.let { at += i; times += it } }
        // Most files number their cues: then a number right above a time line is that, not dialogue.
        val numbered = at.count { i ->
            var j = i - 1
            while (j >= 0 && lines[j].isBlank()) j--
            j >= 0 && NUMBER.matches(lines[j].trim())
        } * 2 > at.size
        return at.mapIndexedNotNull { k, i ->
            val start = times[k].start ?: return@mapIndexedNotNull null
            val last = k == at.lastIndex
            val region = lines.subList(i + 1, if (last) lines.size else at[k + 1])
            val body = if (vtt) vttBody(region, last) else {
                var to = region.size
                while (to > 0 && region[to - 1].isBlank()) to--
                // (At the very end a number counts only as one left over, after a blank line.)
                if (numbered && to > 0 && NUMBER.matches(region[to - 1].trim()) && (!last || to > 1 && region[to - 2].isBlank())) to--
                region.subList(0, to)
            }
            clean(body.joinToString("\n")).takeIf { it.isNotEmpty() }?.let { Raw(start, times[k].end, it) }
        }
    }

    /** WebVTT has names above cues and notes between them: only the first paragraph is the cue's. */
    private fun vttBody(region: List<String>, last: Boolean): List<String> {
        val from = region.indexOfFirst { it.isNotBlank() }
        if (from < 0) return emptyList()
        var to = from
        while (to < region.size && region[to].isNotBlank()) to++
        // The line right above the next time line is that cue's name.
        if (!last && to == region.size && (from > 0 || NUMBER.matches(region[to - 1].trim()))) to--
        if (from > 0 && listOf("NOTE", "STYLE", "REGION").any { region[from].startsWith(it) }) return emptyList()
        return region.subList(from, to)
    }

    /** ASS/SSA "Dialogue:" lines, as plain text (styling, drawings and generated karaoke effects left out). */
    private fun ass(lines: List<String>): List<Raw> {
        var columns = listOf("layer", "start", "end", "style", "name", "marginl", "marginr", "marginv", "effect", "text")
        var events = false
        return lines.mapNotNull { raw ->
            val l = raw.trim()
            when {
                l.startsWith("[") && l.endsWith("]") -> { events = l.equals("[Events]", ignoreCase = true); null }
                events && l.startsWith("Format:", ignoreCase = true) -> { columns = l.substringAfter(':').split(',').map { it.trim().lowercase() }; null }
                events && l.startsWith("Dialogue:", ignoreCase = true) -> {
                    val f = l.substringAfter(':').split(",", limit = columns.size)
                    fun col(name: String) = f.getOrNull(columns.indexOf(name))?.trim()
                    val text = col("text") ?: return@mapNotNull null
                    if (col("effect").equals("fx", ignoreCase = true) || ASS_DRAWING.containsMatchIn(text)) return@mapNotNull null
                    clean(text.replace(ASS_CODES, "").replace("\\n", " ")).takeIf { it.isNotEmpty() }
                        ?.let { Raw(ms(col("start").orEmpty()) ?: return@mapNotNull null, ms(col("end").orEmpty()), it) }
                }
                else -> null
            }
        }
    }

    /** The words to show: no tags, codes or empty lines. */
    private fun clean(s: String): String {
        val text = unescape(s.replace(STYLE, "").replace(BREAK, "\n").replace("\\h", " ").replace(KARAOKE_TIME, "").replace(TAG, ""))
        // (Zero-width spaces inside a line stay: Thai and Khmer wrap at them.)
        return text.split('\n').map { l -> l.trim { it.isWhitespace() || it == '\u200B' || it == '\uFEFF' } }.filter { it.isNotEmpty() }.joinToString("\n")
    }

    private fun unescape(s: String): String = if ('&' !in s) s else ENTITY.replace(s) { m ->
        val code = m.groupValues[1].toIntOrNull() ?: m.groupValues[2].toIntOrNull(16)
        if (code != null) return@replace if (Character.isValidCodePoint(code)) String(Character.toChars(code)) else ""
        when (m.groupValues[3]) {
            "nbsp" -> " "; "amp" -> "&"; "lt" -> "<"; "gt" -> ">"; "quot" -> "\""; "apos" -> "'"
            "lrm" -> "\u200E"; else -> "\u200F"
        }
    }

    /** In time order. A cue whose end is missing or before its start stays as long as it takes to read. */
    private fun finish(raw: List<Raw>): List<Cue> {
        val sorted = raw.sortedBy { it.start }
        return sorted.mapIndexed { i, r ->
            val end = r.end?.takeIf { it > r.start } ?: run {
                var j = i + 1
                while (j < sorted.size && sorted[j].start <= r.start) j++
                minOf(r.start + (1_000L + r.text.length * 60L).coerceIn(1_500, 6_000), sorted.getOrNull(j)?.start ?: Long.MAX_VALUE)
            }
            Cue(r.start, end, r.text)
        }.distinct() // (ASS files repeat a line once per layer of its glow and shadow)
    }

    /** Cues showing at [positionMs] (binary search over sorted cues). */
    fun at(cues: List<Cue>, positionMs: Long): List<Cue> {
        var lo = 0; var hi = cues.size
        while (lo < hi) { val mid = (lo + hi) / 2; if (cues[mid].startMs <= positionMs) lo = mid + 1 else hi = mid }
        return (maxOf(0, lo - 8) until lo).map { cues[it] }.filter { positionMs < it.endMs }
    }

    fun toSrt(cues: List<Cue>): String = buildString {
        cues.forEachIndexed { i, c -> append(i + 1).append('\n').append(stamp(c.startMs)).append(" --> ").append(stamp(c.endMs)).append('\n').append(c.text).append("\n\n") }
    }

    private fun stamp(t: Long) = "%02d:%02d:%02d,%03d".format(java.util.Locale.ROOT, t / 3_600_000, (t / 60_000) % 60, (t / 1000) % 60, t % 1000)
}

/** A subtitle file's bytes as text, in whatever encoding it was made. */
object SubtitleText {
    /** The code pages subtitles were made in before UTF-8, by language; anything else is Western European. */
    private val OLD_CODE_PAGES = listOf(
        "windows-1250" to "ces cze slk slo pol hun ron rum hrv scr slv bos sqi alb srp scc",
        "windows-1251" to "rus ukr bul bel mkd mac kaz mon",
        "windows-1253" to "ell gre",
        "windows-1254" to "tur aze",
        "windows-1255" to "heb",
        "windows-1256" to "ara fas per urd",
        "windows-1257" to "lit lav est",
        "windows-1258" to "vie",
        "windows-874" to "tha",
        "windows-31j" to "jpn",
        "x-windows-949" to "kor",
        "GB18030" to "zho chi zhe",
        "Big5" to "zht",
    ).flatMap { (page, langs) -> langs.split(' ').map { it to page } }.toMap()

    /** UTF-16 or UTF-8 when it is one of those, else the usual old code page for [lang]. */
    fun decode(bytes: ByteArray, lang: String? = null): String {
        val b = if (bytes.size > 2 && bytes[0] == 0x1F.toByte() && bytes[1] == 0x8B.toByte())
            runCatching { java.util.zip.GZIPInputStream(bytes.inputStream()).readBytes() }.getOrDefault(bytes) else bytes
        return text(b, lang).removePrefix("\uFEFF")
    }

    private fun text(b: ByteArray, lang: String?): String {
        if (b.size >= 2 && b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte()) return String(b, Charsets.UTF_16LE)
        if (b.size >= 2 && b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte()) return String(b, Charsets.UTF_16BE)
        // UTF-16 without its mark: digits and line ends have a zero byte on one side.
        val head = minOf(b.size, 400) / 2
        if (head >= 8) {
            val zeroFirst = (0 until head).count { b[it * 2] == 0.toByte() }
            val zeroSecond = (0 until head).count { b[it * 2 + 1] == 0.toByte() }
            if (zeroSecond > head / 3 && zeroFirst == 0) return String(b, Charsets.UTF_16LE)
            if (zeroFirst > head / 3 && zeroSecond == 0) return String(b, Charsets.UTF_16BE)
        }
        val utf8 = String(b, Charsets.UTF_8)
        val broken = utf8.count { it == '\uFFFD' }
        // A few broken letters among good ones is a damaged UTF-8 file, not another encoding.
        if (broken == 0 || utf8.count { it.code > 127 } - broken > broken) return utf8
        return String(b, codePage(lang))
    }

    private fun codePage(lang: String?): Charset {
        val code = lang?.lowercase()?.substringBefore('-')?.substringBefore('_').orEmpty()
        val page = OLD_CODE_PAGES[code] ?: OLD_CODE_PAGES[iso3(code)] ?: "windows-1252"
        return listOf(page, "windows-1252").firstNotNullOfOrNull { runCatching { Charset.forName(it) }.getOrNull() } ?: Charsets.ISO_8859_1
    }
}
