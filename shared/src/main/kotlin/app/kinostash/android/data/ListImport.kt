package app.kinostash.android.data

/**
 * Titles from a list exported elsewhere, for the library: IMDb lists and watchlists ("Export" →
 * CSV with Const / Title / Title Type), Trakt or other CSVs with an IMDb id column, or any text
 * that mentions IMDb ids (tt1234567). Episodes, games and the like are left out.
 */
object ListImport {
    private val IMDB_ID = Regex("""\btt\d{7,9}\b""")
    private val FORMULA_START = setOf('=', '+', '-', '@', '\t', '\r')
    private val SERIES_TYPES = setOf("tv series", "tv mini series", "tvseries", "tvminiseries", "series", "show", "tv show")
    private val SKIP_TYPES = setOf("tv episode", "tvepisode", "episode", "video game", "videogame", "podcast episode", "podcastepisode", "music video", "musicvideo")

    /** [ratings]: your ratings out of 10 where the file has them (IMDb's "Your Rating" column). */
    data class Result(val items: List<LibraryItem>, val skipped: Int, val ratings: Map<String, Int> = emptyMap())

    fun parse(text: String, now: Long = System.currentTimeMillis()): Result {
        val rows = csvRows(text.removePrefix("﻿"))
        if (rows.isEmpty()) return Result(emptyList(), 0)
        val header = rows.first().map { it.trim().lowercase() }
        fun col(vararg names: String) = names.firstNotNullOfOrNull { n -> header.indexOf(n).takeIf { it >= 0 } }
        val idCol = col("const", "imdb_id", "imdb", "imdbid", "imdb id")
        val nameCol = col("title", "name", "original title")
        val typeCol = col("title type", "type", "titletype")
        val rateCol = col("your rating", "rating", "my rating", "your_rating")
        val body = if (idCol != null || nameCol != null || typeCol != null || rateCol != null) rows.drop(1) else rows
        val ratings = LinkedHashMap<String, Int>()
        val seen = HashSet<String>()
        val out = mutableListOf<LibraryItem>()
        var skipped = 0
        body.forEach { r ->
            val id = idCol?.let { r.getOrNull(it)?.trim()?.let { v -> IMDB_ID.find(v)?.value } }
                ?: r.firstNotNullOfOrNull { IMDB_ID.find(it)?.value } ?: return@forEach
            val type = typeCol?.let { r.getOrNull(it) }?.trim()?.lowercase().orEmpty()
            if (type in SKIP_TYPES) { skipped++; return@forEach }
            if (!seen.add(id)) return@forEach
            rateCol?.let { r.getOrNull(it) }?.trim()?.toDoubleOrNull()?.let { v -> Math.round(v).toInt().takeIf { it in 1..10 }?.let { ratings[id] = it } }
            val name = nameCol?.let { r.getOrNull(it) }?.trim()?.takeIf { it.isNotEmpty() } ?: id
            // Keep the list's order: first row newest.
            out += LibraryItem(id, if (type in SERIES_TYPES) "series" else "movie", name, "https://images.metahub.space/poster/medium/$id/img", now - out.size)
        }
        return Result(out, skipped, ratings)
    }

    /**
     * Your library as a CSV in IMDb's list format (Const, Title, Title Type, URL), which Trakt and
     * other sites import, and which [parse] reads back. Only IMDb titles (tt…) can be described this way;
     * your ratings go in a "Your Rating" column (empty when unrated).
     */
    fun export(items: List<LibraryItem>, ratings: Map<String, Int> = emptyMap()): String {
        fun q(raw: String): String {
            // A title from an addon starting like a formula would run as one in a spreadsheet.
            val s = if (raw.firstOrNull() in FORMULA_START) "'$raw" else raw
            return if (s.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + s.replace("\"", "\"\"") + "\"" else s
        }
        val rows = items.filter { IMDB_ID.matches(it.id) }.mapIndexed { i, it ->
            listOf((i + 1).toString(), it.id, q(it.name), if (it.type == "series") "TV Series" else "Movie", "https://www.imdb.com/title/${it.id}/", ratings[it.id]?.toString().orEmpty()).joinToString(",")
        }
        return (listOf("Position,Const,Title,Title Type,URL,Your Rating") + rows).joinToString("\r\n") + "\r\n"
    }

    /** CSV rows (quoted fields with commas, doubled quotes and line breaks handled). */
    fun csvRows(text: String): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        val field = StringBuilder()
        var quoted = false
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                quoted && c == '"' && text.getOrNull(i + 1) == '"' -> { field.append('"'); i++ }
                c == '"' -> quoted = !quoted
                !quoted && c == ',' -> { row += field.toString(); field.clear() }
                !quoted && (c == '\n' || c == '\r') -> {
                    if (c == '\r' && text.getOrNull(i + 1) == '\n') i++
                    row += field.toString(); field.clear()
                    if (row.any { it.isNotBlank() }) rows += row
                    row = mutableListOf()
                }
                else -> field.append(c)
            }
            i++
        }
        row += field.toString()
        if (row.any { it.isNotBlank() }) rows += row
        return rows
    }
}
