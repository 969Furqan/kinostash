package app.kinostash.android.player

/** "eng"/"en" -> "English" (subtitle addons mostly use 3-letter codes). */
fun languageDisplayName(code: String): String {
    val c = code.lowercase()
    val locale = if (c.length == 3) java.util.Locale.getAvailableLocales().firstOrNull { runCatching { it.isO3Language == c }.getOrDefault(false) } else null
    val name = (locale ?: java.util.Locale.forLanguageTag(c)).getDisplayLanguage(java.util.Locale.getDefault())
    return name.takeIf { it.isNotBlank() && it.lowercase() != c }?.replaceFirstChar { it.uppercase() } ?: code
}

/** One subtitle line with its time range. */
data class Cue(val startMs: Long, val endMs: Long, val text: String)

/** Minimal SRT / WebVTT parser (tags like <i> are stripped), for players that draw subtitles themselves. */
object SubtitleParser {
    private val time = Regex("""(?:(\d+):)?(\d{1,2}):(\d{2})[,.](\d{1,3})""")

    private fun ms(s: String): Long? {
        val m = time.find(s) ?: return null
        val (h, mi, se, f) = m.destructured
        return (((h.ifEmpty { "0" }.toLong() * 60 + mi.toLong()) * 60 + se.toLong()) * 1000) + f.padEnd(3, '0').take(3).toLong()
    }

    fun parse(text: String): List<Cue> {
        val out = mutableListOf<Cue>()
        val blocks = text.replace("\r\n", "\n").replace('\r', '\n').trimStart('﻿').split(Regex("\n\\s*\n"))
        for (b in blocks) {
            val lines = b.lines().filter { it.isNotBlank() }
            val i = lines.indexOfFirst { "-->" in it }
            if (i < 0) continue
            val (a, z) = lines[i].split("-->").map { it.trim() }
            val start = ms(a) ?: continue
            val end = ms(z) ?: continue
            val body = lines.drop(i + 1).joinToString("\n").replace(Regex("<[^>]+>"), "").replace(Regex("\\{\\\\[^}]*\\}"), "")
            if (body.isNotBlank()) out += Cue(start, end, body)
        }
        return out.sortedBy { it.startMs }
    }

    /** Cues showing at [positionMs] (binary search over sorted cues). */
    fun at(cues: List<Cue>, positionMs: Long): List<Cue> {
        var lo = 0; var hi = cues.size
        while (lo < hi) { val mid = (lo + hi) / 2; if (cues[mid].startMs <= positionMs) lo = mid + 1 else hi = mid }
        return (maxOf(0, lo - 8) until lo).map { cues[it] }.filter { positionMs < it.endMs }
    }
}
